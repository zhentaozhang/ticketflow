package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.base.BusinessThreadPool;
import com.ticketflow.client.BaseDataClient;
import com.ticketflow.client.OrderClient;
import com.ticketflow.client.UserClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.util.CacheTtlUtil;
import com.ticketflow.concurrency.HotKeyDetector;
import com.ticketflow.concurrency.SingleFlight;
import com.ticketflow.dto.AccountOrderCountDto;
import com.ticketflow.dto.AreaGetDto;
import com.ticketflow.dto.AreaSelectDto;

import com.ticketflow.dto.ProgramGetDto;
import com.ticketflow.dto.ProgramListDto;
import com.ticketflow.dto.ProgramOperateDataDto;
import com.ticketflow.dto.ProgramPageListDto;
import com.ticketflow.dto.ProgramRecommendListDto;

import com.ticketflow.dto.ProgramSearchDto;
import com.ticketflow.dto.ReduceRemainNumberDto;
import com.ticketflow.dto.SeatSellStatusDto;
import com.ticketflow.dto.TicketUserListDto;
import com.ticketflow.entity.Program;
import com.ticketflow.entity.ProgramCategory;
import com.ticketflow.entity.ProgramGroup;
import com.ticketflow.entity.ProgramJoinShowTime;
import com.ticketflow.entity.ProgramShowTime;
import com.ticketflow.entity.TicketCategoryAggregate;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.BusinessStatus;
import com.ticketflow.enums.CompositeCheckType;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.composite.CompositeContainer;
import com.ticketflow.mapper.ProgramCategoryMapper;
import com.ticketflow.mapper.ProgramGroupMapper;
import com.ticketflow.mapper.ProgramMapper;
import com.ticketflow.mapper.ProgramShowTimeMapper;
import com.ticketflow.mapper.TicketCategoryMapper;
import com.ticketflow.springcloud.page.PageUtil;
import com.ticketflow.page.PageVo;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.cache.LocalCacheProgram;
import com.ticketflow.cache.LocalCacheProgramCategory;
import com.ticketflow.cache.LocalCacheProgramGroup;
import com.ticketflow.service.enums.ProgramTimeType;
import com.ticketflow.search.ProgramEs;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.threadlocal.BaseParameterHolder;
import com.ticketflow.util.DateUtils;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.util.StringUtil;
import com.ticketflow.vo.AccountOrderCountVo;
import com.ticketflow.vo.AreaVo;
import com.ticketflow.vo.ProgramGroupVo;
import com.ticketflow.vo.ProgramHomeVo;
import com.ticketflow.vo.ProgramListVo;
import com.ticketflow.vo.ProgramSimpleInfoVo;
import com.ticketflow.vo.ProgramVo;
import com.ticketflow.vo.SeatSellStatusVo;
import com.ticketflow.vo.TicketCategoryVo;
import com.ticketflow.vo.TicketUserVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.constant.Constant.CODE;
import static com.ticketflow.constant.Constant.USER_ID;
import static com.ticketflow.core.DistributedLockConstants.GET_PROGRAM_GROUP_LOCK;
import static com.ticketflow.core.DistributedLockConstants.GET_PROGRAM_LOCK;
import static com.ticketflow.util.DateUtils.FORMAT_DATE;

