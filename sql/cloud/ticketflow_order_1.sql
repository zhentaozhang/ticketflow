SET NAMES utf8mb4;
USE ticketflow_order_1;

--
-- Table structure for table `d_order_0`
--

DROP TABLE IF EXISTS `d_order_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_0` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `identifier_id` bigint(20) DEFAULT NULL COMMENT '记录id',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `program_item_picture` varchar(1024) DEFAULT NULL COMMENT '节目图片介绍',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `program_title` varchar(512) DEFAULT NULL COMMENT '节目标题',
  `program_place` varchar(100) DEFAULT NULL COMMENT '节目地点',
  `program_show_time` datetime DEFAULT NULL COMMENT '节目演出时间',
  `program_permit_choose_seat` tinyint(1) NOT NULL COMMENT '节目是否允许选座 1:允许选座 0:不允许选座',
  `distribution_mode` varchar(256) DEFAULT NULL COMMENT '配送方式',
  `take_ticket_mode` varchar(256) DEFAULT NULL COMMENT '取票方式',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `pay_reconciliation_status` int(3) DEFAULT '1' COMMENT '支付对账状态 1:未对账 2:对账完成(无需处理或已处理) 4:对账完成有问题',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单 5:退款中',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `order_version` int NOT NULL DEFAULT '2' COMMENT '下单接口版本 2=V2（唯一在跑的链路，见 ProgramOrderVersion）；默认 2 是因为 1=V1 已无策略实现，落成 1 的座位操作会被直接拒绝',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `refund_order_time` datetime DEFAULT NULL COMMENT '退款订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_order_order_number_IDX` (`order_number`) USING BTREE,
  KEY `d_order_pay_reconcile_IDX` (`order_status`,`pay_reconciliation_status`,`cancel_order_time`) USING BTREE,
  KEY `user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_status_create_order_time_IDX` (`order_status`,`create_order_time`) USING BTREE,
  KEY `idx_order_pay_time` (`order_status`,`pay_order_time`) USING BTREE,
  KEY `program_id_IDX` (`program_id`) USING BTREE) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_0`
--

