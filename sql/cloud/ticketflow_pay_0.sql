SET NAMES utf8mb4;


USE ticketflow_pay_0;

DROP TABLE IF EXISTS `d_pay_bill_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_pay_bill_0` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `pay_number` varchar(64) DEFAULT NULL COMMENT '支付流水号',
  `out_order_no` varchar(64) NOT NULL COMMENT '商户订单号',
  `pay_channel` varchar(64) DEFAULT NULL COMMENT '支付渠道',
  `pay_scene` varchar(64) DEFAULT NULL COMMENT '支付环境',
  `subject` varchar(512) DEFAULT NULL COMMENT '订单标题',
  `trade_number` varchar(256) DEFAULT NULL COMMENT '三方交易凭证号',
  `pay_amount` decimal(10,2) NOT NULL COMMENT '支付金额',
  `pay_bill_type` int(11) NOT NULL COMMENT '支付种类 详细见枚举PayBillType',
  `pay_bill_status` int(11) NOT NULL DEFAULT '11' COMMENT '账单支付状态 11未支付 12已取消 13已支付 14已退单 15退款中（数值刻意与 d_order.order_status 的 1-5 错开，映射见 PayBillStatus#toOrderStatus）',
  `pay_request_time` datetime DEFAULT NULL COMMENT '最近一次发起支付时间',
  `pay_time` datetime DEFAULT NULL COMMENT '支付完成时间',
  `close_time` datetime DEFAULT NULL COMMENT '渠道交易关闭时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '状态 1：未删除 0：删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_pay_bill_out_order_no_IDX` (`out_order_no`) USING BTREE,
  KEY `d_pay_bill_status_time_IDX` (`pay_bill_status`, `pay_request_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_pay_bill_0`
--

LOCK TABLES `d_pay_bill_0` WRITE;
/*!40000 ALTER TABLE `d_pay_bill_0` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_pay_bill_0` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_pay_bill_1`
--

DROP TABLE IF EXISTS `d_pay_bill_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_pay_bill_1` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `pay_number` varchar(64) DEFAULT NULL COMMENT '支付流水号',
  `out_order_no` varchar(64) NOT NULL COMMENT '商户订单号',
  `pay_channel` varchar(64) DEFAULT NULL COMMENT '支付渠道',
  `pay_scene` varchar(64) DEFAULT NULL COMMENT '支付环境',
  `subject` varchar(512) DEFAULT NULL COMMENT '订单标题',
  `trade_number` varchar(256) DEFAULT NULL COMMENT '三方交易凭证号',
  `pay_amount` decimal(10,2) NOT NULL COMMENT '支付金额',
  `pay_bill_type` int(11) NOT NULL COMMENT '支付种类 详细见枚举PayBillType',
  `pay_bill_status` int(11) NOT NULL DEFAULT '11' COMMENT '账单支付状态 11未支付 12已取消 13已支付 14已退单 15退款中（数值刻意与 d_order.order_status 的 1-5 错开，映射见 PayBillStatus#toOrderStatus）',
  `pay_request_time` datetime DEFAULT NULL COMMENT '最近一次发起支付时间',
  `pay_time` datetime DEFAULT NULL COMMENT '支付完成时间',
  `close_time` datetime DEFAULT NULL COMMENT '渠道交易关闭时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '状态 1：未删除 0：删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_pay_bill_out_order_no_IDX` (`out_order_no`) USING BTREE,
  KEY `d_pay_bill_status_time_IDX` (`pay_bill_status`, `pay_request_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_pay_bill_1`
--

LOCK TABLES `d_pay_bill_1` WRITE;
/*!40000 ALTER TABLE `d_pay_bill_1` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_pay_bill_1` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_refund_bill_0`
--

DROP TABLE IF EXISTS `d_refund_bill_0`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_refund_bill_0` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `out_order_no` varchar(64) NOT NULL COMMENT '商户订单号',
  `pay_bill_id` bigint(20) NOT NULL COMMENT '账单id',
  `out_refund_no` varchar(64) DEFAULT NULL COMMENT '退款单号（渠道幂等键、退款查询依据）',
  `refund_amount` decimal(10,2) NOT NULL COMMENT '退款金额',
  `refund_status` int(11) NOT NULL DEFAULT '1' COMMENT '账单退款状态 1:退款处理中 2:已退款 3:退款失败 4:受理待确认',
  `refund_time` datetime DEFAULT NULL COMMENT '退款时间',
  `reason` varchar(50) DEFAULT NULL COMMENT '退款原因',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '状态 1：未删除 0：删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_refund_bill_out_refund_no_IDX` (`out_refund_no`) USING BTREE,
  KEY `d_refund_bill_order_no_IDX` (`out_order_no`, `refund_status`, `status`) USING BTREE,
  KEY `d_refund_bill_check_IDX` (`status`, `refund_status`, `create_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退款表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_refund_bill_0`
--

LOCK TABLES `d_refund_bill_0` WRITE;
/*!40000 ALTER TABLE `d_refund_bill_0` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_refund_bill_0` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `d_refund_bill_1`
--

DROP TABLE IF EXISTS `d_refund_bill_1`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!40101 SET character_set_client = utf8 */;
CREATE TABLE `d_refund_bill_1` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `out_order_no` varchar(64) NOT NULL COMMENT '商户订单号',
  `pay_bill_id` bigint(20) NOT NULL COMMENT '账单id',
  `out_refund_no` varchar(64) DEFAULT NULL COMMENT '退款单号（渠道幂等键、退款查询依据）',
  `refund_amount` decimal(10,2) NOT NULL COMMENT '退款金额',
  `refund_status` int(11) NOT NULL DEFAULT '1' COMMENT '账单退款状态 1:退款处理中 2:已退款 3:退款失败 4:受理待确认',
  `refund_time` datetime DEFAULT NULL COMMENT '退款时间',
  `reason` varchar(50) DEFAULT NULL COMMENT '退款原因',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '状态 1：未删除 0：删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_refund_bill_out_refund_no_IDX` (`out_refund_no`) USING BTREE,
  KEY `d_refund_bill_order_no_IDX` (`out_order_no`, `refund_status`, `status`) USING BTREE,
  KEY `d_refund_bill_check_IDX` (`status`, `refund_status`, `create_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退款表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `d_refund_bill_1`
--

LOCK TABLES `d_refund_bill_1` WRITE;
/*!40000 ALTER TABLE `d_refund_bill_1` DISABLE KEYS */;
/*!40000 ALTER TABLE `d_refund_bill_1` ENABLE KEYS */;
UNLOCK TABLES;

