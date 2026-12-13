/**
 * 本地联调用的 mock 网关
 *
 * 起因：这套系统的网关依赖 Nacos 做服务发现、依赖 `JASYPT_ENCRYPTOR_PASSWORD`
 * 解配置密文，本地想「只调前端」得先把 8 个微服务 + MySQL + Redis + Kafka 全拉起来。
 * 实际上前端只关心「接口形状」——字段名、类型、状态码语义。所以这里按
 * 真实 VO 造一份固定数据，用一个 Node 原生 http 服务伪装成网关，
 * 让前端可以在没有后端的情况下跑完整个购票流程。
 *
 * 用法：
 *   pnpm mock                 # 监听 127.0.0.1:6085，与 .env 的 VITE_APP_URL 默认值一致
 *   pnpm mock --port 7085     # 端口被占用时换一个，同时改 .env 的 VITE_APP_URL
 *
 * 它实现的是「网关视角」：Vite 把 `/api/xxx` 去掉 `/api` 前缀转发到 6085，
 * 所以这里的路由键都是 `/ticketflow/...`，与真实网关一致。
 *
 * 刻意不做的事：
 * - 不做鉴权校验。真实网关会剥掉客户端伪造的 userId 头，再从 token 解出身份；
 *   mock 里 token 只要能拿到就一律认作 9001 号用户，方便反复登录/退出。
 * - 不做分页、排序、筛选的真实逻辑。分类页的 4 个 tab 拿到的都是同一份
 *   `ALL_PROGRAMS`，翻页也是同一份。要看分页/排序效果的视觉表现足够了。
 * - 不校验签名。阶段 2 已经把前端 RSA 签名删掉（私钥进 bundle 等于公开），
 *   现在是网关侧验签，mock 不做这一步。
 *
 * ── 数据在哪 ──
 * 全部集中在 ./fixtures.mjs，分组的对应关系：
 *   CATEGORIES / CHILD_CATEGORIES → category/selectByType、selectByParentProgramCategoryId
 *   HOME_GROUPS                   → program/home/list（首页 4 分区 × 5 条）
 *   ALL_PROGRAMS                  → program/page、program/search（50 条，翻页/搜索基于它）
 *   PROGRAM_DETAIL                → program/detail（HTML 详情 + 须知 7+6 项 + 服务保障 5 项）
 *   SEAT_MAP                      → seat/relate/info（8 排 × 14 列、三档价位、约 1/7 已售）
 *   ORDERS / ORDER_DETAIL         → order/select/list、order/get（未支付/已支付/已取消）
 *   USER_INFO / TICKET_USERS      → user/get/id、ticket/user/list
 *   CITY / HOT_CITIES / OTHER_CITIES → basedata/area/*
 *
 * ── 数据是内存态 ──
 * 取消订单、删除观演人都返回 true 但不真改数组，刷新即回初始状态。
 * 要改数据就改 fixtures.mjs 再重启。
 *
 * ── 加接口的三步 ──
 * 1. 在 fixtures.mjs 里加数据（或直接在下面的 handler 里生成）
 * 2. 在 routes 里加一行
 * 3. 未实现的接口日志会打 `MISS POST /xxx` 并返回 code 404，
 *    前端走错误分支而不是白屏 —— 漏了必然看得见
 */
import http from 'node:http'
import {
  ALL_PROGRAMS,
  CATEGORIES,
  CHILD_CATEGORIES,
  CITY,
  HOME_GROUPS,
  HOT_CITIES,
  ORDER_DETAIL,
  ORDER_TICKETS,
  ORDERS,
  OTHER_CITIES,
  PAY_FORM_HTML,
  PROGRAM_DETAIL,
  REFUND_APPLIES,
  SEAT_MAP,
  TICKET_USERS,
  USER_INFO,
} from './fixtures.mjs'

const DEFAULT_PORT = 6085
const HOST = '127.0.0.1'

/** 已「支付」的订单号。第一次调 pay/check 返回未支付，之后返回已支付 —— 用来验证前端轮询确实在等 */
let paidOrderNumber = null

/**
 * 路由表
 *
 * 键是去掉 `/api` 前缀后的真实路径，值是「拿到请求体后的返回值」。
 * 返回 `undefined` 表示「成功但没有数据」，会被包装成 `data: null`。
 */
