package com.ticketflow.user.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.constant.Constant;
import com.ticketflow.contract.dto.TicketUserDto;
import com.ticketflow.contract.dto.TicketUserListDto;
import com.ticketflow.user.entity.TicketUser;
import com.ticketflow.user.entity.User;
import com.ticketflow.user.mapper.TicketUserMapper;
import com.ticketflow.user.mapper.UserMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.threadlocal.BaseParameterHolder;
import com.ticketflow.contract.vo.TicketUserVo;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 购票人接口的越权回归用例。
 * <p>
 * 购票人列表会返回真实姓名、证件类型与证件号，属于个人敏感信息。接口不能直接使用请求体里的
 * {@code userId} 查库，否则任意登录用户只要把 userId 改成别人的值，就能读到别人的常用联系人。
 * 必须以网关注入的 {@code user_id} 为准，请求体里的 userId 只在内部调用（无上下文身份）时生效。
 */
class TicketUserServiceAuthorizationTest {

    private static final Long CURRENT_USER_ID = 1001L;
    private static final Long OTHER_USER_ID = 2002L;

    private TicketUserService ticketUserService;
    private TicketUserMapper ticketUserMapper;
    private UserMapper userMapper;
    private UidGenerator uidGenerator;
    private RedisCache redisCache;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), TicketUser.class);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ticketUserMapper = mock(TicketUserMapper.class);
        userMapper = mock(UserMapper.class);
        uidGenerator = mock(UidGenerator.class);
        redisCache = mock(RedisCache.class);
        ticketUserService = new TicketUserService(ticketUserMapper, userMapper, uidGenerator, redisCache);
        // 缓存未命中 → 执行回源逻辑，这样断言能落到真实查询条件上
        when(redisCache.getValueIsList(any(), eq(TicketUserVo.class), any(), anyLong(), any()))
                .thenAnswer(invocation -> ((Supplier<List<TicketUserVo>>) invocation.getArgument(2)).get());
        when(ticketUserMapper.selectList(any(Wrapper.class))).thenReturn(new ArrayList<>());
    }

    @AfterEach
    void tearDown() {
        BaseParameterHolder.removeParameter(Constant.USER_ID);
    }

    @Test
    @DisplayName("列表查询忽略请求体里的 userId，只查登录用户自己的购票人")
    void listShouldUseGatewayIdentity() {
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(CURRENT_USER_ID));
        TicketUserListDto dto = new TicketUserListDto();
        dto.setUserId(OTHER_USER_ID);

        ticketUserService.list(dto);

        Collection<Object> params = capturedQueryParams();
        assertTrue(params.contains(CURRENT_USER_ID), "必须按登录用户 id 查询");
        assertFalse(params.contains(OTHER_USER_ID), "不得按请求体里的 userId 查询");
    }

    @Test
    @DisplayName("新增购票人时把归属改成登录用户，避免写到别人账号下")
    void addShouldBindCurrentUser() {
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(CURRENT_USER_ID));
        User user = new User();
        user.setId(CURRENT_USER_ID);
        when(userMapper.selectById(CURRENT_USER_ID)).thenReturn(user);
        when(uidGenerator.getUid()).thenReturn(9L);

        TicketUserDto dto = new TicketUserDto();
        dto.setUserId(OTHER_USER_ID);
        dto.setIdType(1);
        dto.setIdNumber("110101199001010011");

        ticketUserService.add(dto);

        assertEquals(CURRENT_USER_ID, dto.getUserId());
        ArgumentCaptor<TicketUser> captor = ArgumentCaptor.forClass(TicketUser.class);
        verify(ticketUserMapper).insert(captor.capture());
        assertEquals(CURRENT_USER_ID, captor.getValue().getUserId());
    }

    @Test
    @DisplayName("内部调用没有上下文身份时，仍然按入参 userId 查询")
    void listShouldFallbackToParamWithoutContext() {
        TicketUserListDto dto = new TicketUserListDto();
        dto.setUserId(OTHER_USER_ID);

        ticketUserService.list(dto);

        Collection<Object> params = capturedQueryParams();
        assertTrue(params.contains(OTHER_USER_ID));
    }

    @SuppressWarnings("unchecked")
    private Collection<Object> capturedQueryParams() {
        ArgumentCaptor<Wrapper<TicketUser>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(ticketUserMapper).selectList(captor.capture());
        AbstractWrapper<TicketUser, ?, ?> wrapper = (AbstractWrapper<TicketUser, ?, ?>) captor.getValue();
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs().values();
    }
}