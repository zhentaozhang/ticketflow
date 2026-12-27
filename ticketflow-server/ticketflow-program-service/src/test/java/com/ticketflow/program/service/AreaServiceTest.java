package com.ticketflow.program.service;

import com.ticketflow.program.service.program.AreaService;

import com.ticketflow.core.SpringUtil;
import com.ticketflow.program.dto.AreaGetDto;
import com.ticketflow.program.dto.AreaSelectDto;
import com.ticketflow.program.entity.Area;
import com.ticketflow.program.mapper.AreaMapper;
import com.ticketflow.program.vo.AreaVo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 地区服务测试：城市/热点列表本地缓存、按 id 批量查询顺序与缺失处理、当前城市与单条查询。
 */
@ExtendWith(MockitoExtension.class)
class AreaServiceTest {

    @Mock
    private AreaMapper areaMapper;

    private AreaService areaService;

    @BeforeAll
    static void initSpringUtil() {
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.getEnvironment()).thenReturn(mock(ConfigurableEnvironment.class));
        new SpringUtil().initialize(context);
    }

    @AfterAll
    static void clearSpringUtil() {
        new SpringUtil().initialize(null);
    }

    @BeforeEach
    void setUp() {
        areaService = new AreaService(areaMapper);
    }

    @Test
    void selectCityDataShouldCacheWithinLocalCaffeine() {
        Area area = new Area();
        area.setName("北京");
        when(areaMapper.selectList(any())).thenReturn(List.of(area));

        List<AreaVo> first = areaService.selectCityData();
        List<AreaVo> second = areaService.selectCityData();

        assertEquals("北京", first.get(0).getName());
        assertEquals("北京", second.get(0).getName());
        verify(areaMapper, times(1)).selectList(any());
    }

    @Test
    void selectByIdListShouldConvertAreasAndCacheById() {
        Area area = new Area();
        area.setId(1L);
        area.setName("北京");
        when(areaMapper.selectList(any())).thenReturn(List.of(area));
        AreaSelectDto dto = new AreaSelectDto();
        dto.setIdList(List.of(1L));

        List<AreaVo> first = areaService.selectByIdList(dto);
        List<AreaVo> second = areaService.selectByIdList(dto);

        assertEquals(1, first.size());
        assertEquals("北京", first.get(0).getName());
        assertEquals("北京", second.get(0).getName());
        verify(areaMapper, times(1)).selectList(any());
    }

    @Test
    void getByIdShouldReturnAreaVoWhenExist() {
        Area area = new Area();
        area.setName("上海");
        when(areaMapper.selectOne(any())).thenReturn(area);
        AreaGetDto dto = new AreaGetDto();
        dto.setId(3L);

        AreaVo result = areaService.getById(dto);

        assertNotNull(result);
        assertEquals("上海", result.getName());
    }

    @Test
    void getByIdShouldReturnEmptyVoWhenNotExist() {
        when(areaMapper.selectOne(any())).thenReturn(null);
        AreaGetDto dto = new AreaGetDto();
        dto.setId(3L);

        AreaVo result = areaService.getById(dto);

        assertNull(result.getName());
    }

    @Test
    void currentShouldReturnArea() {
        Area area = new Area();
        area.setName("北京");
        when(areaMapper.selectOne(any())).thenReturn(area);

        AreaVo result = areaService.current();

        assertEquals("北京", result.getName());
    }

    @Test
    void hotShouldReturnAreas() {
        Area area = new Area();
        area.setName("北京");
        when(areaMapper.selectList(any())).thenReturn(List.of(area));

        List<AreaVo> result = areaService.hot();

        assertEquals(1, result.size());
        assertEquals("北京", result.get(0).getName());
    }
}
