/**
 * 本地联调用的固定数据
 *
 * 这些数据全部对照真实后端 VO 手工构造：
 * - 节目详情对应 `ticketflow-server-client/ticketflow-program-client/.../vo/ProgramVo.java`
 * - 订单列表/详情对应 `.../ticketflow-order-client/.../vo/OrderListVo.java`、`OrderVo.java`
 * - 登录返回对应 `.../ticketflow-user-client/.../vo/UserLoginVo.java`（只有 userId + token）
 *
 * 所以字段名不要随手改：前端 `src/types/api.ts` 里的接口就是按这些字段声明的，
 * 改这里而不同步改类型，等于自己骗自己。
 *
 * 图片统一用 picsum.photos 的随机图（按 seed 稳定），离线环境会 404，
 * 前端所有 `<img>` 都接了 `onImageError` 兜底，不会裂图卡住。
 */

const POSTER = 'https://picsum.photos/seed/tf/400/560'

/** 10 个一级分类，与 `sql/cloud/ticketflow_program_0.sql` 里 d_program_category 的 type=1 记录一致 */
export const CATEGORIES = [
  { id: 1, name: '演唱会', type: 1 },
  { id: 2, name: '话剧歌剧', type: 1 },
  { id: 3, name: '体育', type: 1 },
  { id: 4, name: '儿童亲子', type: 1 },
  { id: 5, name: '展览休闲', type: 1 },
  { id: 6, name: '音乐会', type: 1 },
  { id: 7, name: '曲苑杂坛', type: 1 },
  { id: 8, name: '舞蹈芭蕾', type: 1 },
  { id: 9, name: '二次元', type: 1 },
  { id: 10, name: '旅游展览', type: 1 },
]

/** 二级分类（挂在「演唱会」下面），用于验证分类页的子类筛选联动 */
export const CHILD_CATEGORIES = [
  { id: 101, parentId: 1, name: '流行演唱会', type: 2 },
  { id: 102, parentId: 1, name: '摇滚现场', type: 2 },
  { id: 103, parentId: 1, name: '民谣专场', type: 2 },
]

/**
 * 城市池 —— 节目按序号轮流落在这几个城市里
 *
 * 原来所有节目都写死 areaId 110100（北京），分类页点「上海 / 广州 …」
 * 后端按 areaId 过滤后一条都不剩，看起来像筛选坏了。这里让城市分布
 * 均匀，选任何城市都能看到结果，选「全部」才拿到全集。
 * CITY / HOT_CITIES / OTHER_CITIES 也都从这份清单派生，避免两处 city id 打架。
 */
export const CITIES = [
  { id: 110100, name: '北京' },
  { id: 310100, name: '上海' },
  { id: 440100, name: '广州' },
  { id: 440300, name: '深圳' },
  { id: 120100, name: '天津' },
  { id: 320100, name: '南京' },
  { id: 330100, name: '杭州' },
  { id: 510100, name: '成都' },
  { id: 420100, name: '武汉' },
  { id: 610100, name: '西安' },
]

function makeProgram(index, category, city = CITIES[0]) {
  return {
    id: 1000 + index,
    title: `${category.name}精选演出 ${index} 号`,
    actor: '主演：张三 / 李四',
    place: '国家大剧院 · 音乐厅',
    itemPicture: `https://picsum.photos/seed/tf${index}/400/560`,
    areaId: city.id,
    areaName: city.name,
    programCategoryId: category.id,
    parentProgramCategoryId: category.id,
    showTime: '2026-12-20 19:30:00',
    showDayTime: '2026-12-20',
    showWeekTime: '星期日',
    minPrice: 180 + index * 10,
    maxPrice: 1280,
  }
}

/** 首页 4 个分区 × 5 条节目（对应 getMainCategory 的返回结构） */
export const HOME_GROUPS = CATEGORIES.slice(0, 4).map((category, groupIndex) => ({
  categoryId: category.id,
  categoryName: category.name,
  programListVoList: Array.from({ length: 5 }, (_, i) =>
    makeProgram(groupIndex * 10 + i + 1, category, CITIES[(groupIndex * 5 + i) % CITIES.length]),
  ),
}))

/** 分类页列表用的 50 条节目（城市按序号轮转，每个城市都有 5 条） */
export const ALL_PROGRAMS = CATEGORIES.flatMap((category, categoryIndex) =>
  Array.from({ length: 5 }, (_, i) => {
    const index = categoryIndex * 5 + i + 1
    const program = makeProgram(index, category, CITIES[index % CITIES.length])
    // 「演唱会」有二级分类：programCategoryId 落在子类上，parentProgramCategoryId
    // 仍是 1。这样点「摇滚现场」能真的筛出子集；其它分类没有子类，两级 id 相同。
    if (category.id === 1) {
      program.programCategoryId = CHILD_CATEGORIES[i % CHILD_CATEGORIES.length].id
    }
    return program
  }),
)

