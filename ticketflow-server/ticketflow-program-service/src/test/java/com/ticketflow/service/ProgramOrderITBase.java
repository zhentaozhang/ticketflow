package com.ticketflow.service;

import com.ticketflow.service.domain.CreateOrderTemporaryData;

import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.ProgramOrderCreateDto;
import com.ticketflow.dto.SeatDto;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 节目下单链路集成测试的公共基类。
 *
 * <p>承载 {@code ProgramOrderFlowIT} 的骨架：ShardingSphere 动态配置、建表脚本执行、
 * 节目缓存预热、以及下单请求的构造 helper。
 *
 * <p>容器字段刻意**留在各子类**，不在本类声明：{@code TestcontainersExtension} 以
 * {@code declaringClass.fieldName} 作为 store key，若容器声明在基类，则子类共享同一批容器，
 * 而各子类的 ExtensionContext 关闭时都会 {@code container.stop()} —— 先跑完的类会停掉后续类要用的容器。
 * 同时不同 IT 会改写 Redis 余票与座位状态，共享一套容器还会互相污染数据。
 *
 * <p>公共约定：种子节目 {@code programId=4} 基因路由落 {@code ds_0 / *_0} 表，
 * 普通票档 {@code ticketCategoryId=6}（199 元，remain=20，含 {@link #prepareSchema} 补充的 2 个座位）。
 *
 * <p>注意：{@code OrderFlowIT} 不属于本族——它建的是 {@code d_order} 四张表，
 * 建表脚本与数据模型都不同，不能继承本类。
 *
 * <p>运行：{@code mvn verify}（failsafe 触发 {@code *IT}），本地与 CI 行为一致（Testcontainers）。
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("it")
abstract class ProgramOrderITBase {

    /** 种子节目：基因路由落 ds_0 / *_0 表 */
    protected static final long PROGRAM_ID = 4L;

    /** 种子票档：普通票 199，remain=20，含 2 个种子座位（id 1/2） */
    protected static final long NORMAL_TICKET_CATEGORY_ID = 6L;

    @Autowired
    protected ProgramOrderService programOrderService;

    @Autowired
    protected RedisCache redisCache;

    @Autowired
    protected StringRedisTemplate stringRedisTemplate;

    @Autowired
    protected ProgramShowTimeService programShowTimeService;

    /**
     * 把子类声明的容器端口的写进 Spring 配置。
     *
     * <p>用 {@code jdbc:shardingsphere:absolutepath:} 指向临时文件，是因为 ShardingSphere 的
     * 分片规则无法用扁平的 {@code spring.datasource.*} 表达；临时文件由 {@code deleteOnExit} 清理。
     */
    protected static void applyDynamicProps(DynamicPropertyRegistry registry, MySQLContainer mysql,
                                            GenericContainer<?> redis, KafkaContainer kafka) {
        String yamlContent;
        try (var in = ProgramOrderITBase.class.getClassLoader().getResourceAsStream("shardingsphere-program-it.yaml")) {
            if (in == null) {
                throw new IllegalStateException("找不到 shardingsphere-program-it.yaml");
            }
            yamlContent = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException("读取 shardingsphere-program-it.yaml 失败", e);
        }
        yamlContent = yamlContent.replaceAll("127\\.0\\.0\\.1:\\d+", "127.0.0.1:" + mysql.getFirstMappedPort());
        try {
            Path tempConfigFile = Files.createTempFile("shardingsphere-program-it-", ".yaml");
            tempConfigFile.toFile().deleteOnExit();
            Files.writeString(tempConfigFile, yamlContent);
            registry.add("spring.datasource.url",
                    () -> "jdbc:shardingsphere:absolutepath:" + tempConfigFile.toAbsolutePath());
        } catch (Exception e) {
            throw new RuntimeException("创建临时 ShardingSphere 配置文件失败", e);
        }
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    /** 建库建表并把 2 个演示座位重置为未售卖。由子类的 {@code @BeforeAll} 调用。 */
    protected static void prepareSchema(MySQLContainer mysql) throws Exception {
        List<String> scripts = List.of(
                "1_ticketflow_cloud_create_database.sql",
                // 种子脚本开头的 d_area 落在 ticketflow_base_data，该库的表结构必须先于种子创建，
                // 否则 seed 会在 CREATE 之前执行 INSERT IGNORE 而报 "table doesn't exist"。
                "ticketflow_base_data.sql",
                "ticketflow_program_0.sql",
                "ticketflow_program_1.sql",
                // 字典 + 演示节目（programId=4 / ticketCategoryId=6,7），仓库只带这一份最小种子
                "seed/900-seed.sql");
        // allowMultiQueries：整脚本一次执行，由 MySQL 服务端解析分号（INSERT 内含 HTML 文本分号，客户端拆分不可行）
        try (Connection connection = DriverManager.getConnection(
                "jdbc:mysql://127.0.0.1:" + mysql.getFirstMappedPort()
                        + "/?useSSL=false&allowPublicKeyRetrieval=true&allowMultiQueries=true",
                "root", "root");
             Statement statement = connection.createStatement()) {
            for (String script : scripts) {
                statement.execute(Files.readString(findScript(script)));
            }
            // 种子已带 2 个普通票座位；这里做幂等 upsert，保证测试从「未售卖」开始
            statement.execute("INSERT INTO ticketflow_program_0.d_seat_0 (id, program_id, ticket_category_id, row_code, col_code, "
                    + "seat_type, price, sell_status, create_time, edit_time, status) VALUES "
                    + "(1, 4, 6, 1, 1, 1, 199, 1, NOW(), NOW(), 1), "
                    + "(2, 4, 6, 1, 2, 1, 199, 1, NOW(), NOW(), 1) "
                    + "ON DUPLICATE KEY UPDATE sell_status=1, lock_order_number=NULL, status=1");
            statement.execute("COMMIT");
        }
    }

    @BeforeEach
    void warmUpProgramCache() {
        // 真实路径中节目详情页会先预热 PROGRAM/PROGRAM_SHOW_TIME 缓存；
        // 下单参数只读两级缓存（不查 DB），必须先行预热。
        // 不调用 getById（其内部 createProgramVo 会 RPC base-data-service，it 环境未启动），直接回填缓存。
        com.ticketflow.entity.ProgramShowTime showTime =
                programShowTimeService.getShowTime(PROGRAM_ID);
        com.ticketflow.vo.ProgramVo programVo = new com.ticketflow.vo.ProgramVo();
        programVo.setId(PROGRAM_ID);
        programVo.setTitle("测试节目");
        programVo.setPlace("测试场馆");
        programVo.setItemPicture("test.jpg");
        programVo.setPermitChooseSeat(1);
        programVo.setShowTime(showTime.getShowTime());
        // 下单链路要求限购配置非空（缺失会被判成「缓存未就绪」直接拒绝）。
        // 这里显式给 0（不限购）：>0 会去调 order-service 查历史下单数，IT 环境没有该服务。
        programVo.setPerAccountLimitPurchaseCount(0);
        programVo.setPerOrderLimitPurchaseCount(6);
        redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, PROGRAM_ID), programVo,
                3600L, TimeUnit.SECONDS);
    }

    /** V2 全异步下单：锁座扣减 → 发出建单消息，返回订单号 */
    protected String createV2Order(ProgramOrderCreateDto dto, Integer orderVersion) {
        CreateOrderTemporaryData temporaryData = programOrderService.prepareProgramCacheForCreate(dto);
        return programOrderService.createNewAsyncAfterLock(dto, temporaryData, orderVersion);
    }

    private static Path findScript(String name) {
        List<String> candidates = List.of(
                Path.of("sql/cloud", name).toString(),
                Path.of("../sql/cloud", name).toString(),
                Path.of("../../sql/cloud", name).toString());
        for (String candidate : candidates) {
            File file = new File(candidate);
            if (file.exists()) {
                return file.toPath();
            }
        }
        throw new IllegalStateException("找不到 sql 脚本: " + name + "，工作目录: " + System.getProperty("user.dir"));
    }

    protected static SeatDto seat(Long id, Long ticketCategoryId, int rowCode, int colCode, BigDecimal price) {
        SeatDto seatDto = new SeatDto();
        seatDto.setId(id);
        seatDto.setTicketCategoryId(ticketCategoryId);
        seatDto.setRowCode(rowCode);
        seatDto.setColCode(colCode);
        seatDto.setPrice(price);
        return seatDto;
    }

    protected static ProgramOrderCreateDto request(Long programId, Long userId, List<Long> ticketUserIdList,
                                                   List<SeatDto> seatDtoList, Long ticketCategoryId, Integer ticketCount) {
        ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
        dto.setProgramId(programId);
        dto.setUserId(userId);
        dto.setTicketUserIdList(ticketUserIdList);
        dto.setSeatDtoList(seatDtoList);
        dto.setTicketCategoryId(ticketCategoryId);
        dto.setTicketCount(ticketCount);
        return dto;
    }
}
