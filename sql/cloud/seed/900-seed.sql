-- =============================================================================
-- TicketFlow 最小种子数据（唯一允许入库的初始数据）
--
-- 原则：
--   * 只放「系统跑起来必需」的字典数据，外加一条手写的演示节目（集成测试按 id 引用）；
--   * 不含真实姓名、手机号、身份证件号，也不含第三方站点抓来的演出文案与图片外链；
--   * 更多演出、座位、订单样本属于本地数据，不入库（见 .gitignore 的 sql/local/）。
--
-- 由 docker/mysql/init.d/01-init-schemas.sh 在表结构之后执行。
-- =============================================================================
SET NAMES utf8mb4;
-- 必须显式切库：执行器（init 脚本 / 集成测试）连续执行多个 .sql，
-- 不定库就会落到上一个脚本的 USE 目标里，种子数据会写进错的分片库。
USE ticketflow_program_0;

-- ---------------------------------------------------------------------------
-- 节目分类：10 个一级分类 + 11 个二级分类（前端分类页与筛选项依赖这些 id）
-- ---------------------------------------------------------------------------
INSERT INTO `d_program_category` VALUES
(1,0,'演唱会',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(2,0,'话剧歌剧',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(3,0,'体育',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(4,0,'儿童亲子',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(5,0,'展览休闲',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(6,0,'音乐会',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(7,0,'曲苑杂坛',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(8,0,'舞蹈芭蕾',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(9,0,'二次元',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(10,0,'旅游展览',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(11,1,'livehouse',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(12,1,'其他',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(13,1,'音乐节',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(14,2,'话剧',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(15,2,'歌剧',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(16,2,'音乐剧',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(17,3,'足球',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(18,3,'篮球',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(19,6,'音乐会',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(20,8,'芭蕾',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(21,10,'景区',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1);
-- ---------------------------------------------------------------------------
-- 演示节目（integration 测试与本地联调共用）
--   program id=4 的基因路由落 ds_0 / *_0 表，ProgramOrderITBase 依赖这一点；
--   票档 6 = 普通票 199 元 remain 20，票档 7 = VIP 票 299 元 remain 20。
--   座位只放 2 个普通票演示座位，供本地 UI / 冒烟脚本真实走选座下单。
-- ---------------------------------------------------------------------------
INSERT INTO `d_program_0` (
  id, program_group_id, prime, area_id, program_category_id, parent_program_category_id,
  title, actor, place, item_picture, pre_sell, pre_sell_instruction, important_notice, detail,
  per_order_limit_purchase_count, per_account_limit_purchase_count, refund_ticket_rule,
  delivery_instruction, entry_rule, child_purchase, invoice_specification,
  real_ticket_purchase_rule, abnormal_order_description, kind_reminder,
  performance_duration, entry_time, min_performance_count, main_actor, min_performance_duration,
  prohibited_item, deposit_specification, total_count, permit_refund, refund_explain,
  rel_name_ticket_entrance, rel_name_ticket_entrance_explain, permit_choose_seat,
  choose_seat_explain, electronic_delivery_ticket, electronic_delivery_ticket_explain,
  electronic_invoice, electronic_invoice_explain, high_heat, program_status,
  issue_time, create_time, edit_time, status
) VALUES (
  4, 4, 1, 2, 1, 1,
  '示例演出（本地演示数据）', '示例艺人', '示例场馆', '', 0,
  '示例预售说明', '示例重要通知', '这是用于本地演示与集成测试的占位演出，不代表任何真实演出。',
  6, 6, '示例退票规则',
  '示例配送说明', '示例入场规则', '示例儿童购票说明', '示例发票说明',
  '示例实名购票规则', '示例异常订单说明', '示例温馨提示',
  '约 120 分钟', '提前 60 分钟', 10, '示例艺人', '120 分钟',
  '示例禁带物品', '示例寄存说明', 40, 0, '示例退款说明',
  0, '示例实名入场说明', 1,
  '本项目支持选座', 1, '电子票',
  1, '电子发票', 0, 1,
  '2024-01-08 00:00:00', '2024-01-08 00:00:00', '2024-01-08 00:00:00', 1
);

INSERT INTO `d_program_group_0` (id, program_json, recent_show_time, create_time, edit_time, status)
VALUES (4, '[{"programId":4,"areaId":2,"areaIdName":"北京"}]', '2026-08-20 19:00:00',
        '2024-01-08 00:00:00', '2024-01-08 00:00:00', 1);

INSERT INTO `d_program_show_time_0` (id, program_id, show_time, show_day_time, show_week_time, area_id, create_time, edit_time, status)
VALUES (2, 4, '2026-08-20 19:00:00', '2026-08-20 00:00:00', '周四', NULL,
        '2024-01-08 00:00:00', '2024-01-08 00:00:00', 1);

INSERT INTO `d_ticket_category_0` (id, program_id, introduce, price, total_number, remain_number, create_time, edit_time, status)
VALUES (6, 4, '普通票', 199.00, 20, 20, '2024-01-08 00:00:00', '2024-01-08 00:00:00', 1),
       (7, 4, 'VIP票', 299.00, 20, 20, '2024-01-08 00:00:00', '2024-01-08 00:00:00', 1);

-- 演示座位：只放 2 个普通票座位，供本地 UI / 冒烟脚本真实走选座下单；
-- 集成测试会用同样的 id 做幂等 upsert，避免重复插入。
INSERT INTO `d_seat_0` (id, program_id, ticket_category_id, row_code, col_code, seat_type, price, sell_status, lock_order_number, create_time, edit_time, status)
VALUES (1, 4, 6, 1, 1, 1, 199.00, 1, NULL, '2024-01-08 00:00:00', '2024-01-08 00:00:00', 1),
       (2, 4, 6, 1, 2, 1, 199.00, 1, NULL, '2024-01-08 00:00:00', '2024-01-08 00:00:00', 1);
