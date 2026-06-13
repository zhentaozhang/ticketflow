/**
 * 帮助中心静态内容
 *
 * 帮助文案与渲染逻辑解耦：FAQ 的检索是纯前端过滤，数据本身不依赖组件状态，
 * 放在这里让页面只负责展示。
 * 内容型常量统一收到这里，页面只负责展示。
 */

interface FaqItem {
  q: string
  a: string
}

interface GuideStep {
  title: string
  desc: string
}

/** 常见问题：本地过滤，不走接口 */
export const FAQS: FaqItem[] = [
  {
    q: '订票成功后，什么时候可以拿到门票？',
    a: '对于电子票，支付成功后即可前往【个人中心 - 我的票夹】查看电子入场二维码；若为纸质票，我们将在演出开始前 3-5 天通过顺丰快递寄出。',
  },
  {
    q: '可以帮朋友购买门票吗？',
    a: '可以。购票时只需在【实名观演人】列表中勾选您朋友的信息即可。实名制演出请确保填写的证件号与入场持证人一致。',
  },
  {
    q: '支付超时怎么办？',
    a: '订单生成后请在 15 分钟内完成支付。若超时未支付，系统将自动释放锁定锁座，您可以重新挑选票档并提交订单。',
  },
  {
    q: '演出取消或延期如何退票？',
    a: '若演出延期或取消，平台会在接到主办方通知后第一时间短信通知您，并开启原路全额自动退款流程，无需您手动操作。',
  },
]

/** 购票流程四步 */
export const GUIDE_STEPS: GuideStep[] = [
  { title: '搜索挑选演出', desc: '在首页或分类搜索您喜爱的演唱会、话剧、体育赛事等节目。' },
  { title: '选择场次票档', desc: '选择合适的演出现场日期、时间及心仪的票价档位，支持自主选座。' },
  { title: '确认实名信息', desc: '选择或添加观演人身份信息，核对无误后提交订单。' },
  { title: '完成快捷支付', desc: '使用支付宝等在线支付工具完成支付，即可在票夹中生成门票。' },
]

/* ────────────────────────── 静态说明页内容 ────────────────────────── */

interface PolicySection {
  heading: string
  body: string
}

/** 退换票说明 */
export const REFUND_NOTICE =
  '鉴于票品为特殊价票券，其背后承载的文化服务具有时效性、稀缺性等特征，订购成功后原则上不支持退换。'

export const REFUND_SECTIONS: PolicySection[] = [
  {
    heading: '一、不可退票情形',
    body: '因个人原因（如行程变更、生病、误车等）无法到场观演的，演出票品不支持退票及换票。',
  },
  {
    heading: '二、不可抗力与主办方变更',
    body: '若因不可抗力（重大灾害、政策调整等）或主办方原因导致演出延期或取消，平台将自动为您办理全额退款，资金将原路退回至您的支付账户，无需手动申请。',
  },
  {
    heading: '三、退款到账时间',
    body: '退款申请通过后，资金将在 1-3 个工作日内退回您的原支付渠道。',
  },
]

export interface AboutCard {
  icon: 'theater' | 'bolt' | 'safe'
  title: string
  desc: string
}

/** 公司介绍三张卡 */
export const ABOUT_CARDS: AboutCard[] = [
  {
    icon: 'theater',
    title: '海量现场',
    desc: '覆盖演唱会、话剧歌剧、体育赛事、音乐会、二次元展览等全品类娱乐体验。',
  },
  {
    icon: 'bolt',
    title: '极速出票',
    desc: '自研高性能出票引擎，支持百万人次同时在线抢票与电子票秒级验票入场。',
  },
  {
    icon: 'safe',
    title: '100% 真票保障',
    desc: '官方直营与一级代理对接，全程防伪溯源，坚决杜绝假票风险。',
  },
]

export interface LegalDoc {
  key: string
  title: string
  /** 版本更新日期等前置段落 */
  meta: string
  intro: string
  sections: PolicySection[]
}

/** 用户协议 / 隐私政策 */
export const LEGAL_DOCS: LegalDoc[] = [
  {
    key: 'user-agreement',
    title: '用户服务协议',
    meta: '版本更新日期：2026年01月01日',
    intro:
      '欢迎使用 TicketFlow 平台！在您注册成为 TicketFlow 用户前，请务必审慎阅读、充分理解各条款内容。本协议系由您与 TicketFlow 平台就平台服务所订立的契约。',
    sections: [
      {
        heading: '一、服务内容及规范',
        body: '1.1 TicketFlow 为用户提供在线票务信息浏览、门票购买、电子票查验等服务。\n1.2 用户在订购票品时，应提供真实有效的身份信息与联系方式。',
      },
      {
        heading: '二、用户账号与安全',
        body: '2.1 您有责任妥善保管您的注册账号和密码，并对该账号下发生的所有活动承担责任。',
      },
    ],
  },
  {
    key: 'privacy-policy',
    title: '隐私政策与数据保护',
    meta: '版本更新日期：2026年01月01日',
    intro:
      'TicketFlow（以下简称“我们”）非常重视用户的隐私和个人信息保护。本隐私政策将帮助您了解我们如何收集、使用、存储及保护您的个人信息。',
    sections: [
      {
        heading: '一、我们如何收集您的信息',
        body: '1.1 当您注册账号时，我们会收集您的手机号码或邮箱地址。\n1.2 当您订购门票时，因实名制入场要求，我们需收集观演人的真实姓名与身份证件号码。',
      },
      {
        heading: '二、数据安全保障',
        body: '我们采用行业领先的数据加密传输（TLS 1.3）与落盘加密技术，严格保障您的个人信息安全。',
      },
    ],
  },
]