LOCK TABLES `d_order_0` WRITE;
/*!40000 ALTER TABLE `d_order_0` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_0` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_1`
--

DROP TABLE IF EXISTS `d_order_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_1` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `identifier_id` bigint(20) DEFAULT NULL COMMENT '记录id',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `program_item_picture` varchar(1024) DEFAULT NULL COMMENT '节目图片介绍',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `program_title` varchar(512) DEFAULT NULL COMMENT '节目标题',
  `program_place` varchar(100) DEFAULT NULL COMMENT '节目地点',
  `program_show_time` datetime DEFAULT NULL COMMENT '节目演出时间',
  `program_permit_choose_seat` tinyint(1) NOT NULL COMMENT '节目是否允许选座 1:允许选座 0:不允许选座',
  `distribution_mode` varchar(256) DEFAULT NULL COMMENT '配送方式',
  `take_ticket_mode` varchar(256) DEFAULT NULL COMMENT '取票方式',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `pay_reconciliation_status` int(3) DEFAULT '1' COMMENT '支付对账状态 1:未对账 2:对账完成(无需处理或已处理) 4:对账完成有问题',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单 5:退款中',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `order_version` int NOT NULL DEFAULT '2' COMMENT '下单接口版本 2=V2（唯一在跑的链路，见 ProgramOrderVersion）；默认 2 是因为 1=V1 已无策略实现，落成 1 的座位操作会被直接拒绝',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `refund_order_time` datetime DEFAULT NULL COMMENT '退款订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_order_order_number_IDX` (`order_number`) USING BTREE,
  KEY `d_order_pay_reconcile_IDX` (`order_status`,`pay_reconciliation_status`,`cancel_order_time`) USING BTREE,
  KEY `user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_status_create_order_time_IDX` (`order_status`,`create_order_time`) USING BTREE,
  KEY `idx_order_pay_time` (`order_status`,`pay_order_time`) USING BTREE,
  KEY `program_id_IDX` (`program_id`) USING BTREE) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_1`
--

LOCK TABLES `d_order_1` WRITE;
/*!40000 ALTER TABLE `d_order_1` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_1` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_2`
--

DROP TABLE IF EXISTS `d_order_2`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_2` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `identifier_id` bigint(20) DEFAULT NULL COMMENT '记录id',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `program_item_picture` varchar(1024) DEFAULT NULL COMMENT '节目图片介绍',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `program_title` varchar(512) DEFAULT NULL COMMENT '节目标题',
  `program_place` varchar(100) DEFAULT NULL COMMENT '节目地点',
  `program_show_time` datetime DEFAULT NULL COMMENT '节目演出时间',
  `program_permit_choose_seat` tinyint(1) NOT NULL COMMENT '节目是否允许选座 1:允许选座 0:不允许选座',
  `distribution_mode` varchar(256) DEFAULT NULL COMMENT '配送方式',
  `take_ticket_mode` varchar(256) DEFAULT NULL COMMENT '取票方式',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `pay_reconciliation_status` int(3) DEFAULT '1' COMMENT '支付对账状态 1:未对账 2:对账完成(无需处理或已处理) 4:对账完成有问题',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单 5:退款中',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `order_version` int NOT NULL DEFAULT '2' COMMENT '下单接口版本 2=V2（唯一在跑的链路，见 ProgramOrderVersion）；默认 2 是因为 1=V1 已无策略实现，落成 1 的座位操作会被直接拒绝',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `refund_order_time` datetime DEFAULT NULL COMMENT '退款订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_order_order_number_IDX` (`order_number`) USING BTREE,
  KEY `d_order_pay_reconcile_IDX` (`order_status`,`pay_reconciliation_status`,`cancel_order_time`) USING BTREE,
  KEY `user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_status_create_order_time_IDX` (`order_status`,`create_order_time`) USING BTREE,
  KEY `idx_order_pay_time` (`order_status`,`pay_order_time`) USING BTREE,
  KEY `program_id_IDX` (`program_id`) USING BTREE) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_2`
--

LOCK TABLES `d_order_2` WRITE;
/*!40000 ALTER TABLE `d_order_2` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_2` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_3`
--

DROP TABLE IF EXISTS `d_order_3`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_3` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `identifier_id` bigint(20) DEFAULT NULL COMMENT '记录id',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `program_item_picture` varchar(1024) DEFAULT NULL COMMENT '节目图片介绍',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `program_title` varchar(512) DEFAULT NULL COMMENT '节目标题',
  `program_place` varchar(100) DEFAULT NULL COMMENT '节目地点',
  `program_show_time` datetime DEFAULT NULL COMMENT '节目演出时间',
  `program_permit_choose_seat` tinyint(1) NOT NULL COMMENT '节目是否允许选座 1:允许选座 0:不允许选座',
  `distribution_mode` varchar(256) DEFAULT NULL COMMENT '配送方式',
  `take_ticket_mode` varchar(256) DEFAULT NULL COMMENT '取票方式',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `pay_reconciliation_status` int(3) DEFAULT '1' COMMENT '支付对账状态 1:未对账 2:对账完成(无需处理或已处理) 4:对账完成有问题',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单 5:退款中',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `order_version` int NOT NULL DEFAULT '2' COMMENT '下单接口版本 2=V2（唯一在跑的链路，见 ProgramOrderVersion）；默认 2 是因为 1=V1 已无策略实现，落成 1 的座位操作会被直接拒绝',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `refund_order_time` datetime DEFAULT NULL COMMENT '退款订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_order_order_number_IDX` (`order_number`) USING BTREE,
  KEY `d_order_pay_reconcile_IDX` (`order_status`,`pay_reconciliation_status`,`cancel_order_time`) USING BTREE,
  KEY `user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_status_create_order_time_IDX` (`order_status`,`create_order_time`) USING BTREE,
  KEY `idx_order_pay_time` (`order_status`,`pay_order_time`) USING BTREE,
  KEY `program_id_IDX` (`program_id`) USING BTREE) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_3`
--

LOCK TABLES `d_order_3` WRITE;
/*!40000 ALTER TABLE `d_order_3` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_3` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_ticket_user_0`
--

DROP TABLE IF EXISTS `d_order_ticket_user_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_ticket_user_0` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `ticket_user_id` bigint(20) NOT NULL COMMENT '购票人id',
  `seat_id` bigint(20) NOT NULL COMMENT '座位id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息',
  `ticket_category_id` bigint(20) DEFAULT NULL COMMENT '节目票档id',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `pay_order_price` decimal(10,2) DEFAULT NULL COMMENT '支付订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单 5:退款中',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `d_order_ticket_user_order_id_IDX` (`order_number`) USING BTREE,
  KEY `d_order_ticket_user_user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_ticket_user_ticket_user_id_IDX` (`ticket_user_id`) USING BTREE,
  KEY `d_order_ticket_user_create_order_time_IDX` (`create_order_time`) USING BTREE,
  KEY `idx_order_ticket_user_user_program_status` (`user_id`,`program_id`,`order_status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人订单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_ticket_user_0`
--

LOCK TABLES `d_order_ticket_user_0` WRITE;
/*!40000 ALTER TABLE `d_order_ticket_user_0` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_ticket_user_0` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_ticket_user_1`
--

DROP TABLE IF EXISTS `d_order_ticket_user_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_ticket_user_1` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `ticket_user_id` bigint(20) NOT NULL COMMENT '购票人id',
  `seat_id` bigint(20) NOT NULL COMMENT '座位id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息',
  `ticket_category_id` bigint(20) DEFAULT NULL COMMENT '节目票档id',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `pay_order_price` decimal(10,2) DEFAULT NULL COMMENT '支付订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单 5:退款中',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `d_order_ticket_user_order_id_IDX` (`order_number`) USING BTREE,
  KEY `d_order_ticket_user_user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_ticket_user_ticket_user_id_IDX` (`ticket_user_id`) USING BTREE,
  KEY `d_order_ticket_user_create_order_time_IDX` (`create_order_time`) USING BTREE,
  KEY `idx_order_ticket_user_user_program_status` (`user_id`,`program_id`,`order_status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人订单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_ticket_user_1`
--

LOCK TABLES `d_order_ticket_user_1` WRITE;
/*!40000 ALTER TABLE `d_order_ticket_user_1` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_ticket_user_1` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_ticket_user_2`
--

DROP TABLE IF EXISTS `d_order_ticket_user_2`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_ticket_user_2` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `ticket_user_id` bigint(20) NOT NULL COMMENT '购票人id',
  `seat_id` bigint(20) NOT NULL COMMENT '座位id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息',
  `ticket_category_id` bigint(20) DEFAULT NULL COMMENT '节目票档id',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `pay_order_price` decimal(10,2) DEFAULT NULL COMMENT '支付订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单 5:退款中',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `d_order_ticket_user_order_id_IDX` (`order_number`) USING BTREE,
  KEY `d_order_ticket_user_user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_ticket_user_ticket_user_id_IDX` (`ticket_user_id`) USING BTREE,
  KEY `d_order_ticket_user_create_order_time_IDX` (`create_order_time`) USING BTREE,
  KEY `idx_order_ticket_user_user_program_status` (`user_id`,`program_id`,`order_status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人订单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_ticket_user_2`
--

LOCK TABLES `d_order_ticket_user_2` WRITE;
/*!40000 ALTER TABLE `d_order_ticket_user_2` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_ticket_user_2` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_ticket_user_3`
--

DROP TABLE IF EXISTS `d_order_ticket_user_3`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_ticket_user_3` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `ticket_user_id` bigint(20) NOT NULL COMMENT '购票人id',
  `seat_id` bigint(20) NOT NULL COMMENT '座位id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息',
  `ticket_category_id` bigint(20) DEFAULT NULL COMMENT '节目票档id',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `pay_order_price` decimal(10,2) DEFAULT NULL COMMENT '支付订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单 5:退款中',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `d_order_ticket_user_order_id_IDX` (`order_number`) USING BTREE,
  KEY `d_order_ticket_user_user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_ticket_user_ticket_user_id_IDX` (`ticket_user_id`) USING BTREE,
  KEY `d_order_ticket_user_create_order_time_IDX` (`create_order_time`) USING BTREE,
  KEY `idx_order_ticket_user_user_program_status` (`user_id`,`program_id`,`order_status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人订单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_ticket_user_3`
--

LOCK TABLES `d_order_ticket_user_3` WRITE;
/*!40000 ALTER TABLE `d_order_ticket_user_3` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_ticket_user_3` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_ticket_user_record_0`
--

DROP TABLE IF EXISTS `d_order_ticket_user_record_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_ticket_user_record_0` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `identifier_id` bigint(20) DEFAULT NULL COMMENT '记录id',
  `ticket_user_order_id` bigint(20) NOT NULL COMMENT '购票人订单id',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `ticket_user_id` bigint(20) NOT NULL COMMENT '购票人id',
  `seat_id` bigint(20) NOT NULL COMMENT '座位id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息',
  `ticket_category_id` bigint(20) DEFAULT NULL COMMENT '节目票档id',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `record_type_code` int(3) DEFAULT NULL COMMENT '记录类型编码 1:扣减余票 2:改变状态 3:增加余票',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `create_type` int(3) NOT NULL DEFAULT '1' COMMENT '创建类型 1:正常创建 2:补偿创建',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `d_order_ticket_user_record_order_id_IDX` (`order_number`) USING BTREE,
  KEY `d_order_ticket_user_record_ticket_user_order_id_IDX` (`ticket_user_order_id`) USING BTREE,
  KEY `d_order_ticket_user_record_user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_ticket_user_record_ticket_user_id_IDX` (`ticket_user_id`) USING BTREE,
  KEY `idx_order_ticket_user_record_order_reconcile` (`order_number`,`reconciliation_status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人订单记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_ticket_user_record_0`
--

LOCK TABLES `d_order_ticket_user_record_0` WRITE;
/*!40000 ALTER TABLE `d_order_ticket_user_record_0` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_ticket_user_record_0` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_ticket_user_record_1`
--

DROP TABLE IF EXISTS `d_order_ticket_user_record_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_ticket_user_record_1` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `identifier_id` bigint(20) DEFAULT NULL COMMENT '记录id',
  `ticket_user_order_id` bigint(20) NOT NULL COMMENT '购票人订单id',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `ticket_user_id` bigint(20) NOT NULL COMMENT '购票人id',
  `seat_id` bigint(20) NOT NULL COMMENT '座位id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息',
  `ticket_category_id` bigint(20) DEFAULT NULL COMMENT '节目票档id',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `record_type_code` int(3) DEFAULT NULL COMMENT '记录类型编码 1:扣减余票 2:改变状态 3:增加余票',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `create_type` int(3) NOT NULL DEFAULT '1' COMMENT '创建类型 1:正常创建 2:补偿创建',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `d_order_ticket_user_record_order_id_IDX` (`order_number`) USING BTREE,
  KEY `d_order_ticket_user_record_ticket_user_order_id_IDX` (`ticket_user_order_id`) USING BTREE,
  KEY `d_order_ticket_user_record_user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_ticket_user_record_ticket_user_id_IDX` (`ticket_user_id`) USING BTREE,
  KEY `idx_order_ticket_user_record_order_reconcile` (`order_number`,`reconciliation_status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人订单记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_ticket_user_record_1`
--

LOCK TABLES `d_order_ticket_user_record_1` WRITE;
/*!40000 ALTER TABLE `d_order_ticket_user_record_1` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_ticket_user_record_1` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_ticket_user_record_2`
--

DROP TABLE IF EXISTS `d_order_ticket_user_record_2`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_ticket_user_record_2` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `identifier_id` bigint(20) DEFAULT NULL COMMENT '记录id',
  `ticket_user_order_id` bigint(20) NOT NULL COMMENT '购票人订单id',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `ticket_user_id` bigint(20) NOT NULL COMMENT '购票人id',
  `seat_id` bigint(20) NOT NULL COMMENT '座位id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息',
  `ticket_category_id` bigint(20) DEFAULT NULL COMMENT '节目票档id',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `record_type_code` int(3) DEFAULT NULL COMMENT '记录类型编码 1:扣减余票 2:改变状态 3:增加余票',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `create_type` int(3) NOT NULL DEFAULT '1' COMMENT '创建类型 1:正常创建 2:补偿创建',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `d_order_ticket_user_record_order_id_IDX` (`order_number`) USING BTREE,
  KEY `d_order_ticket_user_record_ticket_user_order_id_IDX` (`ticket_user_order_id`) USING BTREE,
  KEY `d_order_ticket_user_record_user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_ticket_user_record_ticket_user_id_IDX` (`ticket_user_id`) USING BTREE,
  KEY `idx_order_ticket_user_record_order_reconcile` (`order_number`,`reconciliation_status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人订单记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_ticket_user_record_2`
--

LOCK TABLES `d_order_ticket_user_record_2` WRITE;
/*!40000 ALTER TABLE `d_order_ticket_user_record_2` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_ticket_user_record_2` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_order_ticket_user_record_3`
--

DROP TABLE IF EXISTS `d_order_ticket_user_record_3`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_order_ticket_user_record_3` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `identifier_id` bigint(20) DEFAULT NULL COMMENT '记录id',
  `ticket_user_order_id` bigint(20) NOT NULL COMMENT '购票人订单id',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `ticket_user_id` bigint(20) NOT NULL COMMENT '购票人id',
  `seat_id` bigint(20) NOT NULL COMMENT '座位id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息',
  `ticket_category_id` bigint(20) DEFAULT NULL COMMENT '节目票档id',
  `order_price` decimal(10,2) DEFAULT NULL COMMENT '订单价格',
  `record_type_code` int(3) DEFAULT NULL COMMENT '记录类型编码 1:扣减余票 2:改变状态 3:增加余票',
  `reconciliation_status` int(3) DEFAULT '1' COMMENT '对账状态 1:未对账 2:对账完成没有问题 3:对账有问题处理完毕 4:对账完成有问题',
  `create_type` int(3) NOT NULL DEFAULT '1' COMMENT '创建类型 1:正常创建 2:补偿创建',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `d_order_ticket_user_record_order_id_IDX` (`order_number`) USING BTREE,
  KEY `d_order_ticket_user_record_ticket_user_order_id_IDX` (`ticket_user_order_id`) USING BTREE,
  KEY `d_order_ticket_user_record_user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_ticket_user_record_ticket_user_id_IDX` (`ticket_user_id`) USING BTREE,
  KEY `idx_order_ticket_user_record_order_reconcile` (`order_number`,`reconciliation_status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人订单记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_order_ticket_user_record_3`
--

LOCK TABLES `d_order_ticket_user_record_3` WRITE;
/*!40000 ALTER TABLE `d_order_ticket_user_record_3` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_order_ticket_user_record_3` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Tables for 8-shard expansion (gene: table = key & 7)
--

DROP TABLE IF EXISTS `d_order_4`;
CREATE TABLE `d_order_4` LIKE `d_order_0`;
DROP TABLE IF EXISTS `d_order_5`;
CREATE TABLE `d_order_5` LIKE `d_order_0`;
DROP TABLE IF EXISTS `d_order_6`;
CREATE TABLE `d_order_6` LIKE `d_order_0`;
DROP TABLE IF EXISTS `d_order_7`;
CREATE TABLE `d_order_7` LIKE `d_order_0`;

DROP TABLE IF EXISTS `d_order_ticket_user_4`;
CREATE TABLE `d_order_ticket_user_4` LIKE `d_order_ticket_user_0`;
DROP TABLE IF EXISTS `d_order_ticket_user_5`;
CREATE TABLE `d_order_ticket_user_5` LIKE `d_order_ticket_user_0`;
DROP TABLE IF EXISTS `d_order_ticket_user_6`;
CREATE TABLE `d_order_ticket_user_6` LIKE `d_order_ticket_user_0`;
DROP TABLE IF EXISTS `d_order_ticket_user_7`;
CREATE TABLE `d_order_ticket_user_7` LIKE `d_order_ticket_user_0`;

DROP TABLE IF EXISTS `d_order_ticket_user_record_4`;
CREATE TABLE `d_order_ticket_user_record_4` LIKE `d_order_ticket_user_record_0`;
DROP TABLE IF EXISTS `d_order_ticket_user_record_5`;
CREATE TABLE `d_order_ticket_user_record_5` LIKE `d_order_ticket_user_record_0`;
DROP TABLE IF EXISTS `d_order_ticket_user_record_6`;
CREATE TABLE `d_order_ticket_user_record_6` LIKE `d_order_ticket_user_record_0`;
DROP TABLE IF EXISTS `d_order_ticket_user_record_7`;
CREATE TABLE `d_order_ticket_user_record_7` LIKE `d_order_ticket_user_record_0`;

DROP TABLE IF EXISTS `d_order_program_0`;
CREATE TABLE `d_order_program_0` (
 `id` bigint NOT NULL COMMENT '主键id',
 `program_id` bigint NOT NULL COMMENT '节目id',
 `order_number` bigint NOT NULL COMMENT '订单编号',
 `identifier_id` bigint DEFAULT NULL COMMENT '记录id',
 `handle_status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '处理状态 1:未处理 2:已处理',
 `create_time` datetime NOT NULL COMMENT '创建时间',
 `edit_time` datetime NOT NULL COMMENT '编辑时间',
 `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
 PRIMARY KEY (`id`),
 KEY `order_program_program_id_idx` (`program_id`) USING BTREE,
 KEY `idx_order_program_program_status` (`program_id`,`handle_status`) USING BTREE,
 KEY `order_program_order_number_idx` (`order_number`) USING BTREE,
 KEY `order_program_identifier_id_idx` (`identifier_id`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='节目订单表';

DROP TABLE IF EXISTS `d_order_program_1`;
CREATE TABLE `d_order_program_1` (
 `id` bigint NOT NULL COMMENT '主键id',
 `program_id` bigint NOT NULL COMMENT '节目id',
 `order_number` bigint NOT NULL COMMENT '订单编号',
 `identifier_id` bigint DEFAULT NULL COMMENT '记录id',
 `handle_status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '处理状态 1:未处理 2:已处理',
 `create_time` datetime NOT NULL COMMENT '创建时间',
 `edit_time` datetime NOT NULL COMMENT '编辑时间',
 `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
 PRIMARY KEY (`id`),
 KEY `order_program_program_id_idx` (`program_id`) USING BTREE,
 KEY `idx_order_program_program_status` (`program_id`,`handle_status`) USING BTREE,
 KEY `order_program_order_number_idx` (`order_number`) USING BTREE,
 KEY `order_program_identifier_id_idx` (`identifier_id`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='节目订单表';

DROP TABLE IF EXISTS `d_order_program_sync_0`;
CREATE TABLE `d_order_program_sync_0` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键id',
  `order_number` bigint NOT NULL COMMENT '订单编号（分片键）',
  `sync_status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '0:无需同步 1:待同步 2:已同步 3:死信',
  `attempts` int NOT NULL DEFAULT '0' COMMENT '已尝试次数',
  `next_time` datetime NOT NULL COMMENT '下次允许同步时间',
  `payload` text NOT NULL COMMENT 'ProgramSyncPayload JSON',
  `error` varchar(500) DEFAULT NULL COMMENT '最近一次失败原因',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_program_sync_order` (`order_number`),
  KEY `idx_order_program_sync_due` (`sync_status`,`next_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='节目数据同步 outbox';

DROP TABLE IF EXISTS `d_order_program_sync_1`;
CREATE TABLE `d_order_program_sync_1` LIKE `d_order_program_sync_0`;

DROP TABLE IF EXISTS `d_order_refund_apply_0`;
CREATE TABLE `d_order_refund_apply_0` (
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
  `next_confirm_time` datetime NOT NULL COMMENT '下次允许确认渠道结果的时间（退避游标；确认任务按它取批，没有结论就往后推，避免个别永久处理中的申请占满批次）',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  `active_order_number` bigint GENERATED ALWAYS AS (CASE WHEN `apply_status` IN (1,2,3) THEN `order_number` ELSE NULL END) STORED COMMENT '活跃申请唯一键',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refund_apply_no` (`apply_no`),
  UNIQUE KEY `uk_refund_apply_active_order` (`active_order_number`),
  KEY `idx_refund_apply_order` (`order_number`),
  KEY `idx_refund_apply_user` (`user_id`,`apply_status`),
  KEY `idx_refund_apply_confirm_due` (`apply_status`,`next_confirm_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退票申请单';

DROP TABLE IF EXISTS `d_order_refund_apply_1`;
CREATE TABLE `d_order_refund_apply_1` LIKE `d_order_refund_apply_0`;
DROP TABLE IF EXISTS `d_order_refund_apply_2`;
CREATE TABLE `d_order_refund_apply_2` LIKE `d_order_refund_apply_0`;
DROP TABLE IF EXISTS `d_order_refund_apply_3`;
CREATE TABLE `d_order_refund_apply_3` LIKE `d_order_refund_apply_0`;
DROP TABLE IF EXISTS `d_order_refund_apply_4`;
CREATE TABLE `d_order_refund_apply_4` LIKE `d_order_refund_apply_0`;
DROP TABLE IF EXISTS `d_order_refund_apply_5`;
CREATE TABLE `d_order_refund_apply_5` LIKE `d_order_refund_apply_0`;
DROP TABLE IF EXISTS `d_order_refund_apply_6`;
CREATE TABLE `d_order_refund_apply_6` LIKE `d_order_refund_apply_0`;
DROP TABLE IF EXISTS `d_order_refund_apply_7`;
CREATE TABLE `d_order_refund_apply_7` LIKE `d_order_refund_apply_0`;

DROP TABLE IF EXISTS `d_ticket_0`;
CREATE TABLE `d_ticket_0` (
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

DROP TABLE IF EXISTS `d_ticket_1`;
CREATE TABLE `d_ticket_1` LIKE `d_ticket_0`;
DROP TABLE IF EXISTS `d_ticket_2`;
CREATE TABLE `d_ticket_2` LIKE `d_ticket_0`;
DROP TABLE IF EXISTS `d_ticket_3`;
CREATE TABLE `d_ticket_3` LIKE `d_ticket_0`;
DROP TABLE IF EXISTS `d_ticket_4`;
CREATE TABLE `d_ticket_4` LIKE `d_ticket_0`;
DROP TABLE IF EXISTS `d_ticket_5`;
CREATE TABLE `d_ticket_5` LIKE `d_ticket_0`;
DROP TABLE IF EXISTS `d_ticket_6`;
CREATE TABLE `d_ticket_6` LIKE `d_ticket_0`;
DROP TABLE IF EXISTS `d_ticket_7`;
CREATE TABLE `d_ticket_7` LIKE `d_ticket_0`;

-- 候补订单表（基因分片 waitlist_no 携带 user_id 低位基因）

DROP TABLE IF EXISTS `d_waitlist_order_0`;
CREATE TABLE `d_waitlist_order_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `waitlist_no` bigint NOT NULL COMMENT '候补单号（携带 user_id 低位基因）',
  `user_id` bigint NOT NULL COMMENT '候补用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `ticket_category_id` bigint NOT NULL COMMENT '票档id',
  `ticket_count` int NOT NULL COMMENT '候补张数',
  `require_contiguous` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否要求连座 1是 0否',
  `ticket_user_ids` varchar(512) DEFAULT NULL COMMENT '购票人id列表',
  `total_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '预授权金额',
  `waitlist_status` tinyint NOT NULL DEFAULT '1' COMMENT '1候补中 2已兑现 3已过期退回 4主动取消',
  `fulfilled_order_number` bigint DEFAULT NULL COMMENT '兑现后的正式订单号',
  `expire_time` datetime NOT NULL COMMENT '候补过期时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_waitlist_no` (`waitlist_no`),
  KEY `idx_waitlist_user` (`user_id`),
  KEY `idx_waitlist_status_expire` (`waitlist_status`,`expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='候补订单表';

DROP TABLE IF EXISTS `d_waitlist_order_1`;
CREATE TABLE `d_waitlist_order_1` (
  `id` bigint NOT NULL COMMENT '主键id',
  `waitlist_no` bigint NOT NULL COMMENT '候补单号（携带 user_id 低位基因）',
  `user_id` bigint NOT NULL COMMENT '候补用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `ticket_category_id` bigint NOT NULL COMMENT '票档id',
  `ticket_count` int NOT NULL COMMENT '候补张数',
  `require_contiguous` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否要求连座 1是 0否',
  `ticket_user_ids` varchar(512) DEFAULT NULL COMMENT '购票人id列表',
  `total_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '预授权金额',
  `waitlist_status` tinyint NOT NULL DEFAULT '1' COMMENT '1候补中 2已兑现 3已过期退回 4主动取消',
  `fulfilled_order_number` bigint DEFAULT NULL COMMENT '兑现后的正式订单号',
  `expire_time` datetime NOT NULL COMMENT '候补过期时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_waitlist_no` (`waitlist_no`),
  KEY `idx_waitlist_user` (`user_id`),
  KEY `idx_waitlist_status_expire` (`waitlist_status`,`expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='候补订单表';

DROP TABLE IF EXISTS `d_waitlist_order_2`;
CREATE TABLE `d_waitlist_order_2` (
  `id` bigint NOT NULL COMMENT '主键id',
  `waitlist_no` bigint NOT NULL COMMENT '候补单号（携带 user_id 低位基因）',
  `user_id` bigint NOT NULL COMMENT '候补用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `ticket_category_id` bigint NOT NULL COMMENT '票档id',
  `ticket_count` int NOT NULL COMMENT '候补张数',
  `require_contiguous` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否要求连座 1是 0否',
  `ticket_user_ids` varchar(512) DEFAULT NULL COMMENT '购票人id列表',
  `total_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '预授权金额',
  `waitlist_status` tinyint NOT NULL DEFAULT '1' COMMENT '1候补中 2已兑现 3已过期退回 4主动取消',
  `fulfilled_order_number` bigint DEFAULT NULL COMMENT '兑现后的正式订单号',
  `expire_time` datetime NOT NULL COMMENT '候补过期时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_waitlist_no` (`waitlist_no`),
  KEY `idx_waitlist_user` (`user_id`),
  KEY `idx_waitlist_status_expire` (`waitlist_status`,`expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='候补订单表';

DROP TABLE IF EXISTS `d_waitlist_order_3`;
CREATE TABLE `d_waitlist_order_3` (
  `id` bigint NOT NULL COMMENT '主键id',
  `waitlist_no` bigint NOT NULL COMMENT '候补单号（携带 user_id 低位基因）',
  `user_id` bigint NOT NULL COMMENT '候补用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `ticket_category_id` bigint NOT NULL COMMENT '票档id',
  `ticket_count` int NOT NULL COMMENT '候补张数',
  `require_contiguous` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否要求连座 1是 0否',
  `ticket_user_ids` varchar(512) DEFAULT NULL COMMENT '购票人id列表',
  `total_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '预授权金额',
  `waitlist_status` tinyint NOT NULL DEFAULT '1' COMMENT '1候补中 2已兑现 3已过期退回 4主动取消',
  `fulfilled_order_number` bigint DEFAULT NULL COMMENT '兑现后的正式订单号',
  `expire_time` datetime NOT NULL COMMENT '候补过期时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_waitlist_no` (`waitlist_no`),
  KEY `idx_waitlist_user` (`user_id`),
  KEY `idx_waitlist_status_expire` (`waitlist_status`,`expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='候补订单表';

DROP TABLE IF EXISTS `d_waitlist_order_4`;
CREATE TABLE `d_waitlist_order_4` (
  `id` bigint NOT NULL COMMENT '主键id',
  `waitlist_no` bigint NOT NULL COMMENT '候补单号（携带 user_id 低位基因）',
  `user_id` bigint NOT NULL COMMENT '候补用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `ticket_category_id` bigint NOT NULL COMMENT '票档id',
  `ticket_count` int NOT NULL COMMENT '候补张数',
  `require_contiguous` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否要求连座 1是 0否',
  `ticket_user_ids` varchar(512) DEFAULT NULL COMMENT '购票人id列表',
  `total_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '预授权金额',
  `waitlist_status` tinyint NOT NULL DEFAULT '1' COMMENT '1候补中 2已兑现 3已过期退回 4主动取消',
  `fulfilled_order_number` bigint DEFAULT NULL COMMENT '兑现后的正式订单号',
  `expire_time` datetime NOT NULL COMMENT '候补过期时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_waitlist_no` (`waitlist_no`),
  KEY `idx_waitlist_user` (`user_id`),
  KEY `idx_waitlist_status_expire` (`waitlist_status`,`expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='候补订单表';

DROP TABLE IF EXISTS `d_waitlist_order_5`;
CREATE TABLE `d_waitlist_order_5` (
  `id` bigint NOT NULL COMMENT '主键id',
  `waitlist_no` bigint NOT NULL COMMENT '候补单号（携带 user_id 低位基因）',
  `user_id` bigint NOT NULL COMMENT '候补用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `ticket_category_id` bigint NOT NULL COMMENT '票档id',
  `ticket_count` int NOT NULL COMMENT '候补张数',
  `require_contiguous` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否要求连座 1是 0否',
  `ticket_user_ids` varchar(512) DEFAULT NULL COMMENT '购票人id列表',
  `total_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '预授权金额',
  `waitlist_status` tinyint NOT NULL DEFAULT '1' COMMENT '1候补中 2已兑现 3已过期退回 4主动取消',
  `fulfilled_order_number` bigint DEFAULT NULL COMMENT '兑现后的正式订单号',
  `expire_time` datetime NOT NULL COMMENT '候补过期时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_waitlist_no` (`waitlist_no`),
  KEY `idx_waitlist_user` (`user_id`),
  KEY `idx_waitlist_status_expire` (`waitlist_status`,`expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='候补订单表';

DROP TABLE IF EXISTS `d_waitlist_order_6`;
CREATE TABLE `d_waitlist_order_6` (
  `id` bigint NOT NULL COMMENT '主键id',
  `waitlist_no` bigint NOT NULL COMMENT '候补单号（携带 user_id 低位基因）',
  `user_id` bigint NOT NULL COMMENT '候补用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `ticket_category_id` bigint NOT NULL COMMENT '票档id',
  `ticket_count` int NOT NULL COMMENT '候补张数',
  `require_contiguous` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否要求连座 1是 0否',
  `ticket_user_ids` varchar(512) DEFAULT NULL COMMENT '购票人id列表',
  `total_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '预授权金额',
  `waitlist_status` tinyint NOT NULL DEFAULT '1' COMMENT '1候补中 2已兑现 3已过期退回 4主动取消',
  `fulfilled_order_number` bigint DEFAULT NULL COMMENT '兑现后的正式订单号',
  `expire_time` datetime NOT NULL COMMENT '候补过期时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_waitlist_no` (`waitlist_no`),
  KEY `idx_waitlist_user` (`user_id`),
  KEY `idx_waitlist_status_expire` (`waitlist_status`,`expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='候补订单表';

DROP TABLE IF EXISTS `d_waitlist_order_7`;
CREATE TABLE `d_waitlist_order_7` (
  `id` bigint NOT NULL COMMENT '主键id',
  `waitlist_no` bigint NOT NULL COMMENT '候补单号（携带 user_id 低位基因）',
  `user_id` bigint NOT NULL COMMENT '候补用户id',
  `program_id` bigint NOT NULL COMMENT '节目id',
  `ticket_category_id` bigint NOT NULL COMMENT '票档id',
  `ticket_count` int NOT NULL COMMENT '候补张数',
  `require_contiguous` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否要求连座 1是 0否',
  `ticket_user_ids` varchar(512) DEFAULT NULL COMMENT '购票人id列表',
  `total_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '预授权金额',
  `waitlist_status` tinyint NOT NULL DEFAULT '1' COMMENT '1候补中 2已兑现 3已过期退回 4主动取消',
  `fulfilled_order_number` bigint DEFAULT NULL COMMENT '兑现后的正式订单号',
  `expire_time` datetime NOT NULL COMMENT '候补过期时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_waitlist_no` (`waitlist_no`),
  KEY `idx_waitlist_user` (`user_id`),
  KEY `idx_waitlist_status_expire` (`waitlist_status`,`expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='候补订单表';
