SET NAMES utf8mb4;
-- 默认渠道 0001（内聚到 user-service 后的最小演示渠道种子）。
USE ticketflow_user_0;

INSERT IGNORE INTO `d_channel_data` VALUES (7762202481762402304,'pc网站','0001','pc网站平台','${RSA_PUBLIC_KEY}','${RSA_PRIVATE_KEY}','${AES_KEY}','${DATA_PUBLIC_KEY}','${DATA_PRIVATE_KEY}','${TOKEN_SECRET}',1,'2024-01-07 22:15:00','2024-01-07 22:15:00');
