/**
 * 接口层类型
 *
 * 按后端 DTO 定义补上真实字段，api 函数用泛型把它们接起来。
 * 不要让 api 函数退化成无参无返回类型、视图里统一 `(response: any)` ——
 * 那样后端字段一改名，前端要等运行时白屏才发现。
 *
 * `getOrderDetailApi<OrderDetailVo>({ orderNumber })` 就能拿到有类型的 data。
 * 字段名全部对照 `ticketflow-server-client/**` 的 vo/dto 与前端现有模板取值，
 * 不确定是否一定下发的字段一律标可选，避免把「后端没传」误判成类型错误。
 */

/** 统一响应包装：网关与业务服务都按 code/message/data 返回 */
export interface ApiResponse<T = unknown> {
  code: number | string;
  data: T;
  message?: string;
  reason?: string;
  category?: string;
}

/** 列表分页响应（program/page、program/search 等） */
export interface PageResult<T> {
  list: T[];
  totalSize: number | string;
  /** 后端 PageVo 的响应字段是 pageNum（请求 DTO 才叫 pageNumber） */
  pageNum?: number | string;
  pageSize?: number | string;
}

/* ────────────────────────── 基础数据 ────────────────────────── */

export interface AreaItem {
  id: number | string;
  name: string;
  parentId?: number | string;
  type?: number | string;
  municipality?: number | string;
}

/* ────────────────────────── 节目 ────────────────────────── */

export interface ProgramItem {
  id: number | string;
  title: string;
  actor?: string;
  place?: string;
  itemPicture?: string;
  areaId?: number | string;
  areaName?: string;
  programCategoryId?: number | string;
  parentProgramCategoryId?: number | string;
  showTime?: string;
  showDayTime?: string;
  showWeekTime?: string;
  minPrice?: string | number;
  maxPrice?: string | number;
}

/** 一级/二级分类 */
export interface ProgramCategoryItem {
  id: number | string;
  parentId?: number | string;
  name: string;
  type: number | string;
}

/** 首页每个分类下的节目分组 */
export interface ProgramHomeCategory {
  categoryId: number | string;
  categoryName: string;
  programListVoList: ProgramItem[];
}

/** 票档（详情页可选项，选定后作为下单的 ticketCategoryId） */
export interface TicketCategoryVo {
  id: number | string;
  price: string | number;
  /** 票档名称，部分接口用 ticketCategoryName */
  ticketCategoryName?: string;
  /** 票档展示文案（详情页 chip 上直接显示这个，如「看台 380 元」） */
  introduce?: string;
}

/** 节目详情：字段与 contentDetail 模板的取值一一对应 */
export interface ProgramDetailVo {
  /**
   * id / title 标为可选：详情接口返回前，页面用空对象占位渲染骨架屏，
   * 若标成必填，`ref<ProgramDetailVo>({})` 在每个读取点都要非空断言。
   */
  id?: number | string;
  title?: string;
  actor?: string;
  place?: string;
  areaName?: string;
  /** 所属城市 id：推荐位按「同城」筛选要用 */
  areaId?: number | string;
  /** 所属一级分类 id：推荐位按「同类节目」筛选要用 */
  parentProgramCategoryId?: number | string;
  itemPicture?: string;
  detail?: string;
  showTime?: string;
  showWeekTime?: string;
  importantNotice?: string;
  preSell?: string | number;
  preSellInstruction?: string;
  ticketCategoryVoList?: TicketCategoryVo[];

  /** 购票须知（字段名与后端 ProgramVo 保持一致） */
  refundTicketRule?: string;
  entryRule?: string;
  childPurchase?: string;
  invoiceSpecification?: string;
  realTicketPurchaseRule?: string;
  abnormalOrderDescription?: string;

  /** 观演须知（6 项） */
  performanceDuration?: string;
  entryTime?: string;
  mainActor?: string;
  minPerformanceDuration?: string;
  prohibitedItem?: string;
  depositSpecification?: string;

  /** 服务保障标识：0/1/其他 各有不同文案，undefined 表示后端未配置 */
  permitRefund?: string | number;
  relNameTicketEntrance?: string | number;
  permitChooseSeat?: string | number;
  electronicDeliveryTicket?: string | number;
  electronicInvoice?: string | number;

  /** 每笔订单最多购买数量（后端 ProgramVo.perOrderLimitPurchaseCount） */
  perOrderLimitPurchaseCount?: number;

  /** 上面五个标识各自对应的说明文案（后端 ProgramVo 里同名 + Explain 后缀） */
  refundExplain?: string;
  relNameTicketEntranceExplain?: string;
  chooseSeatExplain?: string;
  electronicDeliveryTicketExplain?: string;
  electronicInvoiceExplain?: string;
}

/* ────────────────────────── 座位 ────────────────────────── */

