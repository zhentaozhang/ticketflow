package com.ticketflow.user.service;

import com.ticketflow.core.SpringUtil;
import com.ticketflow.contract.dto.GetChannelDataByCodeDto;
import com.ticketflow.user.entity.ChannelTableData;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.user.mapper.ChannelDataMapper;
import com.ticketflow.contract.vo.GetChannelDataVo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 渠道数据服务测试：内部调用返回密钥字段，渠道不存在或未启用时抛异常。
 */
@ExtendWith(MockitoExtension.class)
class UserChannelDataServiceTest {

    @Mock
    private ChannelDataMapper channelDataMapper;

    private UserChannelDataService channelDataService;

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
        channelDataService = new UserChannelDataService(channelDataMapper);
    }

    @Test
    void getSecretByCodeShouldReturnSecretFieldsForInternalCall() {
        ChannelTableData channelData = new ChannelTableData();
        channelData.setCode("2");
        channelData.setDataSecretKey("data-private-key");
        channelData.setTokenSecret("token-secret");
        when(channelDataMapper.selectOne(any())).thenReturn(channelData);

        GetChannelDataByCodeDto dto = new GetChannelDataByCodeDto();
        dto.setCode("2");

        GetChannelDataVo result = channelDataService.getSecretByCode(dto);

        assertEquals("data-private-key", result.getDataSecretKey());
        assertEquals("token-secret", result.getTokenSecret());
    }

    @Test
    void getSecretByCodeShouldThrowWhenChannelNotExistOrNotRunning() {
        when(channelDataMapper.selectOne(any())).thenReturn(null);

        GetChannelDataByCodeDto dto = new GetChannelDataByCodeDto();
        dto.setCode("2");

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> channelDataService.getSecretByCode(dto));
        assertEquals(BaseCode.CHANNEL_DATA_NOT_EXIST.getCode(), exception.getCode());
    }
}
