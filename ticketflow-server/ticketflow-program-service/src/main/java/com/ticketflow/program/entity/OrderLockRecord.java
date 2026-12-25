package com.ticketflow.program.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticketflow.data.BaseTableData;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.io.Serializable;

/**
 * 订单锁座记录（d_order_lock_record）。
 * <p>
 * 与 {@code d_seat.sell_status=LOCK} 在同一个本地事务里插入：
 * 事务提交 ⇒ 座位锁定与幂等凭据同时成立；事务回滚 ⇒ 两者都不存在。
 * <p>
 * 这解决了 Redis 凭据的经典窗口：Redis 写在事务提交前，提交失败后重试会被误判为"已经锁过"，
 * 实际上 DB 座位仍是未售；写在提交后又可能提交成功但 Redis 写失败，重试误判"没锁过"。
 * DB 凭据与座位状态同源，不存在这个窗口。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("d_order_lock_record")
public class OrderLockRecord extends BaseTableData implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 订单号（一个订单只会锁成功一次）。
     */
    private Long orderNumber;

    /**
     * 节目 id（分片键）。
     */
    private Long programId;

    /**
     * 锁座记录状态：11=LOCKED，12=RELEASED，13=SOLD（见 {@link com.ticketflow.program.service.enums.OrderLockStatus}）。
     * <p>
     * 刻意与 {@code d_seat.sell_status}（1未售卖/2锁定/3已售卖）的编号错开：
     * 同一批座位在这两张表里的"1"和"2"含义相反，用互不相交的取值集合可以让
     * 任何跨枚举比较都得到"不匹配"，而不是一个看起来合理的数。
     * <p>
     * 不能只靠“记录是否存在”判断幂等：本地建单失败回滚座位后，同一订单重试必须能重新锁座，
     * 不能把旧记录误当成“已经锁过”。支付/取消完成后也要留下终态，阻止迟到的反向操作再次释放座位。
     */
    private Integer lockStatus;
}
