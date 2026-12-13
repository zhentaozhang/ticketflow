SET NAMES utf8mb4;
-- 说明：本文件只保留表结构（DDL），不含任何数据。
-- 种子数据统一放在 sql/cloud/seed/900-seed.sql。
USE ticketflow_program_1;

DROP TABLE IF EXISTS `d_program_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_program_0` (
                               `id` bigint NOT NULL COMMENT '主键id',
                               `program_group_id` bigint NOT NULL COMMENT '节目分组id',
                               `prime` tinyint(1) NOT NULL DEFAULT '1' COMMENT '当属于同一个节目分组时 是否为主要节目 0:否 1:是',
                               `area_id` bigint NOT NULL COMMENT '所在区域id',
                               `program_category_id` bigint NOT NULL COMMENT '节目类型表id',
                               `parent_program_category_id` bigint NOT NULL COMMENT '父节目类型表id',
                               `title` varchar(512) NOT NULL COMMENT '标题',
                               `actor` varchar(256) DEFAULT NULL COMMENT '艺人',
                               `place` varchar(100) DEFAULT NULL COMMENT '地点',
                               `item_picture` text COMMENT '项目图片',
                               `pre_sell` tinyint(1) NOT NULL DEFAULT '0' COMMENT '预售 1:是 0:否',
                               `pre_sell_instruction` varchar(256) DEFAULT NULL COMMENT '预售说明',
                               `important_notice` varchar(100) DEFAULT NULL COMMENT '重要通知',
                               `detail` text NOT NULL COMMENT '项目详情',
                               `per_order_limit_purchase_count` int DEFAULT '6' COMMENT '每笔订单最多购买数量',
                               `per_account_limit_purchase_count` int DEFAULT '6' COMMENT '每个账号最多购买数量',
                               `refund_ticket_rule` varchar(512) DEFAULT NULL COMMENT '退票/换票规则',
                               `delivery_instruction` varchar(512) DEFAULT NULL COMMENT '配送信息说明',
                               `entry_rule` varchar(512) DEFAULT NULL COMMENT '入场规则',
                               `child_purchase` varchar(512) DEFAULT NULL COMMENT '儿童购票',
                               `invoice_specification` varchar(512) DEFAULT NULL COMMENT '发票说明',
                               `real_ticket_purchase_rule` text COMMENT '实名购票规则',
                               `abnormal_order_description` text COMMENT '异常排单说明',
                               `kind_reminder` text COMMENT '温馨提示',
                               `performance_duration` varchar(100) DEFAULT NULL COMMENT '演出时长',
                               `entry_time` varchar(512) DEFAULT NULL COMMENT '入场时间',
                               `min_performance_count` int DEFAULT NULL COMMENT '最低演出曲目',
                               `main_actor` varchar(100) DEFAULT NULL COMMENT '主要演员',
                               `min_performance_duration` varchar(100) DEFAULT NULL COMMENT '最低演出时长',
                               `prohibited_item` text COMMENT '禁止携带物品',
                               `deposit_specification` varchar(512) DEFAULT NULL COMMENT '寄存说明',
                               `total_count` bigint DEFAULT NULL COMMENT '初始开售时全场可售门票总张数',
                               `permit_refund` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否允许退款  0:不支持退 1:条件退 2:全部退',
                               `refund_explain` varchar(512) DEFAULT NULL COMMENT '退款说明',
                               `rel_name_ticket_entrance` tinyint(1) NOT NULL DEFAULT '0' COMMENT '实名制购票和入场 1:是 0:否',
                               `rel_name_ticket_entrance_explain` varchar(512) DEFAULT NULL COMMENT '实名制购票和入场说明',
                               `permit_choose_seat` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否允许选座 1:允许选座 0:不允许选座',
                               `choose_seat_explain` varchar(512) DEFAULT NULL COMMENT '选座说明',
                               `electronic_delivery_ticket` tinyint(1) NOT NULL DEFAULT '1' COMMENT '电子票/快递票 0:都没有1:电子票 2:快递票',
                               `electronic_delivery_ticket_explain` varchar(512) DEFAULT NULL COMMENT '电子票说明',
                               `electronic_invoice` tinyint(1) NOT NULL DEFAULT '1' COMMENT '电子发票 1:是 0:不是',
                               `electronic_invoice_explain` varchar(512) DEFAULT NULL COMMENT '电子发票说明',
                               `high_heat` tinyint(1) NOT NULL DEFAULT '0' COMMENT '高热度节目 0:否 1:是',
                               `program_status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '节目状态 1:上架 0:下架',
                               `issue_time` datetime DEFAULT NULL COMMENT '上架发行时间',
                               `create_time` datetime NOT NULL COMMENT '创建时间',
                               `edit_time` datetime NOT NULL COMMENT '编辑时间',
                               `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                               PRIMARY KEY (`id`),
                               KEY `program_group_id_idx` (`program_group_id`) USING BTREE,
                               KEY `issue_time_idx` (`issue_time`) USING BTREE,
                               KEY `idx_program_list` (`program_status`,`prime`,`area_id`,`parent_program_category_id`,`high_heat`,`issue_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_program_1`
--

DROP TABLE IF EXISTS `d_program_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_program_1` (
                               `id` bigint NOT NULL COMMENT '主键id',
                               `program_group_id` bigint NOT NULL COMMENT '节目分组id',
                               `prime` tinyint(1) NOT NULL DEFAULT '1' COMMENT '当属于同一个节目分组时 是否为主要节目 0:否 1:是',
                               `area_id` bigint NOT NULL COMMENT '所在区域id',
                               `program_category_id` bigint NOT NULL COMMENT '节目类型表id',
                               `parent_program_category_id` bigint NOT NULL COMMENT '父节目类型表id',
                               `title` varchar(512) NOT NULL COMMENT '标题',
                               `actor` varchar(256) DEFAULT NULL COMMENT '艺人',
                               `place` varchar(100) DEFAULT NULL COMMENT '地点',
                               `item_picture` text COMMENT '项目图片',
                               `pre_sell` tinyint(1) NOT NULL DEFAULT '0' COMMENT '预售 1:是 0:否',
                               `pre_sell_instruction` varchar(256) DEFAULT NULL COMMENT '预售说明',
                               `important_notice` varchar(100) DEFAULT NULL COMMENT '重要通知',
                               `detail` text NOT NULL COMMENT '项目详情',
                               `per_order_limit_purchase_count` int DEFAULT '6' COMMENT '每笔订单最多购买数量',
                               `per_account_limit_purchase_count` int DEFAULT '6' COMMENT '每个账号最多购买数量',
                               `refund_ticket_rule` varchar(512) DEFAULT NULL COMMENT '退票/换票规则',
                               `delivery_instruction` varchar(512) DEFAULT NULL COMMENT '配送信息说明',
                               `entry_rule` varchar(512) DEFAULT NULL COMMENT '入场规则',
                               `child_purchase` varchar(512) DEFAULT NULL COMMENT '儿童购票',
                               `invoice_specification` varchar(512) DEFAULT NULL COMMENT '发票说明',
                               `real_ticket_purchase_rule` text COMMENT '实名购票规则',
                               `abnormal_order_description` text COMMENT '异常排单说明',
                               `kind_reminder` text COMMENT '温馨提示',
                               `performance_duration` varchar(100) DEFAULT NULL COMMENT '演出时长',
                               `entry_time` varchar(512) DEFAULT NULL COMMENT '入场时间',
                               `min_performance_count` int DEFAULT NULL COMMENT '最低演出曲目',
                               `main_actor` varchar(100) DEFAULT NULL COMMENT '主要演员',
                               `min_performance_duration` varchar(100) DEFAULT NULL COMMENT '最低演出时长',
                               `prohibited_item` text COMMENT '禁止携带物品',
                               `deposit_specification` varchar(512) DEFAULT NULL COMMENT '寄存说明',
                               `total_count` bigint DEFAULT NULL COMMENT '初始开售时全场可售门票总张数',
                               `permit_refund` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否允许退款  0:不支持退 1:条件退 2:全部退',
                               `refund_explain` varchar(512) DEFAULT NULL COMMENT '退款说明',
                               `rel_name_ticket_entrance` tinyint(1) NOT NULL DEFAULT '0' COMMENT '实名制购票和入场 1:是 0:否',
                               `rel_name_ticket_entrance_explain` varchar(512) DEFAULT NULL COMMENT '实名制购票和入场说明',
                               `permit_choose_seat` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否允许选座 1:允许选座 0:不允许选座',
                               `choose_seat_explain` varchar(512) DEFAULT NULL COMMENT '选座说明',
                               `electronic_delivery_ticket` tinyint(1) NOT NULL DEFAULT '1' COMMENT '电子票/快递票 0:都没有1:电子票 2:快递票',
                               `electronic_delivery_ticket_explain` varchar(512) DEFAULT NULL COMMENT '电子票说明',
                               `electronic_invoice` tinyint(1) NOT NULL DEFAULT '1' COMMENT '电子发票 1:是 0:不是',
                               `electronic_invoice_explain` varchar(512) DEFAULT NULL COMMENT '电子发票说明',
                               `high_heat` tinyint(1) NOT NULL DEFAULT '0' COMMENT '高热度节目 0:否 1:是',
                               `program_status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '节目状态 1:上架 0:下架',
                               `issue_time` datetime DEFAULT NULL COMMENT '上架发行时间',
                               `create_time` datetime NOT NULL COMMENT '创建时间',
                               `edit_time` datetime NOT NULL COMMENT '编辑时间',
                               `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                               PRIMARY KEY (`id`),
                               KEY `program_group_id_idx` (`program_group_id`) USING BTREE,
                               KEY `issue_time_idx` (`issue_time`) USING BTREE,
                               KEY `idx_program_list` (`program_status`,`prime`,`area_id`,`parent_program_category_id`,`high_heat`,`issue_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_program_category`
--

DROP TABLE IF EXISTS `d_program_category`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_program_category` (
                                      `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键id',
                                      `parent_id` bigint NOT NULL DEFAULT '0' COMMENT '父id',
                                      `name` varchar(120) NOT NULL COMMENT '名字',
                                      `type` int NOT NULL DEFAULT '2' COMMENT '1:一级种类 2:二级种类',
                                      `create_time` datetime NOT NULL COMMENT '创建时间',
                                      `edit_time` datetime NOT NULL COMMENT '编辑时间',
                                      `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                                      PRIMARY KEY (`id`),
                                      UNIQUE KEY `parent_id_name_type_idx` (`parent_id`,`name`,`type`) USING BTREE,
                                      KEY `parent_id` (`parent_id`),
                                      KEY `ctype` (`type`)
) ENGINE=InnoDB AUTO_INCREMENT=22 DEFAULT CHARSET=utf8mb4 COMMENT='节目类型表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_program_group_0`
--

DROP TABLE IF EXISTS `d_program_group_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_program_group_0` (
                                     `id` bigint NOT NULL COMMENT '主键id',
                                     `program_json` text NOT NULL COMMENT '节目json',
                                     `recent_show_time` datetime NOT NULL COMMENT '最近的节目演出时间',
                                     `create_time` datetime NOT NULL COMMENT '创建时间',
                                     `edit_time` datetime NOT NULL COMMENT '编辑时间',
                                     `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                                     PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目分组表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_program_group_1`
--

DROP TABLE IF EXISTS `d_program_group_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_program_group_1` (
                                     `id` bigint NOT NULL COMMENT '主键id',
                                     `program_json` text NOT NULL COMMENT '节目json',
                                     `recent_show_time` datetime NOT NULL COMMENT '最近的节目演出时间',
                                     `create_time` datetime NOT NULL COMMENT '创建时间',
                                     `edit_time` datetime NOT NULL COMMENT '编辑时间',
                                     `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                                     PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目分组表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_program_record_task_0`
--

DROP TABLE IF EXISTS `d_program_record_task_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_program_record_task_0` (
                                           `id` bigint NOT NULL COMMENT '主键id',
                                           `program_id` bigint NOT NULL COMMENT '节目表id',
                                           `handle_status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '处理状态 1:未处理 2:已处理',
                                           `create_time` datetime NOT NULL COMMENT '创建时间',
                                           `edit_time` datetime NOT NULL COMMENT '编辑时间',
                                           `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                                           PRIMARY KEY (`id`),
                                           KEY `program_record_task_create_time_idx` (`create_time`) USING BTREE,
  KEY `idx_program_record_task_status_time` (`handle_status`,`create_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目对账记录任务表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_program_record_task_1`
--

DROP TABLE IF EXISTS `d_program_record_task_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_program_record_task_1` (
                                           `id` bigint NOT NULL COMMENT '主键id',
                                           `program_id` bigint NOT NULL COMMENT '节目表id',
                                           `handle_status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '处理状态 1:未处理 2:已处理',
                                           `create_time` datetime NOT NULL COMMENT '创建时间',
                                           `edit_time` datetime NOT NULL COMMENT '编辑时间',
                                           `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                                           PRIMARY KEY (`id`),
                                           KEY `program_record_task_create_time_idx` (`create_time`) USING BTREE,
  KEY `idx_program_record_task_status_time` (`handle_status`,`create_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目对账记录任务表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_program_show_time_0`
--

DROP TABLE IF EXISTS `d_program_show_time_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_program_show_time_0` (
                                         `id` bigint NOT NULL COMMENT '主键id',
                                         `program_id` bigint NOT NULL COMMENT '节目表id',
                                         `show_time` datetime NOT NULL COMMENT '演出时间',
                                         `show_day_time` datetime DEFAULT NULL COMMENT '演出时间(精确到天)',
                                         `show_week_time` varchar(64) NOT NULL COMMENT '演出时间所在的星期',
                                         `area_id` bigint DEFAULT NULL COMMENT '地区id',
                                         `create_time` datetime DEFAULT NULL COMMENT '创建时间',
                                         `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
                                         `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                                         PRIMARY KEY (`id`),
                                         KEY `program_id_idx` (`program_id`) USING BTREE,
                                         KEY `show_time_idx` (`show_time`) USING BTREE,
                                         KEY `show_day_time_idx` (`show_day_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目演出时间表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_program_show_time_1`
--

DROP TABLE IF EXISTS `d_program_show_time_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_program_show_time_1` (
                                         `id` bigint NOT NULL COMMENT '主键id',
                                         `program_id` bigint NOT NULL COMMENT '节目表id',
                                         `show_time` datetime NOT NULL COMMENT '演出时间',
                                         `show_day_time` datetime DEFAULT NULL COMMENT '演出时间(精确到天)',
                                         `show_week_time` varchar(64) NOT NULL COMMENT '演出时间所在的星期',
                                         `area_id` bigint DEFAULT NULL COMMENT '地区id',
                                         `create_time` datetime DEFAULT NULL COMMENT '创建时间',
                                         `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
                                         `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                                         PRIMARY KEY (`id`),
                                         KEY `program_id_idx` (`program_id`) USING BTREE,
                                         KEY `show_time_idx` (`show_time`) USING BTREE,
                                         KEY `show_day_time_idx` (`show_day_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目演出时间表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_seat_0`
--

DROP TABLE IF EXISTS `d_seat_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_seat_0` (
                            `id` bigint NOT NULL COMMENT '主键id',
                            `program_id` bigint NOT NULL COMMENT '节目表id',
                            `ticket_category_id` bigint NOT NULL COMMENT '节目票档id',
                            `row_code` int NOT NULL COMMENT '排号',
                            `col_code` int NOT NULL COMMENT '列号',
                            `seat_type` int NOT NULL COMMENT '座位类型 详见seatType枚举',
                            `price` decimal(10,2) NOT NULL COMMENT '座位价格',
                            `sell_status` int NOT NULL DEFAULT '1' COMMENT '1未售卖 2锁定 3已售卖',
                            `lock_order_number` bigint DEFAULT NULL COMMENT '当前锁定订单号',
                            `create_time` datetime NOT NULL COMMENT '创建时间',
                            `edit_time` datetime NOT NULL COMMENT '编辑时间',
                            `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                            PRIMARY KEY (`id`),
                            KEY `program_id_idx` (`program_id`) USING BTREE,
  KEY `idx_seat_program_category_status` (`program_id`,`ticket_category_id`,`sell_status`) USING BTREE,
                            KEY `row_code_idx` (`row_code`) USING BTREE,
                            KEY `col_code_idx` (`col_code`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='座位表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_seat_1`
--

DROP TABLE IF EXISTS `d_seat_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_seat_1` (
                            `id` bigint NOT NULL COMMENT '主键id',
                            `program_id` bigint NOT NULL COMMENT '节目表id',
                            `ticket_category_id` bigint NOT NULL COMMENT '节目票档id',
                            `row_code` int NOT NULL COMMENT '排号',
                            `col_code` int NOT NULL COMMENT '列号',
                            `seat_type` int NOT NULL COMMENT '座位类型 详见seatType枚举',
                            `price` decimal(10,2) NOT NULL COMMENT '座位价格',
                            `sell_status` int NOT NULL DEFAULT '1' COMMENT '1未售卖 2锁定 3已售卖',
                            `lock_order_number` bigint DEFAULT NULL COMMENT '当前锁定订单号',
                            `create_time` datetime NOT NULL COMMENT '创建时间',
                            `edit_time` datetime NOT NULL COMMENT '编辑时间',
                            `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                            PRIMARY KEY (`id`),
                            KEY `program_id_idx` (`program_id`) USING BTREE,
  KEY `idx_seat_program_category_status` (`program_id`,`ticket_category_id`,`sell_status`) USING BTREE,
                            KEY `row_code_idx` (`row_code`) USING BTREE,
                            KEY `col_code_idx` (`col_code`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='座位表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_ticket_category_0`
--

DROP TABLE IF EXISTS `d_ticket_category_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_ticket_category_0` (
                                       `id` bigint NOT NULL COMMENT '主键id',
                                       `program_id` bigint NOT NULL COMMENT '节目表id',
                                       `introduce` varchar(256) NOT NULL COMMENT '介绍',
                                       `price` decimal(10,2) NOT NULL COMMENT '价格',
                                       `total_number` bigint NOT NULL COMMENT '总数量',
                                       `remain_number` bigint NOT NULL COMMENT '剩余数量',
                                       `create_time` datetime NOT NULL COMMENT '创建时间',
                                       `edit_time` datetime NOT NULL COMMENT '编辑时间',
                                       `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                                       PRIMARY KEY (`id`),
                                       KEY `idx_ticket_category_program` (`program_id`,`status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目票档表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_ticket_category_1`
--

DROP TABLE IF EXISTS `d_ticket_category_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `d_ticket_category_1` (
                                       `id` bigint NOT NULL COMMENT '主键id',
                                       `program_id` bigint NOT NULL COMMENT '节目表id',
                                       `introduce` varchar(256) NOT NULL COMMENT '介绍',
                                       `price` decimal(10,2) NOT NULL COMMENT '价格',
                                       `total_number` bigint NOT NULL COMMENT '总数量',
                                       `remain_number` bigint NOT NULL COMMENT '剩余数量',
                                       `create_time` datetime NOT NULL COMMENT '创建时间',
                                       `edit_time` datetime NOT NULL COMMENT '编辑时间',
                                       `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
                                       PRIMARY KEY (`id`),
                                       KEY `idx_ticket_category_program` (`program_id`,`status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  COMMENT='节目票档表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
--


--
-- Table structure for table `d_order_lock_record_0`
--

DROP TABLE IF EXISTS `d_order_lock_record_0`;
CREATE TABLE `d_order_lock_record_0` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键id',
  `order_number` bigint NOT NULL COMMENT '订单号',
  `program_id` bigint NOT NULL COMMENT '节目表id',
  `lock_status` tinyint NOT NULL COMMENT '11:已锁定 12:已释放 13:已售出（刻意与 d_seat.sell_status 编号错开，无默认值：漏赋值必须报错，不能静默变成"已锁定"）',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_lock_record_order_number` (`order_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单锁座幂等记录';

--
-- Table structure for table `d_order_lock_record_1`
--

DROP TABLE IF EXISTS `d_order_lock_record_1`;
CREATE TABLE `d_order_lock_record_1` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键id',
  `order_number` bigint NOT NULL COMMENT '订单号',
  `program_id` bigint NOT NULL COMMENT '节目表id',
  `lock_status` tinyint NOT NULL COMMENT '11:已锁定 12:已释放 13:已售出（刻意与 d_seat.sell_status 编号错开，无默认值：漏赋值必须报错，不能静默变成"已锁定"）',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_lock_record_order_number` (`order_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单锁座幂等记录';
