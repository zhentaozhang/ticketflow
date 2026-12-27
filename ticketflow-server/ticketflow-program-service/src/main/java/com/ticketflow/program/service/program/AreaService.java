package com.ticketflow.program.service.program;

import cn.hutool.core.bean.BeanUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticketflow.program.dto.AreaGetDto;
import com.ticketflow.program.dto.AreaSelectDto;
import com.ticketflow.program.entity.Area;
import com.ticketflow.enums.BusinessStatus;
import com.ticketflow.program.mapper.AreaMapper;
import com.ticketflow.program.enums.AreaType;
import com.ticketflow.program.vo.AreaVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 地区数据服务——省/市/区三级联动及热点城市查询。
 * <p>
 * 行政区划是静态配置数据：进程内 Caffeine 缓存（maximumSize=1000, expireAfterWrite=1h），
 * 避免查节目详情/列表时的跨服务 RPC 与重复查库。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AreaService {

    /**
     * 热点地区的展示名（运营数据）。
     * d_area 上只有 parent_id / type 两个索引，按 name 查会全表扫；缓存把这次全表扫压到每实例每小时一次。
     */
    private static final List<String> HOT_AREA_NAMES = List.of(
            "全国", "北京", "上海", "深圳", "广州", "杭州", "天津", "重庆", "成都", "中国香港");

    /** 本地缓存上限与 1 小时 TTL：运营数据变更靠 TTL 收敛，同时防止无界增长。 */
    private static final long CACHE_MAX_SIZE = 1000L;
    private static final long CACHE_EXPIRE_HOURS = 1L;

    /** 「当前城市」的默认 id。 */
    @Value("${ticketflow.area.current-id:2}")
    private Long currentAreaId = 2L;

    private final AreaMapper areaMapper;

    private final Cache<Long, AreaVo> areaByIdCache = Caffeine.newBuilder()
            .maximumSize(CACHE_MAX_SIZE)
            .expireAfterWrite(CACHE_EXPIRE_HOURS, TimeUnit.HOURS)
            .build();

    private final Cache<String, List<AreaVo>> areaListCache = Caffeine.newBuilder()
            .maximumSize(CACHE_MAX_SIZE)
            .expireAfterWrite(CACHE_EXPIRE_HOURS, TimeUnit.HOURS)
            .build();

    /**
     * 城市选择列表：直辖市 + 归属地/省会城市，Caffeine 缓存 1 小时，返回副本。
     */
    public List<AreaVo> selectCityData() {
        List<AreaVo> cached = areaListCache.get("CITY", key -> {
            final LambdaQueryWrapper<Area> lambdaQueryWrapper = Wrappers.lambdaQuery(Area.class)
                    .eq(Area::getType, AreaType.MUNICIPALITIES.getCode())
                    .or(wrapper -> wrapper
                            .eq(Area::getType, AreaType.PROVINCE.getCode())
                            .eq(Area::getMunicipality, BusinessStatus.YES.getCode()));
            List<Area> areas = areaMapper.selectList(lambdaQueryWrapper);
            return BeanUtil.copyToList(areas, AreaVo.class);
        });
        return copyList(cached);
    }

    /**
     * 按 id 批量查询地区：按入参顺序返回，缺失的 id 跳过，缓存 1 小时。
     *
     * @param areaSelectDto 地区 id 列表
     * @return 命中的地区列表（可能为空）
     */
    public List<AreaVo> selectByIdList(AreaSelectDto areaSelectDto) {
        List<Long> ids = areaSelectDto.getIdList();
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        Map<Long, AreaVo> areaMap = areaByIdCache.getAll(ids, keys -> {
            final LambdaQueryWrapper<Area> lambdaQueryWrapper = Wrappers.lambdaQuery(Area.class)
                    .in(Area::getId, keys);
            List<Area> areas = areaMapper.selectList(lambdaQueryWrapper);
            Map<Long, AreaVo> loaded = new HashMap<>(areas.size());
            for (Area area : areas) {
                AreaVo vo = new AreaVo();
                BeanUtil.copyProperties(area, vo);
                loaded.put(area.getId(), vo);
            }
            return loaded;
        });
        return ids.stream()
                .distinct()
                .map(areaMap::get)
                .filter(Objects::nonNull)
                .map(this::copy)
                .collect(Collectors.toList());
    }

    /**
     * 按 id 查询单个地区（走本地缓存）。
     *
     * @param areaGetDto 地区 id
     * @return 地区信息，不存在返回 null
     */
    public AreaVo getById(AreaGetDto areaGetDto) {
        // 热点路径：info 级日志 + 每请求一次 JSON 序列化是纯开销，排障时也不需要它
        if (log.isDebugEnabled()) {
            log.debug("地区服务调用 getById:{}", JSON.toJSONString(areaGetDto));
        }
        return getAreaVoById(areaGetDto.getId());
    }

    /**
     * 当前城市（配置 {@code ticketflow.area.current-id}，默认 2）。
     */
    public AreaVo current() {
        return getAreaVoById(currentAreaId);
    }

    /**
     * 热点城市列表（Caffeine 缓存 1 小时）。
     */
    public List<AreaVo> hot() {
        List<AreaVo> cached = areaListCache.get("HOT", key -> {
            final LambdaQueryWrapper<Area> lambdaQueryWrapper = Wrappers.lambdaQuery(Area.class)
                    .in(Area::getName, HOT_AREA_NAMES);
            List<Area> areas = areaMapper.selectList(lambdaQueryWrapper);
            return BeanUtil.copyToList(areas, AreaVo.class);
        });
        return copyList(cached);
    }

    private AreaVo getAreaVoById(Long id) {
        if (Objects.isNull(id)) {
            return new AreaVo();
        }
        AreaVo cached = areaByIdCache.get(id, key -> {
            final LambdaQueryWrapper<Area> lambdaQueryWrapper = Wrappers.lambdaQuery(Area.class)
                    .eq(Area::getId, key);
            Area area = areaMapper.selectOne(lambdaQueryWrapper);
            if (Objects.isNull(area)) {
                return null;
            }
            AreaVo areaVo = new AreaVo();
            BeanUtil.copyProperties(area, areaVo);
            return areaVo;
        });
        return Objects.isNull(cached) ? new AreaVo() : copy(cached);
    }

    private List<AreaVo> copyList(List<AreaVo> source) {
        return source == null ? List.of() : source.stream().map(this::copy).collect(Collectors.toList());
    }

    private AreaVo copy(AreaVo source) {
        AreaVo target = new AreaVo();
        BeanUtil.copyProperties(source, target);
        return target;
    }
}
