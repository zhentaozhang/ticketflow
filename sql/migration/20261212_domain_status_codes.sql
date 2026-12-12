-- 域状态枚举去负值 / 去 0 值：数据迁移
--
-- 背景：以下枚举码值落库，原值含负数或 0。负数在 MySQL 索引范围扫描、跨语言序列化
-- （JS falsy 判断、Go 零值语义）以及「字段缺失/未赋值」的区分上都是坑；
-- 0 更危险——CHANGE_STATUS(0) 恰是 Java int 默认值，漏赋值会被静默读成「改变状态」。
--
-- 码值变更（只改数值，语义不变）：
--   RecordType            REDUCE -1→1, CHANGE_STATUS 0→2, INCREASE 1→3
--   ReconciliationStatus  RECONCILIATION_FAIL -1→4
--   MessageSendStatus     SEND_FAIL -1→3
--   MessageConsumerStatus CONSUMER_FAIL -1→3
--   RefundStatus          REFUND_ACCEPT 0→4（0 与 int 默认值同形，且 DDL 默认为 1，
--                         漏赋值会被静默读成"处理中"，退款确认任务会去查不存在的渠道单）
--   PayBillStatus         新增 REFUNDING(5)：只加取值，存量行无需迁移
--
-- 幂等性：record_type_code 是「值域重排」，直接跑 UPDATE 会互相撞车
-- （1→3 之后再执行一次，已迁移成 REDUCE(1) 的行会被再次改成 INCREASE(3)）。
-- 因此这里用单条 CASE 完成一次性映射，并以「表里是否还存在 -1/0」作为守卫：
-- 迁移过的表不存在 -1/0，重复执行自动变成空操作。
-- reconciliation_status / message_*_status 只是 -1→4、-1→3 的定点改写，天然幂等。
--
-- 不删任何数据；除注释同步外不改列定义。

