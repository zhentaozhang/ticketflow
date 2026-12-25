package com.ticketflow.program.service.program;


import cn.hutool.core.bean.BeanUtil;
import lombok.RequiredArgsConstructor;
import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.program.dto.ParentProgramCategoryDto;
import com.ticketflow.program.dto.ProgramCategoryDto;
import com.ticketflow.program.entity.ProgramCategory;
import com.ticketflow.program.mapper.ProgramCategoryMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.servicelock.annotation.ServiceLock;
import com.ticketflow.program.vo.ProgramCategoryVo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.core.DistributedLockConstants.PROGRAM_CATEGORY_LOCK;

/**
 * 节目分类服务。
 * 管理父子分类层级，缓存到 Redis 供首页导航使用。
 * 修改时 @ServiceLock 保证分类数据的一致性
 */
@Service
@RequiredArgsConstructor
public class ProgramCategoryService {

    private final ProgramCategoryMapper programCategoryMapper;
    private final RedisCache redisCache;
    /**
     * 通过代理调用 {@link #programCategoryRedisDataInit()}，否则自调用会绕过 {@code @ServiceLock}。
     * 构造器自注入会触发 BeanCurrentlyInCreationException，必须用 setter 注入。
     */
    @Lazy
    @Autowired
    private ProgramCategoryService programCategoryService;
    /**
     * 按类型查询节目分类。
     *
     * @param programCategoryDto 分类查询参数
     * @return 节目分类 Vo 列表
     */
    public List<ProgramCategoryVo> selectByType(ProgramCategoryDto programCategoryDto) {
        LambdaQueryWrapper<ProgramCategory> lambdaQueryWrapper = Wrappers.lambdaQuery(ProgramCategory.class)
                .eq(ProgramCategory::getType, programCategoryDto.getType());
        List<ProgramCategory> programCategories = programCategoryMapper.selectList(lambdaQueryWrapper);
        return BeanUtil.copyToList(programCategories, ProgramCategoryVo.class);
    }

    /**
     * 按父分类 ID 查询子分类列表。
     *
     * @param parentProgramCategoryDto 父分类查询参数
     * @return 子分类 Vo 列表
     */
    public List<ProgramCategoryVo> selectByParentProgramCategoryId(ParentProgramCategoryDto parentProgramCategoryDto) {
        LambdaQueryWrapper<ProgramCategory> lambdaQueryWrapper = Wrappers.lambdaQuery(ProgramCategory.class)
                .eq(ProgramCategory::getParentId, parentProgramCategoryDto.getParentProgramCategoryId());
        List<ProgramCategory> programCategories = programCategoryMapper.selectList(lambdaQueryWrapper);
        return BeanUtil.copyToList(programCategories, ProgramCategoryVo.class);
    }

    /**
     * 从 Redis Hash 获取单个分类。
     * 缓存未命中时触发全量初始化回填。
     *
     * @param programCategoryId 分类 ID
     * @return 节目分类实体
     */
    public ProgramCategory getProgramCategory(Long programCategoryId) {
        ProgramCategory programCategory = redisCache.getForHash(RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_CATEGORY_HASH), String.valueOf(programCategoryId), ProgramCategory.class);
        if (Objects.isNull(programCategory)) {
            Map<String, ProgramCategory> programCategoryMap = programCategoryService.programCategoryRedisDataInit();
            return programCategoryMap.get(String.valueOf(programCategoryId));
        }
        return programCategory;
    }

    /**
     * 全量初始化分类数据到 Redis Hash。
     * 写锁防止并发重复加载导致缓存不一致。
     *
     * @return 分类 ID 到实体的 Map
     */
    @ServiceLock(lockType = LockType.Write, name = PROGRAM_CATEGORY_LOCK, keys = {"#all"})
    public Map<String, ProgramCategory> programCategoryRedisDataInit() {
        // 写锁保护：全量从 DB 加载分类数据写入 Redis Hash（避免并发重复加载导致缓存不一致）
        Map<String, ProgramCategory> programCategoryMap = new HashMap<>(64);
        QueryWrapper<ProgramCategory> lambdaQueryWrapper = Wrappers.emptyWrapper();
        List<ProgramCategory> programCategoryList = programCategoryMapper.selectList(lambdaQueryWrapper);
        if (CollectionUtil.isNotEmpty(programCategoryList)) {
            programCategoryMap = programCategoryList.stream().collect(
                    Collectors.toMap(p -> String.valueOf(p.getId()), p -> p, (v1, v2) -> v2));
            redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_CATEGORY_HASH),
                    programCategoryMap, 24, TimeUnit.HOURS);
        }
        return programCategoryMap;
    }
}
