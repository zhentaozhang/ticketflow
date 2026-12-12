import axios, {
  type AxiosRequestConfig,
  type AxiosResponse,
  type InternalAxiosRequestConfig,
} from 'axios'
import router from '@/router'
import { useAuthStore } from '@/store/modules/auth'
import { toast } from '@/utils/toast'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import { CHANNEL_CODE } from '@/config/flags'
import { isSuccessCode } from '@/utils/response'

/**
 * 会话失效判定
 *
 * 后端错误码是 `MMCCNN` 六位结构码：模块 2 位 + 类别 2 位 + 序号 2 位。
 * 类别位 `04` 表示「身份/会话问题」，因此可以**按位算**而不用硬编码具体码值——
 * 历史上这里写的是 `[10055, 516, 1001]` 三个字面量（分别来自 5xx / 4xx / 1xxx 三个段的旧编码），
 * 后端每加一种会话错误前端就要同步改一次，漏改就只弹普通业务报错、用户不知道该重新登录。
 *
 * 归属 `04` 的现有码（供参考，新增无需改本文件）：
 *   120401 TOKEN_EXPIRE          JWT 过期/无效
 *   120402 USER_NOT_LOGIN        requireUserId() 拿不到网关注入的身份
 *   100402 LOGIN_USER_NOT_EXIST  TokenService 查不到登录态
 *   200401 NAME_PASSWORD_ERROR   账号密码错误
 *   200402~200404                验证码相关
 */
const AUTH_CATEGORY = 4

/** 从码值取出类别位；非法码返回 -1（按普通业务错误处理） */
function categoryOf(code: number | string | null | undefined): number {
  if (code === null || code === undefined) return -1
  const numeric = Number(code)
  if (!Number.isFinite(numeric) || numeric === 0) return -1
  return Math.floor(numeric / 100) % 100
}

/** 是否为会话失效（需要跳登录） */
export function isSessionInvalidCode(code: number | string | null | undefined): boolean {
  return categoryOf(code) === AUTH_CATEGORY
}

axios.defaults.headers['Content-Type'] = 'application/json;charset=utf-8'

export let isRelogin = { show: false }

/**
 * 相同错误提示的去重窗口
 *
 * 首页会并发发出「分类」和「地区」两个请求，后端不可用时两个请求同时失败，
 * 用户看到的是两条一模一样的红色提示上下叠在一起。业务报错同理：
 * 一个页面里 3 个区块各自拉数据失败时，弹 3 次没有任何额外信息量。
 * 这里按文案做 2 秒静默窗口，只保留第一条。
 */
const MESSAGE_DEDUPE_MS = 2000
let lastMessage = ''
let lastMessageAt = 0

function notifyError(message: string): void {
  const now = Date.now()
  if (message === lastMessage && now - lastMessageAt < MESSAGE_DEDUPE_MS) {
    return
  }
  lastMessage = message
  lastMessageAt = now
  toast.error(message)
}

/**
 * 后端统一响应包装（ApiResponse.java 的 JSON 形态）
 *
 * 泛型默认 unknown 而不是 any：调用方必须显式给出 data 的类型
 * （`request<LoginResultVo>(...)`），拿不到类型时会立刻在编译期暴露，
 * 而不是一路 any 直到运行时才崩。
 */
interface ApiEnvelope<T = unknown> {
  code?: number | string
  data?: T
  message?: string
  /** 验证码接口用 repCode/repMsg，不走 ApiResponse 包装 */
  repCode?: string
  repMsg?: string
}

/** 校验失败时后端把明细放在 data 数组里，每项形如 { message } */
interface FieldError {
  message?: string
}

const instance = axios.create({
  baseURL: import.meta.env.VITE_APP_BASE_API as string,
  timeout: 10000,
})

type RequestInstance = {
  <T = unknown>(config: AxiosRequestConfig): Promise<ApiEnvelope<T>>
}

instance.interceptors.request.use(
  (config: InternalAxiosRequestConfig) => {
    // 注入渠道编码（PC 端 '0001'），网关与下游微服务都依赖它做渠道上下文与限流分桶
    //
    // InternalAxiosRequestConfig 的 headers 是 AxiosHeaders 实例（带 set/get 方法），
    // 直接 Object.assign 一个新对象会丢掉原型上的方法，所以用 set()，
    // 既保留类型也不需要 as any。
    config.headers.set('code', CHANNEL_CODE)

    // token 只从 store 读，与路由守卫保持同一判据
    const token = useAuthStore().token
    if (token) {
      config.headers.set('token', token)
    }
    return config
  },
  (error) => Promise.reject(error),
)

