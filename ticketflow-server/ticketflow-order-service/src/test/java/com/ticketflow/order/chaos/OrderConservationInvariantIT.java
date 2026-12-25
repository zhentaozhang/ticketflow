package com.ticketflow.order.chaos;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.Ticket;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.order.mapper.TicketMapper;
import com.ticketflow.order.service.order.OrderBatchCreateService;
import com.ticketflow.order.service.ticket.TicketService;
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
import java.nio.charset.StandardCharsets;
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
 * 订单/票据守恒集成测试：重复消息幂等、已支付出票、取消/退款票面作废与账实守恒。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
@ActiveProfiles("it")
class OrderConservationInvariantIT {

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
        try (var in = OrderConservationInvariantIT.class.getClassLoader()
                .getResourceAsStream("shardingsphere-order-it.yaml")) {
            if (in == null) {
                throw new IllegalStateException("找不到 shardingsphere-order-it.yaml");
            }
            String yaml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            yaml = yaml.replaceAll("127\\.0\\.0\\.1:\\d+", "127.0.0.1:" + mysql.getFirstMappedPort());
            Path temp = Files.createTempFile("shardingsphere-order-it-inv-", ".yaml");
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
    private TicketService ticketService;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private OrderTicketUserMapper orderTicketUserMapper;

    @Autowired
    private TicketMapper ticketMapper;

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

    private OrderCreateMq buildMq(long orderNumber, long userId, int seatIndex) {
        OrderCreateMq mq = new OrderCreateMq();
        mq.setIdentifierId(9100L);
        mq.setOrderNumber(orderNumber);
        mq.setProgramId(10L);
        mq.setUserId(userId);
        mq.setProgramTitle("守恒测试");
        mq.setProgramPermitChooseSeat(1);
        mq.setOrderPrice(new BigDecimal("100.00"));
        mq.setCreateOrderTime(new Date());
        mq.setOrderVersion(2);
        OrderTicketUserCreateDto dto = new OrderTicketUserCreateDto();
        dto.setOrderNumber(orderNumber);
        dto.setProgramId(10L);
        dto.setUserId(userId);
        dto.setTicketUserId(1001L + seatIndex);
        dto.setSeatId(7000L + seatIndex);
        dto.setSeatInfo("A-" + seatIndex);
        dto.setTicketCategoryId(60L);
        dto.setOrderPrice(new BigDecimal("100.00"));
        dto.setCreateOrderTime(new Date());
        mq.setOrderTicketUserCreateDtoList(List.of(dto));
        return mq;
    }

    @Test
    void conservationAcrossBatchReplayTicketingAndVoid() {
        long userId = 1024L;
        List<OrderCreateMq> messages = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            messages.add(buildMq(geneOrderNumber(userId, i + 1), userId, i));
        }
        List<Long> orderNumbers = messages.stream().map(OrderCreateMq::getOrderNumber).toList();

        BatchCreateResult first = orderBatchCreateService.createBatch(messages);
        // 重复消息重投：幂等跳过，不新增订单
        BatchCreateResult replay = orderBatchCreateService.createBatch(messages);
        assertEquals(10, first.createdCount());
        assertEquals(0, replay.createdCount());
        assertEquals(10, replay.getDuplicateOrderNumbers().size());

        List<Order> orders = orderMapper.selectList(Wrappers.lambdaQuery(Order.class)
                .in(Order::getOrderNumber, orderNumbers));
        assertEquals(10, orders.size());

        // 预算：5 单支付出票，3 单取消作废，2 单退款作废
        for (int i = 0; i < orders.size(); i++) {
            Order order = orders.get(i);
            OrderStatus target = i < 5 ? OrderStatus.PAY : (i < 8 ? OrderStatus.CANCEL : OrderStatus.REFUND);
            orderMapper.update(null, Wrappers.lambdaUpdate(Order.class)
                    .eq(Order::getOrderNumber, order.getOrderNumber())
                    .eq(Order::getUserId, order.getUserId())
                    .set(Order::getOrderStatus, target.getCode())
                    .set(Order::getPayOrderTime, new Date()));
            order.setOrderStatus(target.getCode());
        }
        for (Order order : orders) {
            List<OrderTicketUser> ticketUsers = orderTicketUserMapper.selectList(
                    Wrappers.lambdaQuery(OrderTicketUser.class)
                            .eq(OrderTicketUser::getOrderNumber, order.getOrderNumber()));
            ticketService.issueForPaidOrder(order, ticketUsers);
        }
        List<Long> cancelledAndRefunded = orders.stream()
                .filter(o -> o.getOrderStatus() == OrderStatus.CANCEL.getCode()
                        || o.getOrderStatus() == OrderStatus.REFUND.getCode())
                .map(Order::getOrderNumber)
                .toList();
        // 补偿性作废：失败/取消路径的票面必须 VOID
        assertEquals(5, ticketService.voidTicketsByOrderNumbers(cancelledAndRefunded));

        List<Ticket> tickets = ticketMapper.selectList(Wrappers.lambdaQuery(Ticket.class)
                .in(Ticket::getOrderNumber, orderNumbers));
        long activeTickets = tickets.stream().filter(t -> t.getVerifyStatus() == 1 || t.getVerifyStatus() == 2).count();
        long voidTickets = tickets.stream().filter(t -> t.getVerifyStatus() == 3).count();
        assertEquals(5, activeTickets, "已支付订单票面数必须等于 5");
        assertEquals(5, voidTickets, "取消/退款订单票面必须全部 VOID");
        assertEquals(tickets.size(), activeTickets + voidTickets, "票据守恒：有效+作废=总票数");
        assertTrue(activeTickets <= 10 || activeTickets == 5);
    }
}
