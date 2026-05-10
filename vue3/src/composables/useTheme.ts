import { ref } from 'vue'

const THEME_KEY = 'tf_theme'
type ThemeName = 'dark' | 'light'

/**
 * 一个页面里可能有多处需要读/写主题（顶栏按钮、将来的设置页）。
 * 用模块级单例保存 isDark，避免每次调用都新建 state、各自与 localStorage 脱节。
 */
const isDark = ref(false)
let initialized = false

function applyTheme(theme: ThemeName): void {
  isDark.value = theme === 'dark'
  document.documentElement.setAttribute('data-theme', theme)
}

/**
 * 主题切换。
 *
 * initTheme 必须在应用启动时跑一次、且 isDark 不能是某个组件的局部状态：
 * 不渲染 Header 的页面（BlankLayout 下的登录/注册/404）也要应用已保存的
 * 暗色偏好，否则这些页面会在切换主题后仍用旧配色。
 */
export function useTheme() {
  function initTheme(): void {
    if (initialized) return
    initialized = true

    const saved = localStorage.getItem(THEME_KEY)
    if (saved === 'dark' || saved === 'light') {
      applyTheme(saved)
      return
    }
    // 没有显式选择过就跟随系统
    const prefersDark = window.matchMedia('(prefers-color-scheme: dark)').matches
    applyTheme(prefersDark ? 'dark' : 'light')
  }

  function toggleTheme(): void {
    const next: ThemeName = isDark.value ? 'light' : 'dark'
    applyTheme(next)
    localStorage.setItem(THEME_KEY, next)
  }

  return { isDark, initTheme, toggleTheme }
}
