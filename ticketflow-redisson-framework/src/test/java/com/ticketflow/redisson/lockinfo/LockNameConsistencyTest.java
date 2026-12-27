package com.ticketflow.redisson.lockinfo;

import com.ticketflow.core.SpringUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;

import static com.ticketflow.constant.Constant.DEFAULT_PREFIX_DISTINCTION_NAME;
import static com.ticketflow.constant.Constant.PREFIX_DISTINCTION_NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

/**
 * 锁名一致性契约测试：注解解析与锁信息处理器生成的锁名前缀必须一致。
 */
@ExtendWith(MockitoExtension.class)
class LockNameConsistencyTest {

    private static final String SERVICE_LOCK_PREFIX = "SERVICE_LOCK";

    @Mock
    private ConfigurableApplicationContext applicationContext;

    @Mock
    private ConfigurableEnvironment environment;

    private final ServiceLockInfoHandle lockInfoHandle = new ServiceLockInfoHandle();

    @BeforeEach
    void setUp() {
        when(applicationContext.getEnvironment()).thenReturn(environment);
        when(environment.getProperty(PREFIX_DISTINCTION_NAME, DEFAULT_PREFIX_DISTINCTION_NAME))
                .thenReturn("test-prefix");
        // 走容器真实的初始化入口：前缀在 initialize 时一次性读入并缓存，只改字段不会生效
        new SpringUtil().initialize(applicationContext);
    }

    @AfterEach
    void tearDown() {
        new SpringUtil().initialize(null);
    }

    @Test
    void buildLockNameShouldUseSamePrefixAsAnnotationEntry() {
        String lockName = lockInfoHandle.buildLockName("UPDATE_ORDER_STATUS_LOCK", new String[]{"1001"});
        assertEquals("test-prefix-" + SERVICE_LOCK_PREFIX + ":UPDATE_ORDER_STATUS_LOCK:1001", lockName);
    }
}