-- ==================== record_type_code：值域重排（带幂等守卫）====================
SET @need_0_0 = (SELECT COUNT(*) FROM `ticketflow_order_0`.`d_order_ticket_user_record_0` WHERE record_type_code IN (-1, 0));
SET @sql_0_0 = IF(@need_0_0 > 0,
    'UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_0` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_0_0 FROM @sql_0_0;
EXECUTE st_0_0;
DEALLOCATE PREPARE st_0_0;
SET @need_0_1 = (SELECT COUNT(*) FROM `ticketflow_order_0`.`d_order_ticket_user_record_1` WHERE record_type_code IN (-1, 0));
SET @sql_0_1 = IF(@need_0_1 > 0,
    'UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_1` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_0_1 FROM @sql_0_1;
EXECUTE st_0_1;
DEALLOCATE PREPARE st_0_1;
SET @need_0_2 = (SELECT COUNT(*) FROM `ticketflow_order_0`.`d_order_ticket_user_record_2` WHERE record_type_code IN (-1, 0));
SET @sql_0_2 = IF(@need_0_2 > 0,
    'UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_2` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_0_2 FROM @sql_0_2;
EXECUTE st_0_2;
DEALLOCATE PREPARE st_0_2;
SET @need_0_3 = (SELECT COUNT(*) FROM `ticketflow_order_0`.`d_order_ticket_user_record_3` WHERE record_type_code IN (-1, 0));
SET @sql_0_3 = IF(@need_0_3 > 0,
    'UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_3` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_0_3 FROM @sql_0_3;
EXECUTE st_0_3;
DEALLOCATE PREPARE st_0_3;
SET @need_0_4 = (SELECT COUNT(*) FROM `ticketflow_order_0`.`d_order_ticket_user_record_4` WHERE record_type_code IN (-1, 0));
SET @sql_0_4 = IF(@need_0_4 > 0,
    'UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_4` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_0_4 FROM @sql_0_4;
EXECUTE st_0_4;
DEALLOCATE PREPARE st_0_4;
SET @need_0_5 = (SELECT COUNT(*) FROM `ticketflow_order_0`.`d_order_ticket_user_record_5` WHERE record_type_code IN (-1, 0));
SET @sql_0_5 = IF(@need_0_5 > 0,
    'UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_5` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_0_5 FROM @sql_0_5;
EXECUTE st_0_5;
DEALLOCATE PREPARE st_0_5;
SET @need_0_6 = (SELECT COUNT(*) FROM `ticketflow_order_0`.`d_order_ticket_user_record_6` WHERE record_type_code IN (-1, 0));
SET @sql_0_6 = IF(@need_0_6 > 0,
    'UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_6` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_0_6 FROM @sql_0_6;
EXECUTE st_0_6;
DEALLOCATE PREPARE st_0_6;
SET @need_0_7 = (SELECT COUNT(*) FROM `ticketflow_order_0`.`d_order_ticket_user_record_7` WHERE record_type_code IN (-1, 0));
SET @sql_0_7 = IF(@need_0_7 > 0,
    'UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_7` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_0_7 FROM @sql_0_7;
EXECUTE st_0_7;
DEALLOCATE PREPARE st_0_7;
SET @need_1_0 = (SELECT COUNT(*) FROM `ticketflow_order_1`.`d_order_ticket_user_record_0` WHERE record_type_code IN (-1, 0));
SET @sql_1_0 = IF(@need_1_0 > 0,
    'UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_0` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_1_0 FROM @sql_1_0;
EXECUTE st_1_0;
DEALLOCATE PREPARE st_1_0;
SET @need_1_1 = (SELECT COUNT(*) FROM `ticketflow_order_1`.`d_order_ticket_user_record_1` WHERE record_type_code IN (-1, 0));
SET @sql_1_1 = IF(@need_1_1 > 0,
    'UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_1` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_1_1 FROM @sql_1_1;
EXECUTE st_1_1;
DEALLOCATE PREPARE st_1_1;
SET @need_1_2 = (SELECT COUNT(*) FROM `ticketflow_order_1`.`d_order_ticket_user_record_2` WHERE record_type_code IN (-1, 0));
SET @sql_1_2 = IF(@need_1_2 > 0,
    'UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_2` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_1_2 FROM @sql_1_2;
EXECUTE st_1_2;
DEALLOCATE PREPARE st_1_2;
SET @need_1_3 = (SELECT COUNT(*) FROM `ticketflow_order_1`.`d_order_ticket_user_record_3` WHERE record_type_code IN (-1, 0));
SET @sql_1_3 = IF(@need_1_3 > 0,
    'UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_3` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_1_3 FROM @sql_1_3;
EXECUTE st_1_3;
DEALLOCATE PREPARE st_1_3;
SET @need_1_4 = (SELECT COUNT(*) FROM `ticketflow_order_1`.`d_order_ticket_user_record_4` WHERE record_type_code IN (-1, 0));
SET @sql_1_4 = IF(@need_1_4 > 0,
    'UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_4` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_1_4 FROM @sql_1_4;
EXECUTE st_1_4;
DEALLOCATE PREPARE st_1_4;
SET @need_1_5 = (SELECT COUNT(*) FROM `ticketflow_order_1`.`d_order_ticket_user_record_5` WHERE record_type_code IN (-1, 0));
SET @sql_1_5 = IF(@need_1_5 > 0,
    'UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_5` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_1_5 FROM @sql_1_5;
EXECUTE st_1_5;
DEALLOCATE PREPARE st_1_5;
SET @need_1_6 = (SELECT COUNT(*) FROM `ticketflow_order_1`.`d_order_ticket_user_record_6` WHERE record_type_code IN (-1, 0));
SET @sql_1_6 = IF(@need_1_6 > 0,
    'UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_6` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_1_6 FROM @sql_1_6;
EXECUTE st_1_6;
DEALLOCATE PREPARE st_1_6;
SET @need_1_7 = (SELECT COUNT(*) FROM `ticketflow_order_1`.`d_order_ticket_user_record_7` WHERE record_type_code IN (-1, 0));
SET @sql_1_7 = IF(@need_1_7 > 0,
    'UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_7` SET record_type_code = CASE record_type_code WHEN -1 THEN 1 WHEN 0 THEN 2 WHEN 1 THEN 3 ELSE record_type_code END WHERE record_type_code IN (-1, 0, 1)',
    'DO 0');
PREPARE st_1_7 FROM @sql_1_7;
EXECUTE st_1_7;
DEALLOCATE PREPARE st_1_7;

-- ==================== reconciliation_status：-1 → 4 ====================
UPDATE `ticketflow_order_0`.`d_order_0` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_0` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_0` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_0` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_1` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_1` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_1` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_1` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_2` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_2` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_2` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_2` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_3` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_3` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_3` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_3` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_4` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_4` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_4` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_4` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_5` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_5` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_5` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_5` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_6` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_6` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_6` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_6` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_7` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_7` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_7` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_0`.`d_order_ticket_user_record_7` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_0` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_0` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_0` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_0` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_1` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_1` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_1` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_1` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_2` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_2` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_2` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_2` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_3` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_3` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_3` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_3` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_4` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_4` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_4` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_4` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_5` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_5` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_5` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_5` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_6` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_6` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_6` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_6` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_7` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_7` SET pay_reconciliation_status = 4 WHERE pay_reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_7` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_order_1`.`d_order_ticket_user_record_7` SET reconciliation_status = 4 WHERE reconciliation_status = -1;

-- ==================== refund_status：0 → 4 ====================
-- d_refund_bill 分 2 库 × 2 表（ds_0/ds_1 × _0/_1）
UPDATE `ticketflow_pay_0`.`d_refund_bill_0` SET refund_status = 4 WHERE refund_status = 0;
UPDATE `ticketflow_pay_0`.`d_refund_bill_1` SET refund_status = 4 WHERE refund_status = 0;
UPDATE `ticketflow_pay_1`.`d_refund_bill_0` SET refund_status = 4 WHERE refund_status = 0;
UPDATE `ticketflow_pay_1`.`d_refund_bill_1` SET refund_status = 4 WHERE refund_status = 0;
ALTER TABLE `ticketflow_pay_0`.`d_refund_bill_0`
    MODIFY COLUMN `refund_status` int(11) NOT NULL DEFAULT '1' COMMENT '账单退款状态 1:退款处理中 2:已退款 3:退款失败 4:受理待确认';
ALTER TABLE `ticketflow_pay_0`.`d_refund_bill_1`
    MODIFY COLUMN `refund_status` int(11) NOT NULL DEFAULT '1' COMMENT '账单退款状态 1:退款处理中 2:已退款 3:退款失败 4:受理待确认';
ALTER TABLE `ticketflow_pay_1`.`d_refund_bill_0`
    MODIFY COLUMN `refund_status` int(11) NOT NULL DEFAULT '1' COMMENT '账单退款状态 1:退款处理中 2:已退款 3:退款失败 4:受理待确认';
ALTER TABLE `ticketflow_pay_1`.`d_refund_bill_1`
    MODIFY COLUMN `refund_status` int(11) NOT NULL DEFAULT '1' COMMENT '账单退款状态 1:退款处理中 2:已退款 3:退款失败 4:受理待确认';

-- ==================== customize 消息表：-1 → 3 / 4 ====================
UPDATE `ticketflow_customize`.`d_message_producer_record` SET message_send_status = 3 WHERE message_send_status = -1;
UPDATE `ticketflow_customize`.`d_message_producer_record` SET reconciliation_status = 4 WHERE reconciliation_status = -1;
UPDATE `ticketflow_customize`.`d_message_consumer_record` SET message_consumer_status = 3 WHERE message_consumer_status = -1;
UPDATE `ticketflow_customize`.`d_message_consumer_record` SET reconciliation_status = 4 WHERE reconciliation_status = -1;

-- ==================== DDL 注释同步（只改注释文本）====================
ALTER TABLE `ticketflow_customize`.`d_message_producer_record`
    MODIFY COLUMN `message_send_status` int DEFAULT '1' COMMENT '消息发送状态 1:未发送 2:发送成功 3:发送失败',
    MODIFY COLUMN `reconciliation_status` int DEFAULT '1' COMMENT '消息对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题';
ALTER TABLE `ticketflow_customize`.`d_message_consumer_record`
    MODIFY COLUMN `message_consumer_status` int DEFAULT '1' COMMENT '消息消费状态 1:未消费 2:消费成功 3:消费失败',
    MODIFY COLUMN `reconciliation_status` int DEFAULT '1' COMMENT '消息对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题';

-- ==================== 校验（人工执行，期望每条返回 0）====================
-- SELECT COUNT(*) FROM ticketflow_order_0.d_order_0 WHERE reconciliation_status = -1 OR pay_reconciliation_status = -1;
-- SELECT COUNT(*) FROM ticketflow_order_0.d_order_ticket_user_record_0 WHERE record_type_code < 0 OR reconciliation_status = -1;
-- SELECT COUNT(*) FROM ticketflow_order_1.d_order_ticket_user_record_7 WHERE record_type_code < 0 OR reconciliation_status = -1;
-- SELECT COUNT(*) FROM ticketflow_customize.d_message_producer_record WHERE message_send_status = -1 OR reconciliation_status = -1;
-- SELECT COUNT(*) FROM ticketflow_customize.d_message_consumer_record WHERE message_consumer_status = -1 OR reconciliation_status = -1;
-- SELECT COUNT(*) FROM ticketflow_pay_0.d_refund_bill_0 WHERE refund_status = 0;