const routes = {
  /* ── 基础数据 ── */
  '/ticketflow/basedata/area/current': () => CITY,
  '/ticketflow/basedata/area/hot': () => HOT_CITIES,
  '/ticketflow/basedata/area/selectCityData': () => OTHER_CITIES,

  /* ── 节目 ── */
  '/ticketflow/program/program/category/selectByType': () => CATEGORIES,
  '/ticketflow/program/program/category/selectByParentProgramCategoryId': (body) => {
    // 按父分类过滤：原来无论传哪个 parentId 都返回「演唱会」的三条子类，
    // 点「体育」也冒出「流行演唱会 / 摇滚现场 / 民谣专场」，纯属误导。
    // 只有 parentId=1 的「演唱会」真有子类，其余分类返回空数组。
    const parentId = Number(body?.parentProgramCategoryId)
    return parentId ? CHILD_CATEGORIES.filter((item) => Number(item.parentId) === parentId) : []
  },
  '/ticketflow/program/program/home/list': () => HOME_GROUPS,
  '/ticketflow/program/program/page': (body) => {
    /**
     * 按 areaId / parentProgramCategoryId / programCategoryId 过滤
     *
     * 原来直接 slice 整个 ALL_PROGRAMS，不看任何筛选参数 —— 于是「点广州」
     * 「点体育」列表标题都不变，看起来像筛选没生效，实际是 mock 没实现。
     * areaId 为 null 表示「全国」，此时不做城市过滤（与后端一致）。
     */
    const areaId = body?.areaId === null || body?.areaId === undefined ? null : Number(body.areaId)
    const parentId = Number(body?.parentProgramCategoryId) || 0
    const childId = Number(body?.programCategoryId) || 0
    const filtered = ALL_PROGRAMS.filter((item) => {
      if (areaId !== null && Number(item.areaId) !== areaId) return false
      if (parentId && Number(item.parentProgramCategoryId) !== parentId) return false
      if (childId && Number(item.programCategoryId) !== childId) return false
      return true
    })
    const pageSize = Math.min(Math.max(Number(body?.pageSize ?? 10) || 10, 1), 50)
    const pageNumber = Math.max(Number(body?.pageNumber ?? 1) || 1, 1)
    const start = (pageNumber - 1) * pageSize
    return { list: filtered.slice(start, start + pageSize), totalSize: filtered.length }
  },
  '/ticketflow/program/program/search': (body) => {
    // 字段名对齐后端 ProgramSearchDto.content（ProgramSearchDto extends
    // ProgramPageListDto，唯一新增字段就是 content）。这里原来读的是
    // body.keyword，前端按契约传 content，于是关键词恒为空 —— mock 永远返回
    // 全部 50 条，搜索功能在本地看起来「能搜但结果不对」。
    const content = String(body?.content ?? '').trim()
    const hit = content ? ALL_PROGRAMS.filter((item) => item.title.includes(content)) : ALL_PROGRAMS
    const pageSize = Math.min(Math.max(Number(body?.pageSize ?? 10) || 10, 1), 50)
    const pageNumber = Math.max(Number(body?.pageNumber ?? 1) || 1, 1)
    const start = (pageNumber - 1) * pageSize
    return { list: hit.slice(start, start + pageSize), totalSize: hit.length }
  },
  '/ticketflow/program/program/detail': () => PROGRAM_DETAIL,
  '/ticketflow/program/program/recommend/list': (body) => {
    // 按「同类」过滤，模拟真实推荐的关联性；同城过滤在 mock 里不必精确
    const categoryId = Number(body?.parentProgramCategoryId)
    const pool = categoryId
      ? ALL_PROGRAMS.filter((item) => Number(item.parentProgramCategoryId) === categoryId)
      : ALL_PROGRAMS
    return (pool.length ? pool : ALL_PROGRAMS).slice(0, 6)
  },

  /* ── 座位 ── */
  '/ticketflow/program/seat/relate/info': () => SEAT_MAP,

  /* ── 用户 ── */
  '/ticketflow/user/user/login': () => ({ userId: 9001, token: 'mock-token-abc' }),
  '/ticketflow/user/user/logout': () => undefined,
  '/ticketflow/user/user/captcha/check/need': () => ({ verifyCaptcha: false, captchaId: 1 }),
  '/ticketflow/user/user/register': () => true,
  '/ticketflow/user/user/get/id': () => USER_INFO,
  '/ticketflow/user/user/update': () => true,
  '/ticketflow/user/user/update/password': () => true,
  '/ticketflow/user/user/update/email': () => true,
  '/ticketflow/user/user/update/mobile': () => true,
  '/ticketflow/user/user/authentication': () => true,

  /* ── 观演人 ── */
  '/ticketflow/user/ticket/user/list': () => TICKET_USERS,
  '/ticketflow/user/ticket/user/add': () => true,
  '/ticketflow/user/ticket/user/delete': () => true,

  /* ── 订单 ── */
  '/ticketflow/program/program/order/create/v2': (body) => {
    // V2 是异步下单：立即返回订单号，出票结果要靠 get/cache 轮询
    paidOrderNumber = null
    return String(body?.orderNumber ?? 'TF20261220001')
  },
  '/ticketflow/order/order/get/cache': () => 'TF20261220001',
  // 后端 OrderController.selectList 返回 ApiResponse<List<OrderListVo>>，
  // data 直接就是数组（不是分页对象）。这里按 page/size 切片模拟强制分页。
  '/ticketflow/order/order/select/list': (body) => {
    const userId = String(body?.userId ?? '')
    if (!userId) return []
    const page = Math.max(Number(body?.page ?? 1) || 1, 1)
    const size = Math.min(Math.max(Number(body?.size ?? 20) || 20, 1), 50)
    const start = (page - 1) * size
    return ORDERS.slice(start, start + size)
  },
  '/ticketflow/order/order/get': () => ORDER_DETAIL,
  '/ticketflow/order/order/cancel': () => true,
  '/ticketflow/order/order/pay': () => PAY_FORM_HTML,
  '/ticketflow/order/order/pay/check': () => {
    // 后端 OrderPayCheckVo 只有 orderNumber + orderStatus，
    // 前端判 orderStatus === 3（PAY）表示支付成功。
    // 这里第一次调用返回「待支付」，让前端至少轮询一轮，
    // 之后返回「已支付」，验证「轮询 → 自动跳成功页」确实在跑。
    const passed = paidOrderNumber !== null
    paidOrderNumber = 'TF20261220001'
    return { orderNumber: 'TF20261220001', orderStatus: passed ? 3 : 1 }
  },
  '/ticketflow/order/order/ticket/list': (body) => {
    const orderNumber = String(body?.orderNumber ?? '')
    return ORDER_TICKETS.map((item) => ({
      ...item,
      orderNumber: orderNumber || item.orderNumber,
    }))
  },
  '/ticketflow/order/order/refund/apply': (body) => {
    const record = {
      applyNo: String(Date.now()),
      orderNumber: String(body?.orderNumber ?? ORDER_DETAIL.orderNumber),
      programId: ORDER_DETAIL.programId,
      refundAmount: ORDER_DETAIL.orderPrice,
      applyStatus: 1,
      reason: String(body?.reason ?? ''),
      auditRemark: '',
      auditTime: null,
      refundTime: null,
      createTime: new Date().toISOString().slice(0, 19).replace('T', ' '),
    }
    REFUND_APPLIES.unshift(record)
    return record
  },
  '/ticketflow/order/order/refund/list': () => REFUND_APPLIES,
}

