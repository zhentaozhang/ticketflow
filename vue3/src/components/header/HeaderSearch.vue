<template>
  <div class="tf-header__search">
    <div class="tf-search-box" :class="{ 'tf-search-box--focused': focused }">
      <el-icon class="tf-search-box__icon"><Search /></el-icon>
      <input
        ref="inputRef"
        v-model="keyword"
        class="tf-search-box__input"
        type="search"
        placeholder="搜索演出、明星、场馆..."
        aria-label="搜索演出"
        @focus="focused = true"
        @blur="focused = false"
        @keyup.enter="submit"
      />
      <kbd class="tf-search-box__hint" aria-hidden="true">{{ shortcutLabel }}</kbd>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 顶栏搜索框。
 *
 * 搜索本身不发请求、也不走事件总线：只把关键词写进路由 query，由 AllType
 * 自己请求渲染 —— 这样刷新、分享、回退都可用，也不会出现「已在 AllType 页时
 * push 同名路由不重新挂载」。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Search } from '@element-plus/icons-vue'
import { toast } from '@/utils/toast'

const router = useRouter()
const keyword = ref('')
const focused = ref(false)
const inputRef = ref<HTMLInputElement | null>(null)

/** Mac 上显示 ⌘K，其余平台显示 Ctrl K */
const shortcutLabel = computed(() => {
  const isMac = /Mac|iPhone|iPad/.test(navigator.platform)
  return isMac ? '⌘K' : 'Ctrl K'
})

/**
 * 桌面端 ⌘K / Ctrl+K 直接聚焦搜索框。
 * 只做「聚焦 + 跳转」，不做全局命令系统，避免多一套交互要维护。
 */
function onShortcut(event: KeyboardEvent): void {
  if (event.key.toLowerCase() !== 'k' || !(event.metaKey || event.ctrlKey)) return
  event.preventDefault()
  inputRef.value?.focus()
}

onMounted(() => window.addEventListener('keydown', onShortcut))
onBeforeUnmount(() => window.removeEventListener('keydown', onShortcut))

function submit(): void {
  const trimmed = keyword.value.trim()
  if (!trimmed) {
    toast.warning('请输入要搜索的演出名称')
    return
  }
  router.push({ name: 'AllType', query: { keyword: trimmed } })
}
</script>

<style scoped lang="scss">
.tf-header__search {
  flex: 1;
  min-width: 0;
  max-width: 440px;
}

.tf-search-box {
  display: flex;
  align-items: center;
  height: 38px;
  background: var(--tf-bg);
  border: 1.5px solid transparent;
  border-radius: var(--tf-radius-full);
  padding: 0 10px 0 14px;
  transition: border-color var(--tf-duration) var(--tf-ease),
    background-color var(--tf-duration) var(--tf-ease);

  &--focused {
    background: var(--tf-surface);
    border-color: var(--tf-primary);
    box-shadow: 0 0 0 3px rgba(var(--brand-color-rgb), 0.1);
  }

  &__icon {
    font-size: 15px;
    color: var(--tf-text-muted);
    margin-right: 6px;
    flex-shrink: 0;
  }

  &__input {
    flex: 1;
    min-width: 0;
    border: none;
    background: transparent;
    font-size: 13px;
    outline: none;
    color: var(--tf-text-primary);

    &::placeholder {
      color: var(--tf-text-muted);
    }

    &::-webkit-search-cancel-button {
      -webkit-appearance: none;
      appearance: none;
    }
  }

  &__hint {
    flex-shrink: 0;
    padding: 2px 8px;
    border: 1px solid var(--tf-border);
    border-radius: var(--tf-radius-sm);
    background: var(--tf-surface);
    color: var(--tf-text-muted);
    font-family: inherit;
    font-size: 11px;
    line-height: 16px;
  }
}

@media (max-width: 991px) {
  /* 顶栏第二行，与导航并排，占满剩余宽度 */
  .tf-header__search {
    order: 5;
    flex: 1 1 160px;
    max-width: none;
  }
}

@media (max-width: 767px) {
  /* 触屏没有键盘快捷键，隐藏提示 */
  .tf-search-box__hint {
    display: none;
  }
}
</style>
