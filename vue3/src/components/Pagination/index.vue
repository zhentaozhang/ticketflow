<template>
  <div v-show="total > 0" class="pagination-container">
    <el-pagination
      v-model:current-page="currentPage"
      :page-size="limit"
      background
      :pager-count="pagerCount"
      :layout="LAYOUT"
      :total="total"
      @current-change="handleCurrentChange"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'

/**
 * 分页器
 *
 * 只有一个消费方（program-list），因此只保留实际用到的三个 prop：
 * total / page / limit。pageSizes / layout / background / autoScroll / hidden
 * 没有消费方，不提供 —— 多一个 prop 就多一套分支和一次 size-change 处理。
 *
 * 窄屏页码数（5/7）按视口实时切换，不能把
 * `document.body.clientWidth < 992 ? 5 : 7` 写在模块求值期：SSR/测试环境会
 * 直接 ReferenceError，且窗口缩放后不会重算。
 */
interface Props {
  total: number
  page?: number
  limit?: number
}

const props = withDefaults(defineProps<Props>(), {
  page: 1,
  limit: 10,
})

const emit = defineEmits<{
  (e: 'pagination', value: { page: number; limit: number }): void
  (e: 'update:page', value: number): void
}>()

const LAYOUT = 'total, prev, pager, next, jumper'
const NARROW_PAGER_COUNT = 5
const WIDE_PAGER_COUNT = 7
const NARROW_BREAKPOINT = 992

const isNarrow = ref(false)
let mediaQuery: MediaQueryList | null = null

function syncNarrow(event?: MediaQueryListEvent): void {
  isNarrow.value = event ? event.matches : !!mediaQuery?.matches
}

onMounted(() => {
  if (typeof window === 'undefined' || !window.matchMedia) return
  mediaQuery = window.matchMedia(`(max-width: ${NARROW_BREAKPOINT - 1}px)`)
  syncNarrow()
  mediaQuery.addEventListener('change', syncNarrow)
})

onUnmounted(() => {
  mediaQuery?.removeEventListener('change', syncNarrow)
  mediaQuery = null
})

const pagerCount = computed<number>(() =>
  isNarrow.value ? NARROW_PAGER_COUNT : WIDE_PAGER_COUNT,
)

/** 翻页后回到列表顶部：浏览器原生 scrollTo 即可，不需要手写补间 */
function scrollToTop(): void {
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

const currentPage = computed<number>({
  get: () => props.page,
  set: (val) => emit('update:page', val),
})

function handleCurrentChange(val: number): void {
  emit('pagination', { page: val, limit: props.limit })
  scrollToTop()
}
</script>

<style scoped>
.pagination-container {
  background: var(--tf-surface);
  padding: 0 16px;
  display: flex;
  justify-content: flex-end;
}

/* 只在 el-pagination 内部元素上穿透，根节点用普通选择器 */
:deep(.el-pagination .is-first),
:deep(.el-pagination .is-last) {
  display: none !important;
}

:deep(.el-icon svg) {
  display: block !important;
}

:deep(.el-pagination.is-background .btn-next.is-active),
:deep(.el-pagination.is-background .btn-prev.is-active),
:deep(.el-pagination.is-background .el-pager li.is-active) {
  background: var(--brand-color) !important;
}
</style>