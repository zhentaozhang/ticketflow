-- Gate 0 / Gate 3 新增表（只加不删，可重复执行）
--
-- 1) ticketflow_program_0/1：d_order_lock_record_0/1（锁座幂等凭据）
-- 2) ticketflow_order_0/1：d_order_refund_apply_0..7（退票申请）
-- 3) ticketflow_order_0/1：d_ticket_0..7（电子票）
--
-- 说明：`_1.._7 LIKE _0` 会复制主键/唯一键/普通索引；IF NOT EXISTS 保证重跑安全。
-- 执行前请确认分片配置（shardingsphere-program-pro.yaml / shardingsphere-order-pro.yaml）
-- 已同步加上对应逻辑表。

-- ==================== program 库 ====================
CREATE TABLE IF NOT EXISTS `ticketflow_program_0`.`d_order_lock_record_0` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键id',
  `order_number` bigint NOT NULL COMMENT '订单号',
  `program_id` bigint NOT NULL COMMENT '节目表id',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_lock_record_order_number` (`order_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单锁座幂等记录';
CREATE TABLE IF NOT EXISTS `ticketflow_program_0`.`d_order_lock_record_1` LIKE `ticketflow_program_0`.`d_order_lock_record_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_program_1`.`d_order_lock_record_0` LIKE `ticketflow_program_0`.`d_order_lock_record_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_program_1`.`d_order_lock_record_1` LIKE `ticketflow_program_0`.`d_order_lock_record_0`;

-- ==================== order 库 ====================
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_refund_apply_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `apply_no` bigint NOT NULL COMMENT '申请单号',
  `order_number` bigint NOT NULL COMMENT '订单编号',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `refund_amount` decimal(10,2) NOT NULL COMMENT '退款金额',
  `apply_status` int(3) NOT NULL DEFAULT '1' COMMENT '1待审核 2退款中 3已退款 4已拒绝 5退款失败',
  `reason` varchar(256) DEFAULT NULL COMMENT '退款原因',
  `audit_remark` varchar(256) DEFAULT NULL COMMENT '审核备注',
  `audit_time` datetime DEFAULT NULL COMMENT '审核时间',
  `refund_time` datetime DEFAULT NULL COMMENT '退款到账时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refund_apply_no` (`apply_no`),
  KEY `idx_refund_apply_order` (`order_number`),
  KEY `idx_refund_apply_user` (`user_id`,`apply_status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退票申请单';
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_ticket_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `ticket_no` bigint NOT NULL COMMENT '票号',
  `order_number` bigint NOT NULL COMMENT '订单编号',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `ticket_user_id` bigint NOT NULL COMMENT '购票人id',
  `seat_id` bigint NOT NULL COMMENT '座位id',
  `ticket_category_id` bigint NOT NULL COMMENT '票档id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息',
  `qr_code` varchar(512) NOT NULL COMMENT '票面二维码内容',
  `verify_status` int(3) NOT NULL DEFAULT '1' COMMENT '1未核销 2已核销 3已作废',
  `verify_time` datetime DEFAULT NULL COMMENT '核销时间',
  `verify_by` varchar(64) DEFAULT NULL COMMENT '核销人',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_no` (`ticket_no`),
  UNIQUE KEY `uk_ticket_order_seat` (`order_number`,`seat_id`),
  KEY `idx_ticket_order` (`order_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='电子票';

CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_refund_apply_1` LIKE `ticketflow_order_0`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_refund_apply_2` LIKE `ticketflow_order_0`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_refund_apply_3` LIKE `ticketflow_order_0`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_refund_apply_4` LIKE `ticketflow_order_0`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_refund_apply_5` LIKE `ticketflow_order_0`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_refund_apply_6` LIKE `ticketflow_order_0`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_refund_apply_7` LIKE `ticketflow_order_0`.`d_order_refund_apply_0`;

CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_ticket_1` LIKE `ticketflow_order_0`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_ticket_2` LIKE `ticketflow_order_0`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_ticket_3` LIKE `ticketflow_order_0`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_ticket_4` LIKE `ticketflow_order_0`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_ticket_5` LIKE `ticketflow_order_0`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_ticket_6` LIKE `ticketflow_order_0`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_ticket_7` LIKE `ticketflow_order_0`.`d_ticket_0`;

CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_refund_apply_0` LIKE `ticketflow_order_0`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_refund_apply_1` LIKE `ticketflow_order_1`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_refund_apply_2` LIKE `ticketflow_order_1`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_refund_apply_3` LIKE `ticketflow_order_1`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_refund_apply_4` LIKE `ticketflow_order_1`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_refund_apply_5` LIKE `ticketflow_order_1`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_refund_apply_6` LIKE `ticketflow_order_1`.`d_order_refund_apply_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_refund_apply_7` LIKE `ticketflow_order_1`.`d_order_refund_apply_0`;

CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_ticket_0` LIKE `ticketflow_order_0`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_ticket_1` LIKE `ticketflow_order_1`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_ticket_2` LIKE `ticketflow_order_1`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_ticket_3` LIKE `ticketflow_order_1`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_ticket_4` LIKE `ticketflow_order_1`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_ticket_5` LIKE `ticketflow_order_1`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_ticket_6` LIKE `ticketflow_order_1`.`d_ticket_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_ticket_7` LIKE `ticketflow_order_1`.`d_ticket_0`;
