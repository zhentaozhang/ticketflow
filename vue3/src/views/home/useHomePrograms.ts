import { computed, ref, watch } from 'vue'
import { getcategoryType, getMainCategory } from '@/api/home'
import { useCityStore } from '@/store/modules/city'
import type { ProgramCategoryItem, ProgramHomeCategory } from '@/types/api'

/** 首页只展示前 N 个一级分类的分区，再多首屏就过长 */
const HOME_CATEGORY_LIMIT = 4

/**
 * 首页数据装载。
 *
 * 城市 → 分区的联动只有一条链路：cityStore.selectedAreaId 变化 → reload()。
 * 不要把取数与赋值散在模板同级或 onMounted 里各写一遍 —— 那样改城市时
 * 无法确定到底谁先跑。
 */
export function useHomePrograms() {
  const cityStore = useCityStore()

  const loading = ref(true)
  const categories = ref<ProgramCategoryItem[]>([])
  const sections = ref<ProgramHomeCategory[]>([])

  /** 分区里只要有一条节目就说明有数据 */
  const hasData = computed(() => sections.value.length > 0)

  async function loadSections(): Promise<void> {
    loading.value = true

    const categoryIds = categories.value
      .slice(0, HOME_CATEGORY_LIMIT)
      .map((item) => item.id)
    const cityAreaId = cityStore.selectedAreaId

    const cityRequest = getMainCategory({
      areaId: cityAreaId,
      parentProgramCategoryIds: categoryIds,
    })
    // 已经是全国时不需要再发一次同样的兜底请求
    const nationwideRequest =
      cityAreaId === null
        ? null
        : getMainCategory({ areaId: null, parentProgramCategoryIds: categoryIds })

    /**
     * 城市与全国两个请求并发发出，谁满足条件用谁。
     * 不要串行（先请求当前城市、拿到空列表后再请求全国）：
     * 城市无排期时首屏要等两个来回。
     */
    const results = await Promise.allSettled(
      nationwideRequest ? [cityRequest, nationwideRequest] : [cityRequest],
    )

    const pick = (index: number): ProgramHomeCategory[] => {
      const result = results[index]
      if (!result || result.status !== 'fulfilled') return []
      const list = (result.value as { data?: ProgramHomeCategory[] } | undefined)?.data
      return Array.isArray(list) ? list : []
    }

    const cityList = pick(0)
    const nationwideList = pick(1)

    // 该城市暂无排期时回退全国热门，避免首屏完全空白
    sections.value = cityList.length ? cityList : nationwideList
    loading.value = false
  }

  async function loadCategories(): Promise<void> {
    loading.value = true
    try {
      const response = await getcategoryType({ type: 1 })
      const list = (response as { data?: ProgramCategoryItem[] } | undefined)?.data
      categories.value = Array.isArray(list) ? list : []
      await loadSections()
    } catch {
      categories.value = []
      sections.value = []
      loading.value = false
    }
  }

  // 城市切换时整页分区重新拉取（含「全国」一次性切回）
  watch(
    () => cityStore.selectedAreaId,
    () => {
      if (categories.value.length) void loadSections()
    },
  )

  return { loading, categories, sections, hasData, loadCategories, loadSections }
}
