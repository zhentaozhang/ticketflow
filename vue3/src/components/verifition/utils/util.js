/**
 * 计算验证码图片与滑动条的实际像素尺寸。
 *
 * 改造前签名是 `resetSize(vm)`，内部读 `vm.$el.parentNode.offsetWidth`，
 * 百分比兜底却写成 `window.offsetWidth` / `window.offsetHeight` —— window 上
 * 根本没有这两个属性，取到的是 undefined。现在改为显式传参，兜底用 innerWidth/innerHeight。
 *
 * @param {object} options
 * @param {{width: string, height: string}} options.imgSize 图片尺寸，支持 px / %
 * @param {{width: string, height: string}} options.barSize 滑动条尺寸，支持 px / %
 * @param {HTMLElement | null} options.el 组件根节点
 */
export function resetSize({ imgSize, barSize, el }) {
  const parent = el?.parentNode ?? el
  const parentWidth = parent?.offsetWidth || window.innerWidth
  const parentHeight = parent?.offsetHeight || window.innerHeight
  /* 弹窗自身可能因固定 imgSize 而比视口宽，宽度上限取「父容器」与「视口 - 边距」的较小值 */
  const maxWidth = Math.min(parentWidth, window.innerWidth - 48)

  const toPx = (value, base) =>
    String(value).includes('%') ? `${(parseInt(value, 10) / 100) * base}px` : value

  /** 宽度不允许超过父容器：注册页传 400px，在 390 宽手机上会溢出弹窗 */
  const toWidth = (value, base) => {
    const px = String(value).includes('%')
      ? (parseInt(value, 10) / 100) * base
      : parseInt(value, 10)
    return `${Math.min(px, base)}px`
  }

  return {
    imgWidth: toWidth(imgSize.width, maxWidth),
    imgHeight: toPx(imgSize.height, parentHeight),
    barWidth: toWidth(barSize.width, maxWidth),
    barHeight: toPx(barSize.height, parentHeight),
  }
}