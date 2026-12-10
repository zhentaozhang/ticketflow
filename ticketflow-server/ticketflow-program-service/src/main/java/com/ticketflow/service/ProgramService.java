package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
import com.ticketflow.dto.TicketCategoryCountDto;
import com.ticketflow.dto.TicketUserListDto;
import com.ticketflow.entity.Program;
import com.ticketflow.entity.ProgramCategory;
import com.ticketflow.entity.ProgramGroup;
import com.ticketflow.entity.ProgramJoinShowTime;
import com.ticketflow.entity.OrderLockRecord;
import com.ticketflow.entity.ProgramShowTime;
import com.ticketflow.entity.Seat;
import com.ticketflow.entity.TicketCategoryAggregate;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.BusinessStatus;
import com.ticketflow.enums.CompositeCheckType;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.composite.CompositeContainer;
import com.ticketflow.mapper.OrderLockRecordMapper;
import com.ticketflow.mapper.ProgramCategoryMapper;
import com.ticketflow.mapper.ProgramGroupMapper;
import com.ticketflow.mapper.ProgramMapper;
import com.ticketflow.mapper.ProgramShowTimeMapper;
import com.ticketflow.mapper.SeatMapper;
import com.ticketflow.mapper.TicketCategoryMapper;
import com.ticketflow.springcloud.page.PageUtil;
import com.ticketflow.page.PageVo;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.repeatexecutelimit.annotion.RepeatExecuteLimit;
import com.ticketflow.cache.LocalCacheProgram;
import com.ticketflow.cache.LocalCacheProgramCategory;
import com.ticketflow.cache.LocalCacheProgramGroup;
import com.ticketflow.service.enums.ProgramTimeType;
import com.ticketflow.service.enums.OrderLockStatus;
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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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
import static com.ticketflow.core.RepeatExecuteLimitConstants.PAY_OR_CANCEL_PROGRAM_ORDER;
import static com.ticketflow.core.RepeatExecuteLimitConstants.REDUCE_REMAIN_NUMBER;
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
    private final SeatMapper seatMapper;
    private final OrderLockRecordMapper orderLockRecordMapper;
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
                programPageListDto.setStartDateTime(DateUtils.now(FORMAT_DATE));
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

        // 3. 预热购票人列表和下单数量
        preloadTicketUserList(programVo.getHighHeat());

        preloadAccountOrderCount(programVo.getId());

        // 4. 多级缓存查询分类名称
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
     * V2 异步创建专用的座位锁定 + 余票扣减。
     *
     * @RepeatExecuteLimit 防止 Kafka 重复消费导致超卖。
     * 三步：1) 校验座位存在且为 NO_SOLD 2) 改状态 3) 扣余票（count 不匹配则回滚）。
     */
    /**
     * 座位锁定 + 票档库存扣减（V2 订单创建的核心方法）。
     * <p>
     * 三步走：
     * 1. 查座位（MP 条件查询：WHERE program_id=? AND id IN (?,?,?)）
     * 2. 校验每个座位都是"未售卖"状态
     * 3. 改座位状态为"锁定" + 扣减对应票档的 remainNumber
     *
     * @RepeatExecuteLimit durationTime=0 仅在执行期间防并发冲突，避免 60s 拦截导致网络重试被抛异常误弃
     * @Transactional 保证 seat.update + ticketCategory.reduceRemainNumber 在同一个事务里
     */
    @RepeatExecuteLimit(name = REDUCE_REMAIN_NUMBER, keys = {"#reduceRemainNumberDto.programId", "#reduceRemainNumberDto.seatIdList"}, durationTime = 0)
    @Transactional(rollbackFor = Exception.class)
    public Boolean operateSeatLockAndTicketCategoryRemainNumber(ReduceRemainNumberDto reduceRemainNumberDto) {
        List<TicketCategoryCountDto> ticketCategoryCountDtoList = reduceRemainNumberDto.getTicketCategoryCountDtoList();
        List<Long> seatIdList = reduceRemainNumberDto.getSeatIdList();
        // 空座位列表直接抛业务异常，避免生成 "id IN ()" 触发 ShardingSphere SQL 解析异常
        if (CollectionUtil.isEmpty(seatIdList)) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }

        Long orderNumber = reduceRemainNumberDto.getOrderNumber();
        // 幂等核验必须看状态，不能只看记录是否存在：
        // - LOCKED：上一次已经锁成功，直接幂等返回；
        // - RELEASED：上一次建单失败并回滚过座位，本次必须重新锁；
        // - SOLD：座位已经进入支付终态，不允许再锁。
        OrderLockRecord existingLockRecord = findOrderLockRecord(
                reduceRemainNumberDto.getProgramId(), orderNumber);
        if (existingLockRecord != null) {
            Integer lockStatus = existingLockRecord.getLockStatus();
            if (Objects.equals(lockStatus, OrderLockStatus.LOCKED.getCode())) {
                log.info("检测到订单锁定重试请求，DB 凭据为 LOCKED，直接幂等返回成功 orderNumber: {}", orderNumber);
                writeLockRecordRedisAfterCommit(reduceRemainNumberDto.getProgramId(), orderNumber);
                writeSeatOwnerAfterCommit(reduceRemainNumberDto.getProgramId(), orderNumber, seatIdList);
                return Boolean.TRUE;
            }
            if (Objects.equals(lockStatus, OrderLockStatus.SOLD.getCode())) {
                throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
            }
            // RELEASED：继续执行下面的真实锁座，成功后把记录恢复为 LOCKED。
            log.info("订单锁座记录为 RELEASED，重新执行锁座 orderNumber: {}", orderNumber);
        }

        // MyBatis Plus LambdaQueryWrapper：用面向对象方式拼 WHERE 条件，避免写死字符串字段名
        // 相当于：SELECT * FROM d_seat WHERE program_id = ? AND id IN (?, ?, ?)
        LambdaQueryWrapper<Seat> seatLambdaQueryWrapper =
                Wrappers.lambdaQuery(Seat.class)
                        .eq(Seat::getProgramId, reduceRemainNumberDto.getProgramId())
                        .in(Seat::getId, seatIdList);

        // selectList 是 MyBatis Plus 内置的查询方法，返回符合条件的所有记录
        List<Seat> seatList = seatMapper.selectList(seatLambdaQueryWrapper);

        if (CollectionUtil.isEmpty(seatList)) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }
        if (seatList.size() != seatIdList.size()) {
            throw new TicketFlowFrameException(BaseCode.SEAT_UPDATE_REL_COUNT_NOT_EQUAL_PRESET_COUNT);
        }
        // 校验：所有座位必须都是"未售卖"（SellStatus.NO_SOLD）状态才能锁定
        for (Seat seat : seatList) {
            if (!Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
                throw new TicketFlowFrameException(BaseCode.SEAT_IS_NOT_NOT_SOLD);
            }
        }

        // MyBatis Plus LambdaUpdateWrapper：面向对象拼 UPDATE 条件
        // 相当于：UPDATE d_seat SET sell_status = ? WHERE program_id = ? AND id IN (?, ?, ?)
        LambdaUpdateWrapper<Seat> seatLambdaUpdateWrapper =
                Wrappers.lambdaUpdate(Seat.class)
                        .eq(Seat::getProgramId, reduceRemainNumberDto.getProgramId())
                        .in(Seat::getId, seatIdList);
        Seat updateSeat = new Seat();
        updateSeat.setSellStatus(reduceRemainNumberDto.getSellStatus());
        seatMapper.update(updateSeat, seatLambdaUpdateWrapper);

        // 扣减每个票档的库存（调自定义 SQL，见 TicketCategoryMapper.xml）
        int updateRemainNumberCount = 0;
        for (TicketCategoryCountDto ticketCategoryCountDto : ticketCategoryCountDtoList) {
            // reduceRemainNumber 的 SQL 里有 WHERE remain_number >= #{amount}，库存不够返回 0
            updateRemainNumberCount = updateRemainNumberCount + ticketCategoryMapper.reduceRemainNumber(
                    ticketCategoryCountDto.getCount(), ticketCategoryCountDto.getTicketCategoryId(),
                    reduceRemainNumberDto.getProgramId());
        }
        // 如果有任何一个票档扣减失败（affected rows = 0），说明库存不够，抛异常回滚事务
        if (updateRemainNumberCount != ticketCategoryCountDtoList.size()) {
            throw new TicketFlowFrameException(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT);
        }
        if (orderNumber != null) {
            // 与座位锁定同事务落 DB：事务回滚则记录状态不会改变，事务提交则重试能读到真实状态。
            if (existingLockRecord == null) {
                OrderLockRecord lockRecord = new OrderLockRecord();
                lockRecord.setOrderNumber(orderNumber);
                lockRecord.setProgramId(reduceRemainNumberDto.getProgramId());
                lockRecord.setLockStatus(OrderLockStatus.LOCKED.getCode());
                orderLockRecordMapper.insert(lockRecord);
            } else {
                orderLockRecordMapper.update(null, Wrappers.lambdaUpdate(OrderLockRecord.class)
                        .eq(OrderLockRecord::getProgramId, reduceRemainNumberDto.getProgramId())
                        .eq(OrderLockRecord::getOrderNumber, orderNumber)
                        .set(OrderLockRecord::getLockStatus, OrderLockStatus.LOCKED.getCode())
                        .set(OrderLockRecord::getEditTime, DateUtils.now()));
            }
            // Redis 只作为跨服务（order-service PENDING 裁决）的快速信号，提交后再写。
            writeLockRecordRedisAfterCommit(reduceRemainNumberDto.getProgramId(), orderNumber);
            writeSeatOwnerAfterCommit(reduceRemainNumberDto.getProgramId(), orderNumber, seatIdList);
        }
        return true;
    }

    /**
     * 事务提交后再写 Redis 锁座凭据。
     * <p>
     * 旧实现把 Redis 写在事务内：提交失败（连接断/回滚）时凭据已经存在，重试会被误判成"已经锁过"，
     * 而 DB 座位其实还是未售。DB 凭据负责正确性，Redis 只负责给订单侧一个低延迟的"已锁座"信号；
     * 写失败只告警，不影响已经提交的锁座结果。
     */
    private void writeLockRecordRedisAfterCommit(Long programId, Long orderNumber) {
        RedisKeyBuild lockRecordKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_ORDER_LOCK_RECORD, programId, orderNumber);
        Runnable writeRedis = () -> {
            try {
                redisCache.set(lockRecordKey, "1", 10, TimeUnit.MINUTES);
            } catch (Exception e) {
                log.error("锁座成功后写 Redis 凭据失败，PENDING 裁决将回落到订单存在性检查 programId : {} orderNumber : {}",
                        programId, orderNumber, e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    writeRedis.run();
                }
            });
        } else {
            writeRedis.run();
        }
    }

    /**
     * V1：DB 直接改 SOLD（乐观：预期座位无人抢），失败后靠 Lua 回滚
     * V2：  先校验 LOCK 状态（悲观：只有锁定中的座位才能支付/取消），
     * 再按 pay/cancel 分别走 SOLD / NO_SOLD + 库存归还
     */
    @RepeatExecuteLimit(name = PAY_OR_CANCEL_PROGRAM_ORDER, keys = {"#programOperateDataDto.programId", "#programOperateDataDto.orderNumber", "#programOperateDataDto.sellStatus", "#programOperateDataDto.seatIdList"}, durationTime = 10)
    @Transactional(rollbackFor = Exception.class)
    public Boolean operateProgramData(ProgramOperateDataDto programOperateDataDto) {
        List<Long> seatIdList = programOperateDataDto.getSeatIdList();
        // 空座位列表直接抛业务异常，避免生成 "id IN ()" 触发 ShardingSphere SQL 解析异常
        if (CollectionUtil.isEmpty(seatIdList)) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }
        LambdaQueryWrapper<Seat> seatLambdaQueryWrapper =
                Wrappers.lambdaQuery(Seat.class)
                        .eq(Seat::getProgramId, programOperateDataDto.getProgramId())
                        .in(Seat::getId, seatIdList);
        List<Seat> seatList = seatMapper.selectList(seatLambdaQueryWrapper);
        if (CollectionUtil.isEmpty(seatList)) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }
        if (seatList.size() != seatIdList.size()) {
            throw new TicketFlowFrameException(BaseCode.SEAT_UPDATE_REL_COUNT_NOT_EQUAL_PRESET_COUNT);
        }
        //座位的操作状态只能是售卖或者未售卖
        if (!Objects.equals(programOperateDataDto.getSellStatus(), SellStatus.SOLD.getCode()) &&
                !Objects.equals(programOperateDataDto.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
            throw new TicketFlowFrameException(BaseCode.SEAT_OPERATE_IS_NOT_NOT_SOLD_OR_SOLD);
        }
        Integer orderVersion = programOperateDataDto.getOrderVersion();
        Integer targetSellStatus = programOperateDataDto.getSellStatus();
        Long orderNumber = programOperateDataDto.getOrderNumber();
        Integer operateStatusCode = programOperateDataDto.getOperateStatus();
        OrderStatus operateStatus = operateStatusCode == null ? null : OrderStatus.getRc(operateStatusCode);
        boolean targetSold = Objects.equals(targetSellStatus, SellStatus.SOLD.getCode());
        if (operateStatusCode != null && operateStatus == null) {
            throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
        }
        if (operateStatus != null) {
            // 显式操作类型必须和目标座位状态一致，避免调用方把退款/取消参数传反。
            if (targetSold && !Objects.equals(operateStatus, OrderStatus.PAY)) {
                throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
            }
            if (!targetSold && Objects.equals(operateStatus, OrderStatus.PAY)) {
                throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
            }
        }
        boolean v2Order = ProgramOrderVersion.V2_VERSION.getValue().equals(orderVersion);
        OrderLockRecord lockRecord = v2Order && orderNumber != null
                ? findOrderLockRecord(programOperateDataDto.getProgramId(), orderNumber)
                : null;
        boolean refunding = false;
        if (lockRecord != null) {
            int lockStatus = lockRecord.getLockStatus() == null
                    ? OrderLockStatus.LOCKED.getCode() : lockRecord.getLockStatus();
            if (targetSold && lockStatus == OrderLockStatus.SOLD.getCode()) {
                return true;
            }
            if (!targetSold && lockStatus == OrderLockStatus.RELEASED.getCode()) {
                return true;
            }
            if (targetSold && lockStatus != OrderLockStatus.LOCKED.getCode()) {
                throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
            }
            // 已支付退款的座位在锁座记录里是 SOLD，目标是 NO_SOLD。
            // 这是合法的 SOLD → RELEASED 迁移，不能按未支付取消的 LOCK 守卫拒绝。
            // 迁移脚本给历史锁座记录补的默认值是 LOCKED，因此还要按座位实际状态兜底识别：
            // 只要票已经 SOLD，本次 NO_SOLD 目标就是退款回迁，而不是未支付取消。
            boolean inferredRefund = lockStatus == OrderLockStatus.SOLD.getCode()
                    || seatList.stream().anyMatch(seat ->
                    Objects.equals(seat.getSellStatus(), SellStatus.SOLD.getCode()));
            refunding = !targetSold && (Objects.equals(operateStatus, OrderStatus.REFUND)
                    || (operateStatus == null && inferredRefund));
        } else if (!targetSold && Objects.equals(operateStatus, OrderStatus.REFUND)) {
            // 历史数据可能没有锁座记录，但显式退款仍应允许回迁。
            refunding = true;
        } else if (v2Order && orderNumber != null) {
            // 新链路所有 V2 订单都应该有锁座记录；缺失说明是历史数据或数据被清理。
            // 不直接失败，避免支付/取消因一条旧数据永久卡死，但记录告警供巡检。
            log.warn("节目数据操作缺少订单锁座记录，按历史数据继续 programId : {} orderNumber : {} targetSellStatus : {}",
                    programOperateDataDto.getProgramId(), orderNumber, targetSellStatus);
        }

        // 幂等防御：若所有待操作座位均已处于目标状态（支付目标为 SOLD / 取消目标为 NO_SOLD），
        // 说明前序调用已成功落库并完成了库存增减（或为网络抖动/MQ 重试请求），直接幂等返回 true。
        // 防范风险：
        // 1. V2 模式下取消重试因座位已被置为 NO_SOLD（非 LOCK）抛出 SEAT_IS_NOT_NOT_LOCK 导致打入死信队列；
        // 2. V2 模式下支付重试因座位已被置为 SOLD（非 LOCK）抛出 SEAT_IS_NOT_NOT_LOCK；
        // 3. V1 模式下取消重试重复增加库存导致余票虚增超卖；
        // 4. V1 模式下支付重试因座位已为 SOLD 抛出 SEAT_SOLD 异常。
        boolean allTarget = seatList.stream()
                .allMatch(seat -> Objects.equals(seat.getSellStatus(), targetSellStatus));
        if (allTarget) {
            log.info("operateProgramData 座位已全部处于目标状态，触发幂等返回成功 programId : {} orderVersion : {} targetSellStatus : {} seatIdList : {}",
                    programOperateDataDto.getProgramId(), orderVersion, targetSellStatus, seatIdList);
            updateOrderLockRecordStatus(lockRecord, targetSellStatus);
            return true;
        }

        // V1：直接在 DB 检查 SOLD 并更新（无 LOCK 中间态）；orderVersion 为空按历史版本语义处理
        if (!ProgramOrderVersion.V2_VERSION.getValue().equals(orderVersion)) {
            // V1：无 LOCK 中间态，按请求的 sellStatus 直接落库。
            // 支付（SOLD）：座位置 SOLD 并扣减 remain；取消（NO_SOLD）：座位置 NO_SOLD 并归还 remain。
            // 必须按 sellStatus 分流：一律按支付处理会把取消写成 SOLD 并扣库存。
            boolean toSold = Objects.equals(programOperateDataDto.getSellStatus(), SellStatus.SOLD.getCode());
            for (Seat seat : seatList) {
                if (toSold && Objects.equals(seat.getSellStatus(), SellStatus.SOLD.getCode())) {
                    throw new TicketFlowFrameException(BaseCode.SEAT_SOLD);
                }
            }
            LambdaUpdateWrapper<Seat> seatLambdaUpdateWrapper =
                    Wrappers.lambdaUpdate(Seat.class)
                            .eq(Seat::getProgramId, programOperateDataDto.getProgramId())
                            .in(Seat::getId, seatIdList);
            Seat updateSeat = new Seat();
            updateSeat.setSellStatus(toSold ? SellStatus.SOLD.getCode() : SellStatus.NO_SOLD.getCode());
            seatMapper.update(updateSeat, seatLambdaUpdateWrapper);
            // 逐票档扣减/归还库存：复用带 remain_number 下限保护的单条 SQL，
            // 逐票档调用，不能用 `<foreach>` 拼接多条 UPDATE（多票档时是非法 SQL）。
            if (toSold) {
                for (TicketCategoryCountDto ticketCategoryCountDto : programOperateDataDto.getTicketCategoryCountDtoList()) {
                    int affected = ticketCategoryMapper.reduceRemainNumber(ticketCategoryCountDto.getCount(),
                            ticketCategoryCountDto.getTicketCategoryId(), programOperateDataDto.getProgramId());
                    if (affected <= 0) {
                        throw new TicketFlowFrameException(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT);
                    }
                }
            } else {
                // V1 取消同样只回补真正迁移的座位，避免部分重试时按请求 count 重复加库存。
                Map<Long, Long> transitionCountMap = seatList.stream()
                        .filter(seat -> !Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode()))
                        .collect(Collectors.groupingBy(Seat::getTicketCategoryId, Collectors.counting()));
                for (TicketCategoryCountDto ticketCategoryCountDto : programOperateDataDto.getTicketCategoryCountDtoList()) {
                    long transitionCount = transitionCountMap.getOrDefault(
                            ticketCategoryCountDto.getTicketCategoryId(), 0L);
                    if (transitionCount <= 0) {
                        continue;
                    }
                    int affected = ticketCategoryMapper.increaseRemainNumber(transitionCount,
                            ticketCategoryCountDto.getTicketCategoryId(), programOperateDataDto.getProgramId());
                    if (affected <= 0) {
                        throw new TicketFlowFrameException(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT);
                    }
                }
            }
        } else {
            // V2：支付只能是 LOCK→SOLD；未支付取消是 LOCK→NO_SOLD；
            // 已支付退款是 SOLD→NO_SOLD（锁座记录状态为 SOLD）。
            if (!targetSold && lockRecord == null) {
                // 历史数据没有锁座记录时无法区分取消/退款：允许 LOCK 与 SOLD 两种源状态，
                // 但下面只按“真正发生迁移的座位”回补库存，重复执行不会虚增。
                refunding = Objects.equals(operateStatus, OrderStatus.REFUND)
                        || (operateStatus == null && seatList.stream()
                        .anyMatch(seat -> Objects.equals(seat.getSellStatus(), SellStatus.SOLD.getCode())));
            }
            for (Seat seat : seatList) {
                if (targetSold) {
                    if (!Objects.equals(seat.getSellStatus(), SellStatus.LOCK.getCode())) {
                        throw new TicketFlowFrameException(BaseCode.SEAT_IS_NOT_NOT_LOCK);
                    }
                    continue;
                }
                if (refunding) {
                    if (!Objects.equals(seat.getSellStatus(), SellStatus.LOCK.getCode())
                            && !Objects.equals(seat.getSellStatus(), SellStatus.SOLD.getCode())
                            && !Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
                        throw new TicketFlowFrameException(BaseCode.SEAT_OPERATE_IS_NOT_NOT_SOLD_OR_SOLD);
                    }
                } else if (!Objects.equals(seat.getSellStatus(), SellStatus.LOCK.getCode())
                        && !Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
                    throw new TicketFlowFrameException(BaseCode.SEAT_IS_NOT_NOT_LOCK);
                }
            }

            Seat updateSeat = new Seat();
            List<TicketCategoryCountDto> ticketCategoryCountDtoList = programOperateDataDto.getTicketCategoryCountDtoList();
            //订单支付成功的操作
            if (targetSold) {
                updateSeat.setSellStatus(SellStatus.SOLD.getCode());
                LambdaUpdateWrapper<Seat> seatLambdaUpdateWrapper =
                        Wrappers.lambdaUpdate(Seat.class)
                                .eq(Seat::getProgramId, programOperateDataDto.getProgramId())
                                .in(Seat::getId, seatIdList);
                seatMapper.update(updateSeat, seatLambdaUpdateWrapper);
            } else if (Objects.equals(programOperateDataDto.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
                //订单取消的操作：无论 NO_SOLD 还是 LOCK 都置回 NO_SOLD
                updateSeat.setSellStatus(SellStatus.NO_SOLD.getCode());
                LambdaUpdateWrapper<Seat> seatLambdaUpdateWrapper =
                        Wrappers.lambdaUpdate(Seat.class)
                                .eq(Seat::getProgramId, programOperateDataDto.getProgramId())
                                .in(Seat::getId, seatIdList);
                seatMapper.update(updateSeat, seatLambdaUpdateWrapper);
                // 只回补本次真正发生状态迁移的座位。不能直接使用请求里的 count：
                // 部分座位已经是 NO_SOLD 时（重试/重复消息），按 count 回补会虚增余票。
                Map<Long, Long> transitionCountMap = seatList.stream()
                        .filter(seat -> !Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode()))
                        .collect(Collectors.groupingBy(Seat::getTicketCategoryId, Collectors.counting()));
                for (TicketCategoryCountDto ticketCategoryCountDto : ticketCategoryCountDtoList) {
                    long transitionCount = transitionCountMap.getOrDefault(
                            ticketCategoryCountDto.getTicketCategoryId(), 0L);
                    if (transitionCount <= 0) {
                        continue;
                    }
                    int affected = ticketCategoryMapper.increaseRemainNumber(
                            transitionCount, ticketCategoryCountDto.getTicketCategoryId(),
                            programOperateDataDto.getProgramId());
                    if (affected <= 0) {
                        throw new TicketFlowFrameException(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT);
                    }
                }
            }
        }
        updateOrderLockRecordStatus(lockRecord, targetSellStatus);
        return true;
    }

    /**
     * 查询座位当前售卖状态（只读，不做任何状态变更）。
     * 订单服务支付/取消后用它核对 DB 是否已经收敛到目标状态：
     * operateProgramData 的响应可能丢失，重试前先把"已生效"和"没生效"分开。
     * 查不到的座位不返回（调用方按缺失处理，视为未收敛）。
     */
    public List<SeatSellStatusVo> selectSeatSellStatus(SeatSellStatusDto seatSellStatusDto) {
        List<Long> seatIdList = seatSellStatusDto.getSeatIdList();
        // 空列表直接返回，避免 "id IN ()" 触发 SQL 解析异常
        if (CollectionUtil.isEmpty(seatIdList)) {
            return new ArrayList<>();
        }
        List<Seat> seatList = seatMapper.selectList(
                Wrappers.lambdaQuery(Seat.class)
                        .eq(Seat::getProgramId, seatSellStatusDto.getProgramId())
                        .in(Seat::getId, seatIdList));
        if (CollectionUtil.isEmpty(seatList)) {
            return new ArrayList<>();
        }
        List<SeatSellStatusVo> seatSellStatusVoList = new ArrayList<>(seatList.size());
        for (Seat seat : seatList) {
            SeatSellStatusVo seatSellStatusVo = new SeatSellStatusVo();
            seatSellStatusVo.setSeatId(seat.getId());
            seatSellStatusVo.setSellStatus(seat.getSellStatus());
            seatSellStatusVoList.add(seatSellStatusVo);
        }
        return seatSellStatusVoList;
    }

    private OrderLockRecord findOrderLockRecord(Long programId, Long orderNumber) {
        if (programId == null || orderNumber == null) {
            return null;
        }
        return orderLockRecordMapper.selectOne(Wrappers.lambdaQuery(OrderLockRecord.class)
                .eq(OrderLockRecord::getProgramId, programId)
                .eq(OrderLockRecord::getOrderNumber, orderNumber));
    }

    private void updateOrderLockRecordStatus(OrderLockRecord lockRecord, Integer targetSellStatus) {
        if (lockRecord == null || lockRecord.getId() == null) {
            return;
        }
        int targetLockStatus = Objects.equals(targetSellStatus, SellStatus.SOLD.getCode())
                ? OrderLockStatus.SOLD.getCode() : OrderLockStatus.RELEASED.getCode();
        orderLockRecordMapper.update(null, Wrappers.lambdaUpdate(OrderLockRecord.class)
                .eq(OrderLockRecord::getProgramId, lockRecord.getProgramId())
                .eq(OrderLockRecord::getOrderNumber, lockRecord.getOrderNumber())
                .set(OrderLockRecord::getLockStatus, targetLockStatus)
                .set(OrderLockRecord::getEditTime, DateUtils.now()));
    }

    private void writeSeatOwnerAfterCommit(Long programId, Long orderNumber, List<Long> seatIdList) {
        if (CollectionUtil.isEmpty(seatIdList)) {
            return;
        }
        runAfterCommit(() -> {
            try {
                java.util.Map<String, String> owners = seatIdList.stream()
                        .collect(Collectors.toMap(String::valueOf, ignored -> String.valueOf(orderNumber),
                                (left, right) -> right));
                redisCache.putHash(RedisKeyBuild.createRedisKey(
                                RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER, programId),
                        owners, 1800, TimeUnit.SECONDS);
            } catch (Exception e) {
                log.error("锁座成功后写 Redis 座位归属失败 programId : {} orderNumber : {}",
                        programId, orderNumber, e);
            }
        });
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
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
    private void preloadTicketUserList(Integer highHeat) {
        if (Objects.equals(highHeat, BusinessStatus.NO.getCode())) {
            return;
        }
        String userId = BaseParameterHolder.getParameter(USER_ID);
        String code = BaseParameterHolder.getParameter(CODE);
        if (StringUtil.isEmpty(userId) || StringUtil.isEmpty(code)) {
            return;
        }
        Boolean userLogin =
                redisCache.hasKey(RedisKeyBuild.createRedisKey(RedisKeyManage.USER_LOGIN, code, userId));
        if (!userLogin) {
            return;
        }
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
    }

    /**
     * 异步预热当前登录用户对该节目的下单数量到 Redis。
     * 用于下单时的限购校验（防止超限），减少同步 RPC 调用。
     * TTL = tokenExpireTime + 1 分钟，与登录态过期时间对齐。
     */
    private void preloadAccountOrderCount(Long programId) {
        String userId = BaseParameterHolder.getParameter(USER_ID);
        String code = BaseParameterHolder.getParameter(CODE);
        if (StringUtil.isEmpty(userId) || StringUtil.isEmpty(code)) {
            return;
        }
        Boolean userLogin =
                redisCache.hasKey(RedisKeyBuild.createRedisKey(RedisKeyManage.USER_LOGIN, code, userId));
        if (!userLogin) {
            return;
        }
        BusinessThreadPool.execute(() -> ensureAccountOrderCountCached(Long.parseLong(userId), programId));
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