/**
 * 节目详情
 *
 * `permitChooseSeat` 是后端 Integer（1 允许选座 / 0 不允许）：给 1 时详情页
 * 按钮是「选座购买」并进入座位页走完整选座链路；改成 0 则退化为
 * 「立即购买」直接按票档下单。默认给 1 是为了让本地能验证座位图。
 */
export const PROGRAM_DETAIL = {
  id: 1001,
  title: '演唱会精选演出 1 号',
  actor: '主演：张三 / 李四',
  place: '国家大剧院 · 音乐厅',
  areaName: '北京',
  areaId: 110100,
  parentProgramCategoryId: 1,
  itemPicture: POSTER,
  // HTML 型详情：走 DOMPurify 白名单渲染
  detail: '<p>这是一场测试演出。</p><img src="https://picsum.photos/seed/detail/800/450" />',
  showTime: '2026-12-20 19:30:00',
  showWeekTime: '星期日',
  perOrderLimitPurchaseCount: 6,
  importantNotice: '演出票一经售出概不退换，请合理安排时间。',
  ticketCategoryVoList: [
    { id: 11, price: 380, ticketCategoryName: '看台 380 元', introduce: '看台 380 元' },
    { id: 12, price: 680, ticketCategoryName: '内场 680 元', introduce: '内场 680 元' },
    { id: 13, price: 1280, ticketCategoryName: 'VIP 1280 元', introduce: 'VIP 1280 元' },
  ],
  // 购票须知（字段名对齐后端 ProgramVo）
  refundTicketRule: '条件退：演出前 7 天可退',
  entryRule: '凭电子票二维码入场',
  childPurchase: '1.2 米以下儿童谢绝入场',
  invoiceSpecification: '支持开具电子发票',
  realTicketPurchaseRule: '一票一证，需实名购票',
  abnormalOrderDescription: '如遇异常请联系客服 400-000-0000',
  // 观演须知（6 项，字段名对齐后端 ProgramVo）
  performanceDuration: '约 120 分钟（含中场休息）',
  entryTime: '演出前 60 分钟开始入场',
  mainActor: '张三、李四',
  minPerformanceDuration: '90 分钟',
  prohibitedItem: '禁止携带专业摄影设备',
  depositSpecification: '无',
  // 服务保障 5 项
  // 全部是后端 ProgramVo 的 Integer 字段，必须给数字：给字符串会掩盖
  // 「value === '1' 恒为假」这类判码缺陷（前端曾因此永远显示不出预售/选座）
  permitRefund: 1,
  relNameTicketEntrance: 1,
  permitChooseSeat: 1,
  electronicDeliveryTicket: 1,
  electronicInvoice: 1,
  refundExplain: '条件退',
  relNameTicketEntranceExplain: '实名购票，实名入场',
  chooseSeatExplain: '',
  electronicDeliveryTicketExplain: '电子票',
  electronicInvoiceExplain: '电子发票',
}

/**
 * 座位图：8 排 × 14 列
 *
 * 价格按排数分档（前 3 排 1280 / 中 3 排 680 / 后 2 排 380），
 * 已售用 `(row + col) % 7 === 0` 制造约 1/7 的空缺，行列都散开，
 * 便于验证「已售座位不可点」和「价位筛选只改透明度不过滤」。
 */
export const SEAT_MAP = {
  programId: 1001,
  place: '国家大剧院 · 音乐厅',
  showTime: '2026-12-20 19:30:00',
  showWeekTime: '星期日',
  priceList: ['380.00', '680.00', '1280.00'],
  seatVoMap: {
    '380.00': [],
    '680.00': [],
    '1280.00': [],
  },
}
for (let row = 1; row <= 8; row += 1) {
  const price = row <= 3 ? 1280 : row <= 6 ? 680 : 380
  const priceKey = price.toFixed(2)
  const ticketCategoryId = row <= 3 ? 13 : row <= 6 ? 12 : 11
  for (let colIndex = 0; colIndex < 14; colIndex += 1) {
    SEAT_MAP.seatVoMap[priceKey].push({
      id: `${row}-${colIndex + 1}`,
      rowCode: row,
      colCode: colIndex + 1,
      price,
      // 后端 SeatVo.sellStatus 是 Integer：1 未售卖 / 2 锁定 / 3 已售卖。
      // 这里必须给数字，给字符串会掩盖「1 === '1' 恒假」这类判码缺陷。
      sellStatus: (row + colIndex) % 7 === 0 ? 3 : 1,
      ticketCategoryId,
    })
  }
}