export interface SeatInfo {
  id: string | number;
  rowCode: string | number;
  colCode: string | number;
  price: string | number;
  /**
   * 售卖状态：1 未售卖 / 2 锁定 / 3 已售卖（SellStatus）
   *
   * 后端字段是 Integer，JSON 里是数字；声明成 string | number 是为了兼容
   * 历史字符串响应（mock 一度也给字符串），比较必须走 codeEquals 归一化。
   */
  sellStatus: string | number;
  ticketCategoryId?: string | number;
}

export interface SeatMapVo {
  programId?: string | number;
  place?: string;
  showTime?: string;
  showWeekTime?: string;
  priceList?: Array<string | number>;
  /** key 为排号，value 为该排座位列表 */
  seatVoMap?: Record<string, SeatInfo[]>;
  /** 座位图版本（服务端每次座位状态变更自增），回传用于条件请求 */
  seatVersion?: string;
  /** 版本未变：服务端没有返回座位体，客户端应沿用本地那份 */
  notModified?: boolean;
}

/* ────────────────────────── 订单 ────────────────────────── */

/** 订单列表项（orderManagement 列表的取值） */
export interface OrderListItemVo {
  orderNumber: string;
  orderStatus: number;
  orderPrice: string | number;
  ticketCount: number;
  programTitle: string;
  programPlace?: string;
  programShowTime?: string;
  programItemPicture?: string;
}

/** 单个座位/票档明细：订单详情表格每列都遍历它 */
export interface OrderTicketInfoVo {
  seatInfo?: string;
  price?: string | number;
  quantity?: number;
  relPrice?: string | number;
}

/** 订单详情 */
export interface OrderDetailVo {
  orderNumber: string | number;
  programId?: string | number;
  programItemPicture?: string;
  programTitle?: string;
  programPlace?: string;
  programShowTime?: string;
  programPermitChooseSeat?: number;
  orderStatus: number;
  orderPrice: string | number;
  payOrderType?: number;
  distributionMode?: string;
  takeTicketMode?: string;
  createOrderTime?: string;
  cancelOrderTime?: string;
  payOrderTime?: string;
  orderTicketInfoVoList?: OrderTicketInfoVo[];
  userAndTicketUserInfoVo?: UserAndTicketUserInfoVo;
}

/** 订单详情里内嵌的购票人（对照后端 TicketUserInfoVo） */
export interface OrderTicketUserInfoVo {
  id?: number | string;
  userId?: number | string;
  relName?: string;
  idType?: number | string;
  idNumber?: string;
}

/** 订单详情里的用户与购票人集合（对照后端 UserAndTicketUserInfoVo） */
export interface UserAndTicketUserInfoVo {
  userInfoVo?: { name?: string; mobile?: string };
  ticketUserInfoVoList?: OrderTicketUserInfoVo[];
}

/** 支付状态轮询响应（OrderPayCheckVo） */
export interface OrderPayCheckVo {
  id?: string | number;
  programId?: string | number;
  userId?: string | number;
  orderPrice?: string | number;
  payOrderType?: string | number;
  /** 3 表示已支付，其余见 utils/index 的 ORDER_STATUS_TEXT */
  orderStatus?: number;
  createOrderTime?: string;
  cancelOrderTime?: string;
  payOrderTime?: string;
  refundOrderTime?: string;
}

/** 电子票视图（对应后端 TicketVo） */
export interface TicketVo {
  ticketNo: string | number;
  orderNumber: string | number;
  programId?: string | number;
  seatInfo?: string;
  qrCode?: string;
  /** 1 未核销 2 已核销 3 已作废 */
  verifyStatus: number;
  verifyTime?: string;
  verifyBy?: string;
}

/** 退票申请单视图（对应后端 RefundApplyVo） */
export interface RefundApplyVo {
  applyNo: string | number;
  orderNumber: string | number;
  programId?: string | number;
  refundAmount?: string | number;
  /** 1 待审核 2 退款中 3 已退款 4 已拒绝 5 退款失败 */
  applyStatus: number;
  reason?: string;
  auditRemark?: string;
  auditTime?: string;
  refundTime?: string;
  createTime?: string;
}

/* ────────────────────────── 用户 ────────────────────────── */

export interface LoginResultVo {
  userId: string | number;
  token: string;
}

/** 个人信息（personInfo 页表单 + accountSettings 的状态位） */
export interface UserInfoVo {
  id?: string | number;
  name?: string;
  relName?: string;
  gender?: string | number;
  idNumber?: string;
  idType?: string | number;
  mobile?: string;
  email?: string;
  /** 实名认证状态：0 未认证 / 1 已认证（后端 Integer） */
  relAuthenticationStatus?: number | string;
  /** 邮箱绑定状态：0 未绑定 / 1 已绑定（后端 Integer） */
  emailStatus?: number | string;
}

/** 常用观演人 */
export interface TicketUserVo {
  id: string | number;
  relName: string;
  idType: number | string;
  idNumber: string;
  userId?: string | number;
}
