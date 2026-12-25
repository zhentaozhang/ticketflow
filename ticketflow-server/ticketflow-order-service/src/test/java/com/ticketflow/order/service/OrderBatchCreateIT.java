package com.ticketflow.order.service;

import com.ticketflow.order.service.order.OrderBatchCreateService;
import com.ticketflow.order.service.order.OrderService;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.dto.OrderCreateCommand;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.service.domain.BatchCreateResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 微批建单集成测试：真实 MySQL(ShardingSphere) + Redis + Kafka 下 200 条跨分片落库与重复幂等过滤。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
@ActiveProfiles("it")
class OrderBatchCreateIT {

    @Container
    static MySQLContainer mysql = new MySQLContainer(DockerImageName.parse("mysql:8.0"))
            .withPassword("root");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7"))
            .withExposedPorts(6379);

    @Container
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:3.7.0"));

    @DynamicPropertySource
    static void dynamicProps(DynamicPropertyRegistry registry) {
        try (var in = OrderBatchCreateIT.class.getClassLoader()
                .getResourceAsStream("shardingsphere-order-it.yaml")) {
            if (in == null) {
                throw new IllegalStateException("找不到 shardingsphere-order-it.yaml");
            }
            String yaml = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            yaml = yaml.replaceAll("127\\.0\\.0\\.1:\\d+", "127.0.0.1:" + mysql.getFirstMappedPort());
            Path temp = Files.createTempFile("shardingsphere-order-it-batch-", ".yaml");
            temp.toFile().deleteOnExit();
            Files.writeString(temp, yaml);
            registry.add("spring.datasource.url",
                    () -> "jdbc:shardingsphere:absolutepath:" + temp.toAbsolutePath());
        } catch (Exception e) {
            throw new RuntimeException("创建临时 ShardingSphere 配置文件失败", e);
        }
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @Autowired
    private OrderBatchCreateService orderBatchCreateService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderMapper orderMapper;

    @BeforeAll
    static void initSchema() throws Exception {
        List<String> scripts = List.of(
                "1_ticketflow_cloud_create_database.sql",
                "ticketflow_order_0.sql",
                "ticketflow_order_1.sql");
        try (Connection connection = DriverManager.getConnection(
                "jdbc:mysql://127.0.0.1:" + mysql.getFirstMappedPort()
                        + "/?useSSL=false&allowPublicKeyRetrieval=true&allowMultiQueries=true",
                "root", "root");
             Statement statement = connection.createStatement()) {
            for (String script : scripts) {
                statement.execute(Files.readString(findScript(script)));
            }
        }
    }

    private static Path findScript(String name) {
        for (String candidate : List.of(
                Path.of("sql/cloud", name).toString(),
                Path.of("../sql/cloud", name).toString(),
                Path.of("../../sql/cloud", name).toString())) {
            File file = new File(candidate);
            if (file.exists()) {
                return file.toPath();
            }
        }
        throw new IllegalStateException("找不到 sql 脚本: " + name);
    }

    private long geneOrderNumber(long userId, long seq) {
        long base = ((System.currentTimeMillis() % 100_000_000L) << 20) + seq * 64L;
        return base & ~0x3FL | (userId & 0x3FL);
    }

    private OrderCreateMq buildMq(long orderNumber, long userId) {
        OrderCreateMq mq = new OrderCreateMq();
        mq.setIdentifierId(9001L);
        mq.setOrderNumber(orderNumber);
        mq.setProgramId(10L);
        mq.setUserId(userId);
        mq.setProgramTitle("批量集成测试");
        mq.setProgramPermitChooseSeat(1);
        mq.setOrderPrice(new BigDecimal("100.00"));
        mq.setCreateOrderTime(new Date());
        mq.setOrderVersion(2);
        OrderTicketUserCreateDto dto = new OrderTicketUserCreateDto();
        dto.setOrderNumber(orderNumber);
        dto.setProgramId(10L);
        dto.setUserId(userId);
        dto.setTicketUserId(1001L);
        dto.setSeatId(orderNumber % 100000 + 1);
        dto.setSeatInfo("A-1");
        dto.setTicketCategoryId(60L);
        dto.setOrderPrice(new BigDecimal("100.00"));
        dto.setCreateOrderTime(new Date());
        mq.setOrderTicketUserCreateDtoList(List.of(dto));
        return mq;
    }

    @Test
    void batchCreateAcrossShardsShouldPersistAllAndFilterDuplicates() {
        List<OrderCreateMq> messages = new ArrayList<>();
        // 两个 userId 的 bit3 基因不同，分别落 ds_0 / ds_1
        for (int i = 0; i < 200; i++) {
            long userId = i % 2 == 0 ? 1024L : 8L;
            long orderNumber = geneOrderNumber(userId, i + 1);
            messages.add(buildMq(orderNumber, userId));
        }
        // 预先落库 5 单，模拟批内重复
        for (int i = 0; i < 5; i++) {
            OrderCreateCommand domain = new OrderCreateCommand();
            OrderCreateMq source = messages.get(i);
            domain.setIdentifierId(source.getIdentifierId());
            domain.setOrderNumber(source.getOrderNumber());
            domain.setProgramId(source.getProgramId());
            domain.setUserId(source.getUserId());
            domain.setOrderPrice(source.getOrderPrice());
            domain.setProgramPermitChooseSeat(1);
            domain.setCreateOrderTime(source.getCreateOrderTime());
            domain.setOrderTicketUserCreateDtoList(source.getOrderTicketUserCreateDtoList());
            orderService.doCreate(domain);
        }

        BatchCreateResult result = orderBatchCreateService.createBatch(messages);

        assertEquals(195, result.createdCount());
        assertEquals(5, result.getDuplicateOrderNumbers().size());
        List<Long> orderNumbers = messages.stream().map(OrderCreateMq::getOrderNumber).toList();
        List<Order> persisted = orderMapper.selectList(Wrappers.lambdaQuery(Order.class)
                .in(Order::getOrderNumber, orderNumbers));
        assertEquals(200, persisted.size());
        assertTrue(persisted.stream().allMatch(order -> order.getOrderStatus() == null
                || order.getOrderStatus() == 1));
    }
}