/** 订单列表：未支付 / 已支付 / 已取消三种状态各一条，用来验证按钮组合 */
export const ORDERS = [
  {
    orderNumber: 'TF20261220001',
    orderStatus: 1,
    orderPrice: '760.00',
    ticketCount: 2,
    programTitle: '演唱会精选演出 1 号',
    programPlace: '国家大剧院 · 音乐厅',
    programShowTime: '2026-12-20 19:30:00',
    programItemPicture: POSTER,
  },
  {
    orderNumber: 'TF20261220002',
    orderStatus: 3,
    orderPrice: '380.00',
    ticketCount: 1,
    programTitle: '话剧歌剧精选演出 3 号',
    programPlace: '首都剧场',
    programShowTime: '2026-12-24 19:30:00',
    programItemPicture: POSTER,
  },
  {
    orderNumber: 'TF20261220003',
    orderStatus: 2,
    orderPrice: '1280.00',
    ticketCount: 1,
    programTitle: '体育精选演出 4 号',
    programPlace: '工人体育场',
    programShowTime: '2026-12-28 15:00:00',
    programItemPicture: POSTER,
  },
  // 追加若干历史订单：前端 PAGE_SIZE 是 10，只有 3 条时「下一页」永远点不到，
  // 翻页逻辑就没法在本地验证。
  ...Array.from({ length: 9 }, (_, i) => {
    const seq = i + 4
    return {
      orderNumber: `TF202612200${String(seq).padStart(2, '0')}`,
      orderStatus: [1, 3, 2][i % 3],
      orderPrice: `${380 + i * 100}.00`,
      ticketCount: (i % 3) + 1,
      programTitle: `历史订单 ${seq} 号`,
      programPlace: '国家大剧院 · 音乐厅',
      programShowTime: `2026-11-${String(10 + i).padStart(2, '0')} 19:30:00`,
      programItemPicture: POSTER,
    }
  }),
]

export const ORDER_DETAIL = {
  orderNumber: 'TF20261220001',
  programId: 1001,
  programItemPicture: POSTER,
  programTitle: '演唱会精选演出 1 号',
  programPlace: '国家大剧院 · 音乐厅',
  programShowTime: '2026-12-20 19:30:00',
  programPermitChooseSeat: 0,
  orderStatus: 1,
  orderPrice: '760.00',
  payOrderType: 1,
  // 后端 OrderService.createOrder 里直接 setDistributionMode("电子票") /
  // setTakeTicketMode("请使用购票人身份证直接入场")，存的是中文文案不是枚举码。
  // 之前 mock 里写 '1'，详情页就原样把 "1" 渲染出来了 —— 是 mock 与后端不一致。
  distributionMode: '电子票',
  takeTicketMode: '请使用购票人身份证直接入场',
  createOrderTime: '2026-11-25 12:00:00',
  orderTicketInfoVoList: [
    {
      seatInfo: '看台 380 元',
      price: '380.00',
      quantity: 2,
      favourablePrice: '0.00',
      relPrice: '760.00',
    },
  ],
  userAndTicketUserInfoVo: {
    userInfoVo: {
      id: 9001,
      mobile: '13800000000',
      relName: '张三',
      idNumber: '110101199001011234',
    },
    ticketUserInfoVoList: [
      { id: 7001, userId: 9001, relName: '张三', idType: 1, idNumber: '110101199001011234' },
      { id: 7002, userId: 9001, relName: '李四', idType: 1, idNumber: '110101199202021234' },
    ],
  },
}

/** 当前登录用户（对应 /user/get/id） */
export const USER_INFO = {
  id: 9001,
  name: '张三',
  mobile: '13800000000',
  email: 'zhangsan@example.com',
  gender: 1,
  idNumber: '110101199001011234',
  // Integer：1 已验证 / 0 未验证。这里故意给 0 —— 后端未验证的用户在
  // 账号设置页应显示「未验证」（警告图标），而改造前 0 === '0' 恒假会误显示成已认证。
  relAuthenticationStatus: 0,
  emailStatus: 0,
}

/** 常用购票人 */
export const TICKET_USERS = [
  // idType 对齐后端 TicketUserVo 的 Integer（1 身份证），给数字才不会掩盖判码缺陷
  { id: 7001, userId: 9001, relName: '张三', idType: 1, idNumber: '110101199001011234' },
  { id: 7002, userId: 9001, relName: '李四', idType: 1, idNumber: '110101199202021234' },
]

/** 城市数据：从上面的 CITIES 派生，避免两套 city id 各写一遍后走偏 */
export const CITY = CITIES[0]
export const HOT_CITIES = CITIES.slice(0, 4)
export const OTHER_CITIES = CITIES.slice(4)

/**
 * 支付宝收银台的返回片段
 *
 * 真实支付宝返回的是一整页带自动 submit 的 HTML 表单，
 * 前端把它写进隐藏 iframe（`src/views/order/payMethod.vue` 的 submitPayFormToIframe）。
 * 这里给一段最小 HTML，验证「SPA 不被销毁」这条链路即可。
 */
export const PAY_FORM_HTML =
  '<form id="alipay_submit" action="about:blank">mock alipay form</form>'

/** 电子票列表（对应 /order/ticket/list） */
export const ORDER_TICKETS = [
  {
    ticketNo: '800001000001',
    orderNumber: 'TF20261220002',
    programId: 1001,
    seatInfo: '看台 380 元 · 7 排 3 座',
    qrCode: 'TF-QR-800001000001-MOCK',
    verifyStatus: 1,
    verifyTime: null,
    verifyBy: null,
  },
]

/** 退票申请记录（对应 /order/refund/list） */
export const REFUND_APPLIES = []
