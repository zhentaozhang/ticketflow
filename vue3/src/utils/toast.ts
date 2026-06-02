import { ElMessage, type MessageHandler } from 'element-plus/es/components/message/index'

const DEFAULT_OFFSET = 76
const DEFAULT_DURATION = 3000

/**
 * 统一轻提示出口
 *
 * - offset: 76 避开 64px Sticky 顶栏，防止报错气泡直接压在导航与主题按钮上
 * - grouping: true 合并短时间内的相同提示，避免并发请求失败时满屏叠罗汉
 */
function show(
  type: 'success' | 'warning' | 'error' | 'info',
  message: string,
  duration = DEFAULT_DURATION,
): MessageHandler {
  return ElMessage({
    type,
    message,
    offset: DEFAULT_OFFSET,
    duration,
    grouping: true,
    customClass: 'tf-toast',
  })
}

export const toast = {
  success: (message: string, duration?: number) => show('success', message, duration),
  warning: (message: string, duration?: number) => show('warning', message, duration),
  error: (message: string, duration?: number) => show('error', message, duration),
  info: (message: string, duration?: number) => show('info', message, duration),
}