// 拦截器签名由 axios 定义为「必须返回 AxiosResponse」，但这里刻意返回业务响应体：
// 调用方拿到的是 resData 而不是 AxiosResponse。把返回值断言成 AxiosResponse
// 只发生在这一处边界上（下面的 request 再把它收窄回 ApiEnvelope），
// 而不是每个调用点各自 as any。
instance.interceptors.response.use(
  (response): AxiosResponse | Promise<AxiosResponse> => {
    const resData = response.data as ApiEnvelope
    if (!resData) {
      return resData as unknown as AxiosResponse
    }

    // 验证码接口不走 ApiResponse 包装，用 repCode/repMsg 表示结果
    if (resData.repCode !== undefined) {
      if (resData.repCode !== '0000') {
        notifyError(resData.repMsg || '验证码校验未通过')
      }
      return resData as unknown as AxiosResponse
    }

    const code = resData.code
    // 未登录 / 会话失效：按错误码的类别位判断（04 = 身份问题），见文件头 isSessionInvalidCode。
    // 不再枚举具体码值——后端新增一种会话类错误时前端无需同步修改。
    if (isSessionInvalidCode(code)) {
      if (!isRelogin.show) {
        isRelogin.show = true
        ElMessageBox.confirm(
          '登录状态已过期，您可以继续留在该页面，或者重新登录',
          '系统提示',
          { confirmButtonText: '重新登录', cancelButtonText: '取消', type: 'warning' },
        )
          .then(() => {
            isRelogin.show = false
            return useAuthStore().logOut()
          })
          .then(() => {
            // 用 router 跳转而不是 location.href：整页刷新会丢掉当前页面状态，
            // 也让「取消后继续操作」这类分支完全没有回旋余地。
            router.replace({ name: 'Login' })
          })
          .catch(() => {
            isRelogin.show = false
          })
      }
      return Promise.reject<AxiosResponse>(new Error('无效的会话，或者会话已过期，请重新登录。'))
    }

    // 业务报错统一提示，避免调用方漏处理导致静默失败
    if (!isSuccessCode(code)) {
      const firstFieldError = Array.isArray(resData.data)
        ? (resData.data[0] as FieldError | undefined)
        : undefined
      const errMsg = resData.message || firstFieldError?.message || '服务处理失败'
      notifyError(errMsg)
    }

    return resData as unknown as AxiosResponse
  },
  (error) => {
    /**
     * 把 axios 的英文错误翻译成对用户有意义的中文提示
     *
     * 常见状态码都要有映射，不能只留 403 / 404 / 超时三条：其余情况直接把
     * axios 的 `Request failed with status code 500` 原样弹给用户 —— 用户既看不懂，
     * 也分不清是「后端挂了」「参数错了」还是「自己网络断了」。
     */
    const status = error.response?.status
    let msg = '网络连接异常，请稍后重试'
    if (status === 403) {
      msg = '接口拒绝访问（403），请重新登录后再试'
    } else if (status === 404) {
      msg = '请求的接口未找到（404），请确认版本是否匹配'
    } else if (status === 500) {
      // 本地开发时 Vite 代理连不上后端也会返回 500，这里把两种情况都提示到
      msg = '服务端异常（500），请确认网关与后端服务已启动'
    } else if (status === 502 || status === 503 || status === 504) {
      msg = '后端服务暂不可用，请稍后重试'
    } else if (error.code === 'ECONNABORTED' || error.message?.includes('timeout')) {
      msg = '网络请求超时，请检查后端网关是否启动'
    } else if (error.code === 'ERR_NETWORK' || error.message === 'Network Error') {
      // 后端进程没起来时 axios 拿到的是浏览器层的网络错误，没有 response
      msg = '无法连接后端服务，请确认网关已启动'
    }
    notifyError(msg)
    return Promise.reject(error)
  },
)

/**
 * 响应拦截器已经把 AxiosResponse 拆成了业务响应体（resData），
 * 但 axios 的类型声明仍认为返回 AxiosResponse —— 直接用会让每个调用点
 * 都报 "Property 'code' does not exist on type 'AxiosResponse'"。
 * 这里把对外签名收窄成拦截器实际返回的类型。
 */
const request = instance as unknown as RequestInstance

export default request
export type { ApiEnvelope }