package com.ticketflow.program.service;

import com.ticketflow.program.service.program.ProgramOrderITBase;

import com.ticketflow.program.service.inventory.ProgramInventoryBatchProjector;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.domain.ProgramInventoryProjectionEvent;
import com.ticketflow.program.entity.OrderLockRecord;
import com.ticketflow.program.entity.Seat;
import com.ticketflow.program.entity.TicketCategory;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.program.mapper.OrderLockRecordMapper;
import com.ticketflow.program.mapper.SeatMapper;
import com.ticketflow.program.mapper.TicketCategoryMapper;
import com.ticketflow.program.service.enums.OrderLockStatus;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 乱序/重投集成测试：真实 ShardingSphere MySQL 下验证墓碑、幂等与 owner CAS 保护。
 */
class ProgramInventoryOutOfOrderIT extends ProgramOrderITBase {

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.0"))
            .withPassword("root");

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7"))
            .withExposedPorts(6379);

    @Container
    private static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:3.7.0"));

    @Autowired
    private ProgramInventoryBatchProjector projector;

    @Autowired
    private SeatMapper seatMapper;

    @Autowired
    private TicketCategoryMapper ticketCategoryMapper;

    @Autowired
    private OrderLockRecordMapper orderLockRecordMapper;

    @DynamicPropertySource
    static void dynamicProps(DynamicPropertyRegistry registry) {
        applyDynamicProps(registry, MYSQL, REDIS, KAFKA);
    }

    @BeforeAll
    static void initSchema() throws Exception {
        prepareSchema(MYSQL);
    }

    @BeforeEach
    void resetSeats() {
        for (long seatId : new long[]{1L, 2L}) {
            seatMapper.update(null, Wrappers.lambdaUpdate(Seat.class)
                    .eq(Seat::getProgramId, PROGRAM_ID)
                    .eq(Seat::getId, seatId)
                    .set(Seat::getSellStatus, SellStatus.NO_SOLD.getCode())
                    .set(Seat::getLockOrderNumber, null));
        }
        ticketCategoryMapper.update(null, Wrappers.lambdaUpdate(TicketCategory.class)
                .eq(TicketCategory::getProgramId, PROGRAM_ID)
                .eq(TicketCategory::getId, NORMAL_TICKET_CATEGORY_ID)
                .set(TicketCategory::getRemainNumber, 20L));
    }

    private ProgramInventoryProjectionEvent event(long orderNumber, int target, int operate,
                                                  List<Long> seatIds, long count) {
        ProgramInventoryProjectionEvent event = new ProgramInventoryProjectionEvent();
        event.setOrderNumber(orderNumber);
        event.setProgramId(PROGRAM_ID);
        event.setTargetLockStatus(target);
        event.setOperateOrderStatus(operate);
        event.setSeatIds(seatIds);
        com.ticketflow.contract.dto.TicketCategoryCountDto c =
                new com.ticketflow.contract.dto.TicketCategoryCountDto(NORMAL_TICKET_CATEGORY_ID, count);
        event.setCategoryCounts(List.of(c));
        event.setEventTimeMs(System.currentTimeMillis());
        return event;
    }

    private Seat seat(long id) {
        return seatMapper.selectOne(Wrappers.lambdaQuery(Seat.class)
                .eq(Seat::getProgramId, PROGRAM_ID).eq(Seat::getId, id));
    }

    private long remain() {
        TicketCategory category = ticketCategoryMapper.selectOne(Wrappers.lambdaQuery(TicketCategory.class)
                .eq(TicketCategory::getProgramId, PROGRAM_ID)
                .eq(TicketCategory::getId, NORMAL_TICKET_CATEGORY_ID));
        return category.getRemainNumber();
    }

    private OrderLockRecord lockRecord(long orderNumber) {
        return orderLockRecordMapper.selectOne(Wrappers.lambdaQuery(OrderLockRecord.class)
                .eq(OrderLockRecord::getProgramId, PROGRAM_ID)
                .eq(OrderLockRecord::getOrderNumber, orderNumber));
    }

    @Test
    void outOfOrderTombstoneAndCasOnRealDatabase() {
        // ① CANCEL 先于 LOCK：写墓碑，迟到 LOCK 幂等跳过，座位未售、余票不扣
        projector.projectBatch(List.of(
                event(9101L, ProgramInventoryProjectionEvent.LOCK_STATUS_RELEASED,
                        ProgramInventoryProjectionEvent.OPERATE_CANCEL, List.of(1L), 1L)));
        projector.projectBatch(List.of(
                event(9101L, ProgramInventoryProjectionEvent.LOCK_STATUS_LOCKED,
                        ProgramInventoryProjectionEvent.OPERATE_CREATE, List.of(1L), 1L)));
        assertEquals(OrderLockStatus.RELEASED.getCode(), lockRecord(9101L).getLockStatus());
        assertEquals(SellStatus.NO_SOLD.getCode(), seat(1L).getSellStatus());
        assertNull(seat(1L).getLockOrderNumber());
        assertEquals(20L, remain());

        // ② LOCK 重投两次只扣一次余票
        projector.projectBatch(List.of(
                event(9102L, ProgramInventoryProjectionEvent.LOCK_STATUS_LOCKED,
                        ProgramInventoryProjectionEvent.OPERATE_CREATE, List.of(2L), 1L),
                event(9102L, ProgramInventoryProjectionEvent.LOCK_STATUS_LOCKED,
                        ProgramInventoryProjectionEvent.OPERATE_CREATE, List.of(2L), 1L)));
        assertEquals(SellStatus.LOCK.getCode(), seat(2L).getSellStatus());
        assertEquals(9102L, seat(2L).getLockOrderNumber());
        assertEquals(19L, remain());

        // ④ 旧单 CANCEL 迟到：座位已被新单 9103 占用，owner CAS 不能误释放
        projector.projectBatch(List.of(
                event(9102L, ProgramInventoryProjectionEvent.LOCK_STATUS_RELEASED,
                        ProgramInventoryProjectionEvent.OPERATE_CANCEL, List.of(2L), 1L)));
        assertEquals(20L, remain());
        seatMapper.update(null, Wrappers.lambdaUpdate(Seat.class)
                .eq(Seat::getProgramId, PROGRAM_ID).eq(Seat::getId, 2L)
                .set(Seat::getSellStatus, SellStatus.LOCK.getCode())
                .set(Seat::getLockOrderNumber, 9103L));
        // 9102 已 RELEASED，重复取消不改座位
        projector.projectBatch(List.of(
                event(9102L, ProgramInventoryProjectionEvent.LOCK_STATUS_RELEASED,
                        ProgramInventoryProjectionEvent.OPERATE_CANCEL, List.of(2L), 1L)));
        assertEquals(9103L, seat(2L).getLockOrderNumber());
        assertEquals(SellStatus.LOCK.getCode(), seat(2L).getSellStatus());
        assertEquals(20L, remain());
    }
}
