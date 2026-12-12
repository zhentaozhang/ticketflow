package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.AreaGetDto;
import com.ticketflow.dto.AreaSelectDto;
import com.ticketflow.entity.Area;
import com.ticketflow.service.enums.AreaType;
import com.ticketflow.enums.BusinessStatus;
import com.ticketflow.mapper.AreaMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.vo.AreaVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 地区数据服务——省/市/区三级联动及经纬度查询。
 * <p>
 * 数据缓存在 Redis 中，
 * 支持根据父级 ID 获取子级地区列表
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AreaService {

    /**
     * 热点地区的展示名（运营数据）。
     * <p>
     * d_area 上只有 parent_id / type 两个索引，按 name 查必然全表扫。
     * 这个接口不需要登录态、路由桶给到 300qps，等于给外部一个"每秒 300 次全表扫"的把手。
     * 热点城市集合是**静态运营数据**（一年也改不了几次），所以这里用缓存把"全表扫"压成
     * "每个实例每天一次"：不猜 id，也不改数据契约。
     */
    private static final List<String> HOT_AREA_NAMES = List.of(
            "全国", "北京", "上海", "深圳", "广州", "杭州", "天津", "重庆", "成都", "中国香港");



    /** 「当前城市」的默认 id。 */
    @Value("${ticketflow.area.current-id:2}")
    private Long currentAreaId = 2L;

    private final AreaMapper areaMapper;
    private final RedisCache redisCache;
    public List<AreaVo> selectCityData() {
        return redisCache.getValueIsList(
                RedisKeyBuild.createRedisKey(RedisKeyManage.AREA_PROVINCE_LIST),
                AreaVo.class,
                () -> {
                    final LambdaQueryWrapper<Area> lambdaQueryWrapper = Wrappers.lambdaQuery(Area.class)
                            .eq(Area::getType, AreaType.MUNICIPALITIES.getCode())
                            .or(wrapper -> wrapper
                                    .eq(Area::getType, AreaType.PROVINCE.getCode())
                                    .eq(Area::getMunicipality, BusinessStatus.YES.getCode()));
                    List<Area> areas = areaMapper.selectList(lambdaQueryWrapper);
                    return BeanUtil.copyToList(areas, AreaVo.class);
                },
                24,
                TimeUnit.HOURS
        );
    }

    public List<AreaVo> selectByIdList(AreaSelectDto areaSelectDto) {
        final LambdaQueryWrapper<Area> lambdaQueryWrapper = Wrappers.lambdaQuery(Area.class)
                .in(Area::getId, areaSelectDto.getIdList());
        List<Area> areas = areaMapper.selectList(lambdaQueryWrapper);
        return BeanUtil.copyToList(areas, AreaVo.class);
    }

    public AreaVo getById(AreaGetDto areaGetDto) {
        // 热点路径：info 级日志 + 每请求一次 JSON 序列化是纯开销，排障时也不需要它
        if (log.isDebugEnabled()) {
            log.debug("基础服务调用 getById:{}", JSON.toJSONString(areaGetDto));
        }
        final LambdaQueryWrapper<Area> lambdaQueryWrapper = Wrappers.lambdaQuery(Area.class)
                .eq(Area::getId, areaGetDto.getId());
        Area area = areaMapper.selectOne(lambdaQueryWrapper);
        AreaVo areaVo = new AreaVo();
        if (Objects.nonNull(area)) {
            BeanUtil.copyProperties(area, areaVo);
        }
        return areaVo;
    }

    public AreaVo current() {
        final LambdaQueryWrapper<Area> lambdaQueryWrapper = Wrappers.lambdaQuery(Area.class)
                .eq(Area::getId, currentAreaId);
        Area area = areaMapper.selectOne(lambdaQueryWrapper);
        AreaVo areaVo = new AreaVo();
        if (Objects.nonNull(area)) {
            BeanUtil.copyProperties(area, areaVo);
        }
        return areaVo;
    }

    /**
     * 热点城市列表（缓存 24 小时）。
     * <p>
     * 底层仍是按 name 查（全表扫）：靠缓存把它从"每请求一次"降到"每个实例每天一次"。
     * 若将来要彻底消掉这次全表扫，正确的做法是给 d_area(name) 建索引并把热点城市 id 固化到配置里，
     * 而不是在这里硬编码 id（名字可以改，id 才是稳定契约，但 id 需要数据侧的约定）。
     */
    public List<AreaVo> hot() {
        return redisCache.getValueIsList(
                RedisKeyBuild.createRedisKey(RedisKeyManage.AREA_HOT_LIST),
                AreaVo.class,
                () -> {
                    final LambdaQueryWrapper<Area> lambdaQueryWrapper = Wrappers.lambdaQuery(Area.class)
                            .in(Area::getName, HOT_AREA_NAMES);
                    List<Area> areas = areaMapper.selectList(lambdaQueryWrapper);
                    return BeanUtil.copyToList(areas, AreaVo.class);
                },
                24,
                TimeUnit.HOURS);
    }
}