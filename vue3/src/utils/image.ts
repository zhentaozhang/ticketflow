/**
 * 图片兜底工具
 *
 * `@error` 里直接改 `target.src` 有死循环风险：监听器不解除，兜底图本身
 * 也加载失败时会再次触发 error、再次赋值。这里用 dataset 标记确保只替换一次。
 */

/** 兜底色（1×1 透明 SVG），避免兜底图再次 404 */
const TRANSPARENT_PIXEL =
  'data:image/svg+xml;charset=utf-8,' +
  encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" width="16" height="9"><rect width="16" height="9" fill="#E2E8F0"/></svg>',
  )

/**
 * 给 <img> 的 @error 用：把失败图片换成兜底图，且只换一次。
 *
 * @param event 原生 error 事件
 * @param fallback 兜底图地址，默认一张纯色占位图
 */
export function onImageError(event: Event, fallback: string = TRANSPARENT_PIXEL): void {
  const target = event.target as HTMLImageElement | null
  if (!target) return
  if (target.dataset.fallbackApplied === '1') return
  target.dataset.fallbackApplied = '1'
  target.src = fallback
}