/** 统一响应包装，与 ApiResponse.java 的 JSON 形态一致：{ code, message, data } */
function envelope(code, message, data) {
  return JSON.stringify({ code, message, data: data ?? null })
}

function readBody(req) {
  return new Promise((resolve) => {
    const chunks = []
    req.on('data', (chunk) => chunks.push(chunk))
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8')
      if (!raw) {
        resolve({})
        return
      }
      try {
        resolve(JSON.parse(raw))
      } catch {
        // 非 JSON 请求体（比如支付回调的 form）不解，交给 handler 自己忽略
        resolve({})
      }
    })
  })
}

const server = http.createServer(async (req, res) => {
  const { pathname } = new URL(req.url, `http://${HOST}`)
  res.setHeader('Content-Type', 'application/json;charset=utf-8')
  res.setHeader('Access-Control-Allow-Origin', '*')
  res.setHeader('Access-Control-Allow-Headers', '*')
  res.setHeader('Access-Control-Allow-Methods', 'GET,POST,OPTIONS')

  if (req.method === 'OPTIONS') {
    res.statusCode = 204
    res.end()
    return
  }

  const handler = routes[pathname]
  if (!handler) {
    // 前端新增了接口但 mock 没跟上时，日志里能立刻看到缺哪条，
    // 同时返回业务错误（code != 0）让页面进入错误分支而不是白屏。
    console.log(`MISS ${req.method} ${pathname}`)
    res.statusCode = 200
    res.end(envelope(404, `mock 未实现该接口: ${pathname}`, null))
    return
  }

  const body = await readBody(req)
  const data = await handler(body)
  console.log(`HIT  ${req.method} ${pathname}`)
  res.statusCode = 200
  res.end(envelope(0, 'success', data))
})

const portArgIndex = process.argv.indexOf('--port')
const port = portArgIndex > -1 ? Number(process.argv[portArgIndex + 1]) : DEFAULT_PORT

server.listen(port, HOST, () => {
  console.log(`mock gateway listening on http://${HOST}:${port}`)
  console.log('把 .env 的 VITE_APP_URL 指到这个地址即可（默认已是 6085）')
})
