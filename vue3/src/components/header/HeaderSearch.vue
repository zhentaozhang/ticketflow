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
  max-width: 380px;
}

.tf-search-box {
  display: flex;
  align-items: center;
  height: 34px;
  background: transparent;
  border: 0;
  border-bottom: 1px solid var(--tf-line-strong);
  border-radius: 0;
  padding: 0 2px;
  transition: border-color var(--tf-dur-fast) var(--tf-ease);

  &:hover:not(&--focused) {
    border-bottom-color: var(--tf-ink-2);
  }

  &--focused {
    border-bottom-color: var(--tf-ink);
  }

  &__icon {
    font-size: 15px;
    color: var(--tf-ink-3);
    margin-right: 8px;
    flex-shrink: 0;
  }

  &__input {
    flex: 1;
    min-width: 0;
    border: none;
    background: transparent;
    font-size: var(--tf-text-caption);
    outline: none;
    color: var(--tf-ink);

    &:focus-visible {
      outline: none;
    }

    &::placeholder {
      color: var(--tf-ink-3);
    }

    &::-webkit-search-cancel-button {
      -webkit-appearance: none;
      appearance: none;
    }
  }

  &__hint {
    flex-shrink: 0;
    padding: 1px 6px;
    border: 1px solid var(--tf-line);
    border-radius: var(--tf-radius-sm);
    background: var(--tf-paper-sunken);
    color: var(--tf-ink-3);
    font-family: var(--tf-font-mono);
    font-size: var(--tf-text-label);
    line-height: 16px;
  }
}

@media (max-width: 991px) {
  .tf-header__search {
    order: 5;
    flex: 1 1 160px;
    max-width: none;
  }
}

@media (max-width: 767px) {
  .tf-search-box__hint {
    display: none;
  }
}
</style>