/**
 * 节目服务核心逻辑（~1000行），覆盖完整生命周期：
 * CRUD：创建（含多级缓存预热）、分页搜索、详情查询
 * 下单路径：seatLock → 余票扣减 → 投递订单
 * 支付/取消回调：operateProgramData → 更新 DB+Redis+Lua 原子释放
 * 管理：后台重置（缓存清理+数据回滚）、预热调度
 * 对内：Feign 接口的座位锁定、余票扣减、对账记录维护
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgramService {

    private final ProgramMapper programMapper;
    private final ProgramGroupMapper programGroupMapper;
    private final ProgramShowTimeMapper programShowTimeMapper;
    private final ProgramCategoryMapper programCategoryMapper;
    private final TicketCategoryMapper ticketCategoryMapper;
    private final BaseDataClient baseDataClient;
    private final UserClient userClient;
    private final OrderClient orderClient;
    private final RedisCache redisCache;
    @Value("${token.expire.time:40}")
    private Long tokenExpireTime = 40L;

    private final ProgramShowTimeService programShowTimeService;
    private final TicketCategoryService ticketCategoryService;
    private final ProgramCategoryService programCategoryService;
    private final ProgramEs programEs;
    private final ServiceLockTool serviceLockTool;
    private final LocalCacheProgram localCacheProgram;
    private final LocalCacheProgramGroup localCacheProgramGroup;
    private final LocalCacheProgramCategory localCacheProgramCategory;
    private final CompositeContainer compositeContainer;
    private final ProgramCacheInvalidationService cacheInvalidationService;
    private final ProgramInventoryService inventoryService;
    private final SingleFlight singleFlight = new SingleFlight();

    /**
     * 进程内热 Key 探测：窗口 1s、5 桶、阈值 200 次/秒。
     * 参数构造后不可变（见 HotKeyDetector），命中后由 detail() 给 VO 打高热标记。
     */
    private final HotKeyDetector hotKeyDetector = new HotKeyDetector(1000L, 5, 200L);

    /**
     * 搜索
     *
     * @param programSearchDto 搜索节目数据的入参
     * @return 执行后的结果
     *
     */
    public PageVo<ProgramListVo> search(ProgramSearchDto programSearchDto) {
        //将入参的参数进行具体的组装
        setQueryTime(programSearchDto);
        try {
            //使用elasticsearch查询
            PageVo<ProgramListVo> pageVo = programEs.search(programSearchDto);
            // 只要 ES 正常响应（即使结果为空列表，说明无匹配节目），即直接返回，避免冷门词穿透回源 MySQL
            if (pageVo != null) {
                return pageVo;
            }
        } catch (Exception e) {
            log.error("ES 检索异常，降级走 DB 兜底查询 programSearchDto : {}", JSON.toJSONString(programSearchDto), e);
        }
        // ES 不可用或抛出异常时走 DB 兜底（DB 侧无搜索词全文检索，仅按分类/时间过滤）
        return dbSelectPage(programSearchDto);
    }

    /**
     * 查询主页信息
     *
     * @param programListDto 查询节目数据的入参
     * @return 执行后的结果
     *
     */
    public List<ProgramHomeVo> selectHomeList(ProgramListDto programListDto) {
        try {
            List<ProgramHomeVo> programHomeVoList = programEs.selectHomeList(programListDto);
            if (CollectionUtil.isNotEmpty(programHomeVoList)) {
                return programHomeVoList;
            }
        } catch (Exception e) {
            log.error("ES 查询主页异常，降级走 DB 兜底查询 programListDto : {}", JSON.toJSONString(programListDto), e);
        }
        return dbSelectHomeList(programListDto);
    }

    /**
     * 从数据库查询主页节目列表，按父分类分组组装首页数据。
     * 包含分类名称、场次时间、票价区间（最低~最高）。
     * 在 ES 查询无结果时作为降级方案调用。
     *
     * @param programPageListDto 查询节目数据的入参
     * @return 按父分类分组的主页数据
     */
    private List<ProgramHomeVo> dbSelectHomeList(ProgramListDto programPageListDto) {
        List<ProgramHomeVo> programHomeVoList = new ArrayList<>();
        // 1. 查询父分类名称映射
        Map<Long, String> programCategoryMap = selectProgramCategoryMap(programPageListDto.getParentProgramCategoryIds());

        // 2. 查询该分类下的节目列表
        List<Program> programList = programMapper.selectHomeList(programPageListDto);
        if (CollectionUtil.isEmpty(programList)) {
            return programHomeVoList;
        }

        List<Long> programIdList = programList.stream().map(Program::getId).collect(Collectors.toList());
        // 3. 批量查询场次时间
        LambdaQueryWrapper<ProgramShowTime> programShowTimeLambdaQueryWrapper = Wrappers.lambdaQuery(ProgramShowTime.class)
                .in(ProgramShowTime::getProgramId, programIdList);
        List<ProgramShowTime> programShowTimeList = programShowTimeMapper.selectList(programShowTimeLambdaQueryWrapper);
        Map<Long, List<ProgramShowTime>> programShowTimeMap =
                programShowTimeList.stream().collect(Collectors.groupingBy(ProgramShowTime::getProgramId));

        // 4. 批量查询票价区间
        Map<Long, TicketCategoryAggregate> ticketCategoryMap = selectTicketCategoryMap(programIdList);

        // 5. 按父分类分组，组装首页每个分类下的节目列表
        Map<Long, List<Program>> programMap = programList.stream()
                .collect(Collectors.groupingBy(Program::getParentProgramCategoryId));

        for (Entry<Long, List<Program>> programEntry : programMap.entrySet()) {
            Long key = programEntry.getKey();
            List<Program> value = programEntry.getValue();
            List<ProgramListVo> programListVoList = new ArrayList<>();
            for (Program program : value) {
                ProgramListVo programListVo = new ProgramListVo();
                BeanUtil.copyProperties(program, programListVo);

                programListVo.setShowTime(Optional.ofNullable(programShowTimeMap.get(program.getId()))
                        .filter(list -> !list.isEmpty())
                        .map(list -> list.get(0))
                        .map(ProgramShowTime::getShowTime)
                        .orElse(null));
                programListVo.setShowDayTime(Optional.ofNullable(programShowTimeMap.get(program.getId()))
                        .filter(list -> !list.isEmpty())
                        .map(list -> list.get(0))
                        .map(ProgramShowTime::getShowDayTime)
                        .orElse(null));
                programListVo.setShowWeekTime(Optional.ofNullable(programShowTimeMap.get(program.getId()))
                        .filter(list -> !list.isEmpty())
                        .map(list -> list.get(0))
                        .map(ProgramShowTime::getShowWeekTime)
                        .orElse(null));

                programListVo.setMaxPrice(Optional.ofNullable(ticketCategoryMap.get(program.getId()))
                        .map(TicketCategoryAggregate::getMaxPrice).orElse(null));
                programListVo.setMinPrice(Optional.ofNullable(ticketCategoryMap.get(program.getId()))
                        .map(TicketCategoryAggregate::getMinPrice).orElse(null));
                programListVoList.add(programListVo);
            }
            ProgramHomeVo programHomeVo = new ProgramHomeVo();
            programHomeVo.setCategoryName(programCategoryMap.get(key));
            programHomeVo.setCategoryId(key);
            programHomeVo.setProgramListVoList(programListVoList);
            programHomeVoList.add(programHomeVo);
        }
        return programHomeVoList;
    }

    /**
     * 根据 timeType（今日/明日/本周/本月/自定义）设置查询起止时间。
     * CALENDAR 模式下要求入参必须携带 startDateTime 和 endDateTime。
     *
     * @param programPageListDto 节目数据的入参
     */
    void setQueryTime(ProgramPageListDto programPageListDto) {
        switch (programPageListDto.getTimeType()) {
            case ProgramTimeType.TODAY:
                programPageListDto.setStartDateTime(DateUtils.now(FORMAT_DATE));
                programPageListDto.setEndDateTime(DateUtils.now(FORMAT_DATE));
                break;
            case ProgramTimeType.TOMORROW:
                // 明天只取明天一天：start=end=明天，不能把今天也算进来
                programPageListDto.setStartDateTime(DateUtils.addDay(DateUtils.now(FORMAT_DATE), 1));
                programPageListDto.setEndDateTime(DateUtils.addDay(DateUtils.now(FORMAT_DATE), 1));
                break;
            case ProgramTimeType.WEEK:
                programPageListDto.setStartDateTime(DateUtils.now(FORMAT_DATE));
                programPageListDto.setEndDateTime(DateUtils.addWeek(DateUtils.now(FORMAT_DATE), 1));
                break;
            case ProgramTimeType.MONTH:
                programPageListDto.setStartDateTime(DateUtils.now(FORMAT_DATE));
                programPageListDto.setEndDateTime(DateUtils.addMonth(DateUtils.now(FORMAT_DATE), 1));
                break;
            case ProgramTimeType.CALENDAR:
                if (Objects.isNull(programPageListDto.getStartDateTime())) {
                    throw new TicketFlowFrameException(BaseCode.START_DATE_TIME_NOT_EXIST);
                }
                if (Objects.isNull(programPageListDto.getEndDateTime())) {
                    throw new TicketFlowFrameException(BaseCode.END_DATE_TIME_NOT_EXIST);
                }
                break;
            default:
                programPageListDto.setStartDateTime(null);
                programPageListDto.setEndDateTime(null);
                break;
        }
    }

    /**
     * 查询分类列表（数据库查询）
     *
     * @param programPageListDto 查询节目数据的入参
     * @return 执行后的结果
     *
     */
    public PageVo<ProgramListVo> selectPage(ProgramPageListDto programPageListDto) {
        //处理时间范围参数
        setQueryTime(programPageListDto);
        //使用elasticsearch查询
        PageVo<ProgramListVo> pageVo = programEs.selectPage(programPageListDto);
        if (pageVo != null && CollectionUtil.isNotEmpty(pageVo.getList())) {
            return pageVo;
        }
        return dbSelectPage(programPageListDto);
    }

    /**
     * 推荐列表
     *
     * @param programRecommendListDto 查询节目数据的入参
     * @return 执行后的结果
     *
     */
    public List<ProgramListVo> recommendList(ProgramRecommendListDto programRecommendListDto) {
        compositeContainer.execute(CompositeCheckType.PROGRAM_RECOMMEND_CHECK.getValue(), programRecommendListDto);
        List<ProgramListVo> programListVoList = programEs.recommendList(programRecommendListDto);
        if (CollectionUtil.isNotEmpty(programListVoList)) {
            return programListVoList;
        }
        //ES 无数据或不可用时走 DB 兜底（按热度取 10 条，不保留随机排序与排除逻辑）
        ProgramPageListDto programPageListDto = new ProgramPageListDto();
        BeanUtil.copyProperties(programRecommendListDto, programPageListDto);
        programPageListDto.setType(2);
        programPageListDto.setPageNumber(1);
        programPageListDto.setPageSize(10);
        return dbSelectPage(programPageListDto).getList();
    }

    /**
     * 查询分类信息（数据库查询）
     *
     * @param programPageListDto 查询节目数据的入参
     * @return 执行后的结果
     *
     */
    private PageVo<ProgramListVo> dbSelectPage(ProgramPageListDto programPageListDto) {
        // 1. 分页查询节目+场次关联数据
        IPage<ProgramJoinShowTime> iPage =
                programMapper.selectPage(PageUtil.getPageParams(programPageListDto), programPageListDto);
        if (CollectionUtil.isEmpty(iPage.getRecords())) {
            return new PageVo<>(iPage.getCurrent(), iPage.getSize(), iPage.getTotal(), new ArrayList<>());
        }
        // 2. 批量查询分类名称
        Set<Long> programCategoryIdList =
                iPage.getRecords().stream().map(Program::getProgramCategoryId).collect(Collectors.toSet());
        Map<Long, String> programCategoryMap = selectProgramCategoryMap(programCategoryIdList);

        // 3. 批量查询票价区间
        List<Long> programIdList = iPage.getRecords().stream().map(Program::getId).collect(Collectors.toList());
        Map<Long, TicketCategoryAggregate> ticketCategoryMap = selectTicketCategoryMap(programIdList);

        // 4. RPC 查询地区名称
        Map<Long, String> tempAreaMap = new HashMap<>(64);
        AreaSelectDto areaSelectDto = new AreaSelectDto();
        areaSelectDto.setIdList(iPage.getRecords().stream().map(Program::getAreaId).distinct().collect(Collectors.toList()));
        ApiResponse<List<AreaVo>> areaResponse = baseDataClient.selectByIdList(areaSelectDto);
        if (Objects.equals(areaResponse.getCode(), ApiResponse.ok().getCode())) {
            if (CollectionUtil.isNotEmpty(areaResponse.getData())) {
                tempAreaMap = areaResponse.getData().stream()
                        .collect(Collectors.toMap(AreaVo::getId, AreaVo::getName, (v1, v2) -> v2));
            }
        } else {
            log.error("base-data selectByIdList rpc error areaResponse:{}", JSON.toJSONString(areaResponse));
        }
        Map<Long, String> areaMap = tempAreaMap;

        return PageUtil.convertPage(iPage, programJoinShowTime -> {
            ProgramListVo programListVo = new ProgramListVo();
            BeanUtil.copyProperties(programJoinShowTime, programListVo);

            programListVo.setAreaName(areaMap.get(programJoinShowTime.getAreaId()));
            programListVo.setProgramCategoryName(programCategoryMap.get(programJoinShowTime.getProgramCategoryId()));
            programListVo.setMinPrice(Optional.ofNullable(ticketCategoryMap.get(programJoinShowTime.getId()))
                    .map(TicketCategoryAggregate::getMinPrice).orElse(null));
            programListVo.setMaxPrice(Optional.ofNullable(ticketCategoryMap.get(programJoinShowTime.getId()))
                    .map(TicketCategoryAggregate::getMaxPrice).orElse(null));
            return programListVo;
        });
    }

    /**
     * 查询节目详情
     *
     * @param programGetDto 查询节目数据的入参
     * @return 执行后的结果
     *
     */
    public ProgramVo detail(ProgramGetDto programGetDto) {
        String cacheKey = RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, programGetDto.getId()).getRelKey();
        ProgramVo cached = localCacheProgram.getCache(cacheKey);
        // 快速通道：本地已有缓存时证明该节目合法存在且有效，跳过远程布隆过滤器网络往返
        if (Objects.isNull(cached)) {
            // 慢速通道：未命中本地缓存（首次访问或冷数据），先校验布隆过滤器防止非法 ID 穿透至 Redis/DB 及污染 HotKeyDetector
            compositeContainer.execute(CompositeCheckType.PROGRAM_DETAIL_CHECK.getValue(), programGetDto);
        }
        boolean isHot = hotKeyDetector.recordAndCheck(cacheKey);
        if (isHot) {
            log.debug("[HOT_KEY_DETECTED] 动态探测到超热点节目 programId: {}", programGetDto.getId());
        }
        return getDetailV2(programGetDto, isHot);
    }

    /**
     * 查询节目详情执行（detail 的唯一实现，isHot 决定是否打高热标记）。
     */
    private ProgramVo getDetailV2(ProgramGetDto programGetDto, boolean isHot) {
        // 1. 多级缓存查询场次时间 + 节目详情
        ProgramShowTime programShowTime =
                programShowTimeService.getShowTime(programGetDto.getId());

        ProgramVo cachedProgramVo = getWithCache(programGetDto.getId(), programShowTime.getShowTime());

        // 深层隔离克隆：独立实例化主 VO，保护 Caffeine 堆内数据不可变
        ProgramVo programVo = new ProgramVo();
        BeanUtil.copyProperties(cachedProgramVo, programVo);
        if (isHot) {
            // 动态探测超热点：自适应打标为高热，激活购票人列表与订单统计预热
            programVo.setHighHeat(BusinessStatus.YES.getCode());
        }

        programVo.setShowTime(programShowTime.getShowTime());
        programVo.setShowDayTime(programShowTime.getShowDayTime());
        programVo.setShowWeekTime(programShowTime.getShowWeekTime());

        // 2. 多级缓存查询节目分组
        ProgramGroupVo programGroupVo = getProgramGroupWithCache(programVo.getProgramGroupId());
        programVo.setProgramGroupVo(programGroupVo);

        // 3. 多级缓存查询分类名称
        ProgramCategory programCategory = getProgramCategoryWithCache(programVo.getProgramCategoryId());
        if (Objects.nonNull(programCategory)) {
            programVo.setProgramCategoryName(programCategory.getName());
        }
        ProgramCategory parentProgramCategory = getProgramCategoryWithCache(programVo.getParentProgramCategoryId());
        if (Objects.nonNull(parentProgramCategory)) {
            programVo.setParentProgramCategoryName(parentProgramCategory.getName());
        }

        // 5. 多级缓存查询票档列表，独立实例化集合，防止外部修改集合结构
        List<TicketCategoryVo> ticketCategoryVoList = ticketCategoryService
                .listTicketCategoryByProgramId(programVo.getId(), programShowTime.getShowTime());
        programVo.setTicketCategoryVoList(ticketCategoryVoList != null ? new ArrayList<>(ticketCategoryVoList) : null);

        return programVo;
    }

    /**
     * 查询节目表详情执行（多级）
     *
     * @param programId 节目id
     * @param showTime  节目演出时间
     * @return 执行后的结果
     *
     */
    public ProgramVo getWithCache(Long programId, Date showTime) {
        return localCacheProgram.getCache(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, programId).getRelKey(),
                key -> {    // 加载函数，只有 miss 才执行
                    log.info("查询节目详情 从本地缓存没有查询到 节目id : {}", programId);
                    ProgramVo programVo = getById(programId, CacheTtlUtil.calculateExpireSeconds(showTime),
                            TimeUnit.SECONDS);
                    programVo.setShowTime(showTime);
                    return programVo;
                });
    }

    /**
     * 两级缓存查询节目详情：本地 Caffeine → Redis。
     * 不查 DB，不涉及锁，适合无需强一致性的快速读取场景。
     *
     * @param programId 节目 id
     * @return 节目详情，缓存均不存在时返回 null
     */
    public ProgramVo getLocalOnly(Long programId) {
        ProgramVo programVoCache = localCacheProgram.getCache(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM,
                programId).getRelKey());
        if (Objects.nonNull(programVoCache)) {
            return programVoCache;
        }
        return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, programId), ProgramVo.class);
    }

    /**
     * 两级缓存查询节目详情 + 场次信息（合并 getLocalOnly 和 showTime 查询）。
     * 任一缓存缺失则抛异常。
     *
     * @param programId 节目 id
     * @return 含场次时间的节目详情
     */
    public ProgramVo getProgramAndShowLocalOnly(Long programId) {
        ProgramShowTime programShowTime =
                programShowTimeService.getShowTimeLocalOnly(programId);
        if (Objects.isNull(programShowTime)) {
            throw new TicketFlowFrameException(BaseCode.PROGRAM_SHOW_TIME_NOT_EXIST);
        }

        ProgramVo cachedVo = getLocalOnly(programId);
        if (Objects.isNull(cachedVo)) {
            throw new TicketFlowFrameException(BaseCode.PROGRAM_NOT_EXIST);
        }

        ProgramVo programVo = new ProgramVo();
        BeanUtil.copyProperties(cachedVo, programVo);
        programVo.setShowTime(programShowTime.getShowTime());
        programVo.setShowDayTime(programShowTime.getShowDayTime());
        programVo.setShowWeekTime(programShowTime.getShowWeekTime());

        return programVo;
    }

    /**
     * 三级缓存兜底：本地 Caffeine → Redis → DB（double-checked locking）
     *
     * 内部 Redis 不存在时获取 ReentrantLock，二次检查后查 DB 回填，
     * 避免同一个节目在缓存过期瞬间被重复加载（cache stampede）。
     *
     * 包级可见：唯一入口是 {@link #getWithCache(Long, Date)}，
     * 外部要读节目请走 detail / getWithCache / getLocalOnly。
     */
    ProgramVo getById(Long programId, Long expireTime, TimeUnit timeUnit) {
        return singleFlight.execute("PROGRAM_DETAIL:" + programId, () -> {
            ProgramVo programVo =
                    redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, programId), ProgramVo.class);
            if (Objects.nonNull(programVo)) {
                return programVo;
            }  // Redis 命中直接返回
            log.info("查询节目详情 从Redis缓存没有查询到 节目id : {}", programId);
            RLock lock = serviceLockTool.getLock(LockType.Reentrant, GET_PROGRAM_LOCK, new String[]{String.valueOf(programId)});
            if (!serviceLockTool.tryLock(lock, "GET_PROGRAM_LOCK:" + programId)) {
                // 等超时：先再查一次缓存（可能刚好被填好），仍没有就快速失败，不无锁重建
                programVo = redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, programId),
                        ProgramVo.class);
                if (Objects.nonNull(programVo)) {
                    return programVo;
                }
                throw new TicketFlowFrameException(BaseCode.CACHE_LOAD_LOCK_TIMEOUT);
            }
            try {
                return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, programId)
                        , ProgramVo.class,
                        () -> createProgramVo(programId)   //查 DB 回填
                        , expireTime,
                        timeUnit);
            } finally {
                if (lock != null && lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        });
    }

    /**
     * 本地缓存兜底查询节目分组信息。
     * 缓存未命中时委托 getProgramGroup（走 Redis → DB 三级缓存）。
     *
     * @param programGroupId 节目分组 id
     * @return 节目分组 VO
     */
    private ProgramGroupVo getProgramGroupWithCache(Long programGroupId) {
        return localCacheProgramGroup.getCache(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_GROUP, programGroupId).getRelKey(),
                key -> getProgramGroup(programGroupId));
    }

    private ProgramGroupVo getProgramGroup(Long programGroupId) {
        return singleFlight.execute("PROGRAM_GROUP:" + programGroupId, () -> {
            ProgramGroupVo programGroupVo =
                    redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_GROUP, programGroupId), ProgramGroupVo.class);
            if (Objects.nonNull(programGroupVo)) {
                return programGroupVo;
            }
            RLock lock = serviceLockTool.getLock(LockType.Reentrant, GET_PROGRAM_GROUP_LOCK, new String[]{String.valueOf(programGroupId)});
            if (!serviceLockTool.tryLock(lock, "GET_PROGRAM_GROUP_LOCK:" + programGroupId)) {
                // 等超时：先再查一次缓存（可能刚好被填好），仍没有就快速失败，不无锁重建
                programGroupVo = redisCache.get(
                        RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_GROUP, programGroupId),
                        ProgramGroupVo.class);
                if (Objects.nonNull(programGroupVo)) {
                    return programGroupVo;
                }
                throw new TicketFlowFrameException(BaseCode.CACHE_LOAD_LOCK_TIMEOUT);
            }
            try {
                programGroupVo = redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_GROUP, programGroupId),
                        ProgramGroupVo.class);
                if (Objects.isNull(programGroupVo)) {
                    programGroupVo = createProgramGroupVo(programGroupId);
                    redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_GROUP, programGroupId), programGroupVo,
                            CacheTtlUtil.calculateExpireSeconds(programGroupVo.getRecentShowTime()), TimeUnit.SECONDS);
                }
                return programGroupVo;
            } finally {
                if (lock != null && lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        });
    }

    /**
     * 根据分类 ID 集合查询分类名称。
     * 用 MyBatis Plus 的 LambdaQueryWrapper 拼条件查询：
     * SELECT * FROM d_program_category WHERE id IN (id1, id2, ...)
     * Wrappers.lambdaQuery() 是 MyBatis Plus 提供的条件构造器，
     * ProgramCategory::getId 是 Java 8 方法引用，编译期就能检查字段名对不对。
     */
    private Map<Long, String> selectProgramCategoryMap(Collection<Long> programCategoryIdList) {
        LambdaQueryWrapper<ProgramCategory> pcLambdaQueryWrapper = Wrappers.lambdaQuery(ProgramCategory.class)
                .in(ProgramCategory::getId, programCategoryIdList);
        List<ProgramCategory> programCategoryList = programCategoryMapper.selectList(pcLambdaQueryWrapper);
        return programCategoryList
                .stream()
                .collect(Collectors.toMap(ProgramCategory::getId, ProgramCategory::getName, (v1, v2) -> v2));
    }

    /**
     * 查询多个节目的票档价格区间（最低价 ~ 最高价）。
     * 调用 TicketCategoryMapper 的自定义 SQL（不是内置方法），
     * SQL 在 XML 里：SELECT program_id, MIN(price), MAX(price) ... GROUP BY program_id
     * 返回结果每个节目一行（programId → {minPrice, maxPrice}）。
     */
    public Map<Long, TicketCategoryAggregate> selectTicketCategoryMap(List<Long> programIdList) {
        List<TicketCategoryAggregate> ticketCategoryList = ticketCategoryMapper.selectAggregateList(programIdList);
        return ticketCategoryList
                .stream()
                .collect(Collectors.toMap(TicketCategoryAggregate::getProgramId,
                        ticketCategory -> ticketCategory, (v1, v2) -> v2));
    }

    /**
     * 座位锁定 + 票档库存扣减入口，事务与重复执行限制在 {@link ProgramInventoryService}。
     */
    public Boolean operateSeatLockAndTicketCategoryRemainNumber(ReduceRemainNumberDto reduceRemainNumberDto) {
        return inventoryService.operateSeatLockAndTicketCategoryRemainNumber(reduceRemainNumberDto);
    }

    /**
     * V1：DB 直接改 SOLD（乐观：预期座位无人抢），失败后靠 Lua 回滚
     * V2：  先校验 LOCK 状态（悲观：只有锁定中的座位才能支付/取消），
     * 再按 pay/cancel 分别走 SOLD / NO_SOLD + 库存归还
     */
    public Boolean operateProgramData(ProgramOperateDataDto programOperateDataDto) {
        return inventoryService.operateProgramData(programOperateDataDto);
    }

    /**
     * 查询座位当前售卖状态（只读，不做任何状态变更）。
     * 订单服务支付/取消后用它核对 DB 是否已经收敛到目标状态：
     * operateProgramData 的响应可能丢失，重试前先把"已生效"和"没生效"分开。
     * 查不到的座位不返回（调用方按缺失处理，视为未收敛）。
     */
    public List<SeatSellStatusVo> selectSeatSellStatus(SeatSellStatusDto seatSellStatusDto) {
        return inventoryService.selectSeatSellStatus(seatSellStatusDto);
    }

    /**
     * 创建节目详情 VO。
     * 先查 DB（programMapper.selectById 是 MyBatis Plus 内置的根据主键查询），
     * 再通过 RPC 调用 baseDataClient 查地区名称，拼成最终返回对象。
     */
    private ProgramVo createProgramVo(Long programId) {
        ProgramVo programVo = new ProgramVo();
        // ⬇ MyBatis Plus 内置方法：SELECT * FROM d_program WHERE id = #{programId}
        Program program =
                Optional.ofNullable(programMapper.selectById(programId))
                        .orElseThrow(() -> new TicketFlowFrameException(BaseCode.PROGRAM_NOT_EXIST));
        BeanUtil.copyProperties(program, programVo);
        AreaGetDto areaGetDto = new AreaGetDto();
        areaGetDto.setId(program.getAreaId());
        ApiResponse<AreaVo> areaResponse = baseDataClient.getById(areaGetDto);
        if (Objects.equals(areaResponse.getCode(), ApiResponse.ok().getCode())) {
            if (Objects.nonNull(areaResponse.getData())) {
                programVo.setAreaName(areaResponse.getData().getName());
            }
        } else {
            log.error("base-data rpc getById error areaResponse:{}", JSON.toJSONString(areaResponse));
        }
        return programVo;
    }

    /**
     * 从 DB 查询节目分组并组装 VO，包含场次列表（programJson 解析为 ProgramSimpleInfoVo）。
     *
     * @param programGroupId 节目分组 id
     * @return 节目分组 VO
     */
    private ProgramGroupVo createProgramGroupVo(Long programGroupId) {
        ProgramGroupVo programGroupVo = new ProgramGroupVo();
        ProgramGroup programGroup =
                Optional.ofNullable(programGroupMapper.selectById(programGroupId))
                        .orElseThrow(() -> new TicketFlowFrameException(BaseCode.PROGRAM_GROUP_NOT_EXIST));
        programGroupVo.setId(programGroup.getId());
        programGroupVo.setProgramSimpleInfoVoList(JSON.parseArray(programGroup.getProgramJson(), ProgramSimpleInfoVo.class));
        programGroupVo.setRecentShowTime(programGroup.getRecentShowTime());
        return programGroupVo;
    }

    /**
     * 获取所有上架节目的 ID 列表。
     * 用于后台批量任务（如预热、数据同步）遍历节目。
     *
     * @return 所有上架节目的 id 列表
     */
    public List<Long> getAllProgramIdList() {
        LambdaQueryWrapper<Program> programLambdaQueryWrapper =
                Wrappers.lambdaQuery(Program.class).eq(Program::getProgramStatus, BusinessStatus.YES.getCode())
                        .select(Program::getId);
        List<Program> programs = programMapper.selectList(programLambdaQueryWrapper);
        return programs.stream().map(Program::getId).collect(Collectors.toList());
    }

    /**
     * 直接从数据库查询节目完整详情（含分类名称、场次时间）。
     * 不走任何缓存，适合后台管理或缓存重建时使用。
     *
     * @param programId 节目 id
     * @return 节目完整详情
     */
    public ProgramVo getDetailFromDb(Long programId) {
        //从数据库查询节目数据
        ProgramVo programVo = createProgramVo(programId);

        //设置节目类型相关信息
        ProgramCategory programCategory = getProgramCategory(programVo.getProgramCategoryId());
        if (Objects.nonNull(programCategory)) {
            programVo.setProgramCategoryName(programCategory.getName());
        }
        ProgramCategory parentProgramCategory = getProgramCategory(programVo.getParentProgramCategoryId());
        if (Objects.nonNull(parentProgramCategory)) {
            programVo.setParentProgramCategoryName(parentProgramCategory.getName());
        }

        //查询节目演出时间
        LambdaQueryWrapper<ProgramShowTime> programShowTimeLambdaQueryWrapper =
                Wrappers.lambdaQuery(ProgramShowTime.class).eq(ProgramShowTime::getProgramId, programId);
        ProgramShowTime programShowTime = Optional.ofNullable(programShowTimeMapper.selectOne(programShowTimeLambdaQueryWrapper))
                .orElseThrow(() -> new TicketFlowFrameException(BaseCode.PROGRAM_SHOW_TIME_NOT_EXIST));

        //组装演出时间信息
        programVo.setShowTime(programShowTime.getShowTime());
        programVo.setShowDayTime(programShowTime.getShowDayTime());
        programVo.setShowWeekTime(programShowTime.getShowWeekTime());

        return programVo;
    }

    /**
     * 异步预热当前登录用户的购票人列表到 Redis。
     * 仅对高热节目、已登录用户生效，减少下单时的 RPC 调用耗时。
     * 缓存 key 不存在时由业务线程池异步写入，写入策略与下单校验、user-service 保持一致：
     * TTL 与登录态对齐（不能不过期，否则每用户常驻一份列表），且只用 setIfAbsent 补空，
     * 避免异步回填写回更旧的列表覆盖并发写入的新值。
     */
    private void preloadTicketUserList(Integer highHeat, boolean userLogin) {
        if (Objects.equals(highHeat, BusinessStatus.NO.getCode())) {
            return;
        }
        if (!userLogin) {
            return;
        }
        String userId = BaseParameterHolder.getParameter(USER_ID);
        if (StringUtil.isEmpty(userId)) {
            return;
        }
        try {
            BusinessThreadPool.execute(() -> {
            try {
                if (!redisCache.hasKey(RedisKeyBuild.createRedisKey(RedisKeyManage.TICKET_USER_LIST, userId))) {
                    TicketUserListDto ticketUserListDto = new TicketUserListDto();
                    ticketUserListDto.setUserId(Long.parseLong(userId));
                    ApiResponse<List<TicketUserVo>> apiResponse = userClient.list(ticketUserListDto);
                    if (Objects.equals(apiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
                        Optional.ofNullable(apiResponse.getData()).filter(CollectionUtil::isNotEmpty)
                                .ifPresent(ticketUserVoList -> redisCache.setIfAbsent(RedisKeyBuild.createRedisKey(
                                                RedisKeyManage.TICKET_USER_LIST, userId), ticketUserVoList,
                                        tokenExpireTime + 1, TimeUnit.MINUTES));
                    } else {
                        log.warn("userClient.select 调用失败 apiResponse : {}", JSON.toJSONString(apiResponse));
                    }
                }

            } catch (Exception e) {
                log.error("预热加载购票人列表失败", e);
            }
            });
        } catch (RuntimeException rejected) {
            // 预热是可选的性能优化：池满时直接放弃本次预热，
            // 不能因为一次拒绝把详情页/下单请求打挂。
            // 真正的正确性由下单校验里的 fail-closed 兜住（缓存缺失会抛 CACHE_NOT_READY）。
            log.warn("业务线程池饱和，跳过购票人列表预热 userId : {}", userId, rejected);
        }
    }

    /**
     * 进入选座/下单路径时再预热用户维度数据，避免详情页登录态下触发同步 Redis/线程池操作。
     */
    public void preloadUserData(Long programId) {
        ProgramVo programVo = getLocalOnly(programId);
        // 登录态检查整个方法只做一次：原来两个预热各查一次 USER_LOGIN，
        // 详情页/下单入口每请求多出 2 次同步 RTT，而两次读的是同一个 key。
        boolean userLogin = isLoginUserPresent();
        preloadTicketUserList(programVo == null ? BusinessStatus.NO.getCode() : programVo.getHighHeat(),
                userLogin);
        preloadAccountOrderCount(programId, userLogin);
    }

    /**
     * 当前请求是否已登录（USER_LOGIN key 存在）。
     * <p>
     * 单次 Redis EXISTS。调用方可能在同一请求里做多件事，登录态只查一次再往下传，
     * 避免同一个 key 被反复读。
     */
    private boolean isLoginUserPresent() {
        String userId = BaseParameterHolder.getParameter(USER_ID);
        String code = BaseParameterHolder.getParameter(CODE);
        if (StringUtil.isEmpty(userId) || StringUtil.isEmpty(code)) {
            return false;
        }
        Boolean userLogin = redisCache.hasKey(
                RedisKeyBuild.createRedisKey(RedisKeyManage.USER_LOGIN, code, userId));
        return Boolean.TRUE.equals(userLogin);
    }

    /**
     * 异步预热当前登录用户对该节目的下单数量到 Redis。
     * 用于下单时的限购校验（防止超限），减少同步 RPC 调用。
     * TTL = tokenExpireTime + 1 分钟，与登录态过期时间对齐。
     */
    private void preloadAccountOrderCount(Long programId, boolean userLogin) {
        if (!userLogin) {
            return;
        }
        String userId = BaseParameterHolder.getParameter(USER_ID);
        if (StringUtil.isEmpty(userId)) {
            return;
        }
        try {
            BusinessThreadPool.execute(() -> ensureAccountOrderCountCached(Long.parseLong(userId), programId));
        } catch (RuntimeException rejected) {
            // 同上：预热失败只降级为"这次没有预热"，下单校验仍会同步补缓存并 fail-closed
            log.warn("业务线程池饱和，跳过限购计数预热 userId : {} programId : {}", userId, programId, rejected);
        }
    }

    /**
     * 确保当前用户对该节目的下单数量已缓存（Redis 缺失时 RPC 查询并回填）。
     * <p>
     * 详情页预热与下单校验共用同一份逻辑：TTL 与登录态对齐、`setIfAbsent` 防覆盖并发新值、
     * 写入竞争失败时回读最新值。RPC 失败必须 fail-closed（抛 CACHE_NOT_READY），
     * 不能把“查不到限购历史”降级成“没有历史订单”，否则限购会被缓存抖动绕过。
     *
     * @param userId    用户 id
     * @param programId 节目 id
     * @return 当前已缓存的账户下单数量
     * @throws TicketFlowFrameException 查询失败或缓存暂不可用时抛出，调用方必须拒绝下单
     */
    public int ensureAccountOrderCountCached(Long userId, Long programId) {
        RedisKeyBuild key = RedisKeyBuild.createRedisKey(RedisKeyManage.ACCOUNT_ORDER_COUNT, userId, programId);
        Object cached = redisCache.get(key, Object.class);
        if (Objects.nonNull(cached)) {
            return Integer.parseInt(String.valueOf(cached));
        }
        try {
            AccountOrderCountDto accountOrderCountDto = new AccountOrderCountDto();
            accountOrderCountDto.setUserId(userId);
            accountOrderCountDto.setProgramId(programId);
            ApiResponse<AccountOrderCountVo> apiResponse = orderClient.accountOrderCount(accountOrderCountDto);
            if (Objects.equals(apiResponse.getCode(), BaseCode.SUCCESS.getCode()) && Objects.nonNull(apiResponse.getData())) {
                int count = Optional.ofNullable(apiResponse.getData().getCount()).orElse(0);
                Boolean setOk = redisCache.setIfAbsent(key, count,
                        tokenExpireTime + 1, TimeUnit.MINUTES);
                if (Boolean.FALSE.equals(setOk)) {
                    Object latest = redisCache.get(key, Object.class);
                    if (Objects.nonNull(latest)) {
                        return Integer.parseInt(String.valueOf(latest));
                    }
                }
                return count;
            }
            log.error("orderClient.accountOrderCount 调用失败，拒绝下单以避免限购 fail-open apiResponse : {}",
                    JSON.toJSONString(apiResponse));
            throw new TicketFlowFrameException(BaseCode.CACHE_NOT_READY);
        } catch (Exception e) {
            log.error("查询账户订单数量失败 userId : {} programId : {}", userId, programId, e);
            if (e instanceof TicketFlowFrameException ticketFlowFrameException) {
                throw ticketFlowFrameException;
            }
            throw new TicketFlowFrameException(BaseCode.CACHE_NOT_READY);
        }
    }

    /**
     * 本地缓存兜底查询节目分类。
     *
     * @param programCategoryId 分类 id
     * @return 节目分类实体
     */
    private ProgramCategory getProgramCategoryWithCache(Long programCategoryId) {
        return localCacheProgramCategory.get(String.valueOf(programCategoryId),
                key -> getProgramCategory(programCategoryId));
    }

    /**
     * 委托 ProgramCategoryService 查询分类。
     *
     * @param programCategoryId 分类 id
     * @return 节目分类实体
     */
    private ProgramCategory getProgramCategory(Long programCategoryId) {
        return programCategoryService.getProgramCategory(programCategoryId);
    }
    /**
     * 事务提交后再失效元数据缓存，避免其他请求在事务提交前回源旧数据并重新填回。
     */
    public void evictProgramMetadataAfterCommit(Long programId) {
        cacheInvalidationService.evictProgramMetadataAfterCommit(programId);
    }

    /**
     * 事务提交后再失效库存派生缓存。调用方必须先通过 {@link #assertNoLiveInventory}。
     */
    public void evictProgramInventoryAfterCommit(Long programId) {
        cacheInvalidationService.evictProgramInventoryAfterCommit(programId);
    }

    /**
     * 库存重置/座位编辑的前置保护：只要还有锁定或已售座位，就不允许整段删除库存缓存。
     * 这些座位可能尚未通过 outbox 写回节目 DB，直接删缓存再重建会把已锁/已售座位复活。
     */
    public void assertNoLiveInventory(Long programId, Long ticketCategoryId) {
        cacheInvalidationService.assertNoLiveInventory(programId, ticketCategoryId);
    }

    /**
     * 删除指定节目的所有本地缓存（节目、分组、场次、票档）。
     * 纯内存操作，坚决不查 MySQL，避免全实例广播时击穿数据库。
     *
     * @param programId      节目 id
     * @param programGroupId 节目分组 id（可为 null）
     */
    public void delLocalCache(Long programId, Long programGroupId) {
        cacheInvalidationService.delLocalCache(programId, programGroupId);
    }
}
