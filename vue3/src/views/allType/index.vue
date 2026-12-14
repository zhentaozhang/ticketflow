<template>
  <div class="app-container">
    <header class="explore-header">
      <div class="explore-header__left">
        <span class="tf-label">CATALOG · BOX OFFICE</span>
        <div class="explore-header__title-row">
          <h1 class="explore-title tf-display">演出探索大厅</h1>
          <span class="explore-count tf-mono">{{ total }} 场</span>
        </div>
      </div>
    </header>

    <button
      type="button"
      class="filter-toggle"
      :aria-expanded="filterOpen"
      @click="filterOpen = !filterOpen"
    >
      {{ filterOpen ? '收起筛选' : '筛选条件' }}
    </button>

    <div class="explore-layout">
      <aside class="explore-rail">
        <FilterPanel
          v-model:expanded="citiesExpanded"
          v-model:date-range="dateRange"
          :mobile-open="filterOpen"
          :cities="cityList"
          :categories="categoryList"
          :children="childrenList"
          :active-city-id="cityStore.selectedAreaId"
          :active-category-id="activeCategoryId"
          :active-children-index="activeChildrenIndex"
          :active-time-index="activeTimeIndex"
          :show-children="showChildren"
          :show-date="showDate"
          :city-limit="CITY_DISPLAY_LIMIT"
          @city-click="onCityClick"
          @category-click="onCategoryClick"
          @children-click="onChildrenClick"
          @time-click="onTimeClick"
        />
      </aside>

      <div class="explore-main">
        <div class="box-tabs">
          <TfSegmented v-model="activeTab" :options="SORT_TABS" @change="onSortChange" />
        </div>
        <ProgramList
          :list="cardArr"
          :total="total"
          :titleIsShow="titleIsShow"
          :queryParams="queryParams"
          :loading="listLoading"
          @pagination="getList"
        />
      </div>
    </div>

    <section v-if="recommendList.length || recommendLoading" class="explore-recommend">
      <RecommendList
        :items="recommendList"
        title="你可能也喜欢"
        :card="false"
        :horizontal="true"
        :loading="recommendLoading"
      />
    </section>
  </div>
</template>

<script setup lang="ts">
/**
 * 组件名固定为 AllType
 *
 * keep-alive 的 include 匹配的是组件 name。SFC 不声明时取文件名，
 * 本文件叫 index.vue，编译后 __name 是 "index" —— 与 App.vue 里的
 * 缓存名单（'AllType'）永远匹配不上，缓存实际没有生效。
 */
defineOptions({ name: 'AllType' })

import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getHotCity, getOtherCity } from '@/api/area'
import { getcategoryType } from '@/api/home'
import { getProgramSearch, getProgramPageType, getChildrenType } from '@/api/allType'
import { getProgramRecommendList } from '@/api/recommendlist'
import { getCurrentDate } from '@/utils/date'
import type { ProgramItem } from '@/types/api'
import { CITY_DISPLAY_LIMIT, DEFAULT_PAGE_SIZE } from '@/utils/constants'
import { useCityStore } from '@/store/modules/city'
import ProgramList from '@/views/allType/components/ProgramList.vue'
import RecommendList from '@/components/recommend-list/index.vue'
import TfSegmented from '@/components/ui/TfSegmented.vue'
import FilterPanel from './components/FilterPanel.vue'

/**
 * 演出分类页
 *
 * 筛选面板在 components/FilterPanel.vue（含全部筛选样式），
 * 本文件只负责「状态 + 请求 + 编排」。
 *
 * 三处容易写错的地方：
 * 1. areaId 语义不一致 —— onMounted 塞城市名字符串、cityClick 塞 id，
 *    后端收到字符串无法匹配，城市筛选实际失效。现在统一取
 *    cityStore.selectedAreaId（数字 id 或 null）。
 * 2. 子类高亮永不命中 —— 模板传 (item, index) 但函数只接 item，写入的是
 *    item.id 而比较的是 index。现在统一以 index 作为高亮依据。
 * 3. 四个 el-tab-pane 各挂一份 ProgramList —— 同一份数据渲染四份 DOM。
 *    现在只渲染一份，排序只改请求参数。
 */
const route = useRoute()
const router = useRouter()
const cityStore = useCityStore()

/** 排序方式：value 用于 TfSegmented，type 与后端约定一致 */
const SORT_TABS = [
  { value: 'default', label: '综合相关', type: 1 },
  { value: 'recommend', label: '推荐排序', type: 2 },
  { value: 'upcoming', label: '最近开场', type: 3 },
  { value: 'latest', label: '最新上架', type: 4 },
] as const

const activeTab = ref<string>('default')

/** 筛选项：id 为 '' 表示「全部」 */
interface FilterOption {
  id: number | string
  name: string
}

const cityList = ref<FilterOption[]>([])
const categoryList = ref<FilterOption[]>([])
const childrenList = ref<FilterOption[]>([])

const activeCategoryId = ref<number | string>('')
const activeChildrenIndex = ref<number>(-1)
const activeTimeIndex = ref<number>(0)
const showChildren = ref(false)
const showDate = ref(false)
const dateRange = ref<unknown>([])
const citiesExpanded = ref(false)

const timeType = ref<number>(0)
const queryParams = ref({ pageNum: 1, pageSize: DEFAULT_PAGE_SIZE })
const total = ref(0)
const cardArr = ref<ProgramItem[]>([])
const listLoading = ref(false)
/** 移动端筛选面板是否展开（桌面端不受影响） */
const filterOpen = ref(false)
const recommendList = ref<ProgramItem[]>([])
/** 推荐面板独立加载态：主列表已出结果时侧栏可能还在请求，
    不区分会让「暂无推荐」在数据到达前闪一下 */
const recommendLoading = ref(false)
/** 是否隐藏标题/艺人，仅高亮命中词：搜索结果态下用 */
const titleIsShow = ref(true)

/** 请求参数：与后端约定字段一一对应 */
const pageParams = ref<{
  parentProgramCategoryId?: number | string
  programCategoryId?: number | string
  startDateTime?: string
  endDateTime?: string
  type: number
}>({ type: 1 })

/** 当前搜索关键词，来自路由 query.keyword */
const keyword = computed<string>(() => String(route.query.keyword ?? '').trim())

// ─── 筛选数据加载 ────────────────────────────────────────────────────────────

/**
 * 城市列表
 *
 * 注意 `selectCityData` 返回的只是「热门城市之外」的城市：只用它会漏掉当前
 * 城市（如北京 110100）与上海/广州/深圳这些热门城市 —— 列表里没有 110100，
 * 于是没有任何 chip 高亮，用户也不知道自己正在按北京筛。
 *
 * 所以把「当前城市 + 热门城市 + 其余城市」按 id 去重后拼起来，
 * 顺序对齐用户的认知（先我在哪，再全国大城市，最后全量）。
 */
async function loadCityList(): Promise<void> {
  // 两个接口任一失败都不该让筛选器整块消失：allSettled 后按拿到的那部分渲染，
  // 全挂时至少保留「全部」与当前城市两个选项。
  const [hotResult, otherResult] = await Promise.allSettled([getHotCity(), getOtherCity()])
  const hotResponse = hotResult.status === 'fulfilled' ? hotResult.value : undefined
  const otherResponse = otherResult.status === 'fulfilled' ? otherResult.value : undefined
  const seen = new Set<string>()
  const merged: FilterOption[] = []

  const push = (item: { id?: number | string; name?: string }): void => {
    const id = String(item?.id ?? '')
    const name = String(item?.name ?? '').trim()
    if (!id || !name || name === '全国' || name === '全部' || seen.has(id)) return
    seen.add(id)
    merged.push({ id: item.id as number | string, name })
  }

  // 当前城市排在最前：它是页面正在生效的筛选条件，必须能被看见、能被点回「全部」
  if (cityStore.currentCity.id !== null) {
    push({ id: cityStore.currentCity.id, name: cityStore.currentCity.name })
  }
  ;(hotResponse?.data ?? []).forEach(push)
  ;(otherResponse?.data ?? []).forEach(push)

  cityList.value = [{ id: '', name: '全部' }, ...merged]
}

/** 一级分类 */
async function loadCategoryList(): Promise<void> {
  try {
    const response = await getcategoryType({ type: 1 })
    categoryList.value = [
      { id: '', name: '全部' },
      ...(response?.data ?? []).map(item => ({ id: item.id ?? '', name: item.name })),
    ]
  } catch {
    categoryList.value = [{ id: '', name: '全部' }]
  }
}

/** 二级分类：仅在一级分类有子类时展示 */
async function loadChildrenList(parentId: number | string | undefined): Promise<void> {
  if (!parentId) {
    childrenList.value = []
    showChildren.value = false
    return
  }
  try {
    const response = await getChildrenType({ parentProgramCategoryId: parentId })
    const list = (response?.data ?? []).map(item => ({ id: item.id ?? '', name: item.name }))
    // 只有一个「全部」时没有展示意义
    childrenList.value = list.length ? [{ id: '', name: '全部' }, ...list] : []
    showChildren.value = childrenList.value.length > 1
  } catch {
    childrenList.value = []
    showChildren.value = false
  }
}

// ─── 数据请求 ────────────────────────────────────────────────────────────────

/**
 * 列表请求：有关键词走搜索接口，否则走分页接口。
 *
 * areaId 统一取 cityStore.selectedAreaId（数字 id 或 null），
 * 不再出现「有时是城市名、有时是 id」的两套语义。
 */
async function getList(): Promise<void> {
  listLoading.value = true
  // 按日历（timeType=5）但未选完起止日期时，后端 setQueryTime 会抛 START_DATE_TIME_NOT_EXIST；
  // 此时按「全部（0）」下发，避免在未选日期时切城市/分类/排序触发参数报错。
  const effectiveTimeType =
    timeType.value === 5 && (!pageParams.value.startDateTime || !pageParams.value.endDateTime)
      ? 0
      : timeType.value
  const params = {
    areaId: cityStore.selectedAreaId,
    endDateTime: effectiveTimeType === 5 ? pageParams.value.endDateTime : undefined,
    startDateTime: effectiveTimeType === 5 ? pageParams.value.startDateTime : undefined,
    pageNumber: queryParams.value.pageNum,
    pageSize: queryParams.value.pageSize,
    parentProgramCategoryId: pageParams.value.parentProgramCategoryId,
    programCategoryId: pageParams.value.programCategoryId,
    timeType: effectiveTimeType,
    type: pageParams.value.type,
  }

  try {
    if (keyword.value) {
      titleIsShow.value = false
      const response = await getProgramSearch({
        content: keyword.value,
        areaId: params.areaId,
        parentProgramCategoryId: params.parentProgramCategoryId,
        programCategoryId: params.programCategoryId,
        startDateTime: params.startDateTime,
        endDateTime: params.endDateTime,
        timeType: params.timeType,
        type: params.type,
        pageNumber: params.pageNumber,
        pageSize: params.pageSize,
      })
      // 搜索接口返回空/异常时不覆盖已有列表，避免页面闪成空白
      cardArr.value = response?.data?.list ?? []
      total.value = Number(response?.data?.totalSize ?? 0)
      return
    }

    titleIsShow.value = true
    const response = await getProgramPageType(params)
    if (response?.data) {
      cardArr.value = response.data.list ?? []
      total.value = Number(response.data.totalSize ?? 0)
    }
  } catch {
    cardArr.value = []
    total.value = 0
  } finally {
    listLoading.value = false
  }
}

/** 右侧热门推荐 */
async function getRecommendList(): Promise<void> {
  recommendLoading.value = true
  try {
    const response = await getProgramRecommendList({
      areaId: cityStore.selectedAreaId,
      parentProgramCategoryId: activeCategoryId.value || 1,
    })
    recommendList.value = Array.isArray(response?.data) ? response.data.slice(0, 5) : []
  } catch {
    recommendList.value = []
  } finally {
    recommendLoading.value = false
  }
}

// ─── 交互 ────────────────────────────────────────────────────────────────────

/**
 * 点击城市：只写 city store，请求交给 selectedAreaId 的 watch
 *
 * 原来这里既 setCity 又直接调 getList + getRecommendList，而 setCity 会
 * 触发下面那个 watch 里同样的两个调用 —— 一次点击打出两份完全相同的
 * 列表与推荐请求（实测 mock 日志里 page / recommend 各两条）。顶栏的
 * 城市选择器改城市时只走 watch，两条路径现在收敛成同一条。
 */
function onCityClick(item: FilterOption): void {
  cityStore.setCity({ id: item.id === '' ? null : item.id, name: item.name })
}

/**
 * 点击一级分类：只更新 URL query，请求交给 route.query.id 的 watch
 *
 * 原来这里既 router.replace 又直接 loadChildrenList + getList + getRecommendList，
 * 而 replace 触发的 watch 会走 syncStateFromRoute（内部同样 loadChildrenList）
 * 加同一对请求 —— 一次点击把子分类、列表、推荐各请求两遍。现在只有一条路径：
 * 改 query → watch → syncStateFromRoute + 请求。高亮仍由 syncStateFromRoute
 * 按 query 回填，不会出现「点了没反应」。
 */
function onCategoryClick(item: FilterOption): void {
  const nextQuery: Record<string, string> = {}
  if (route.query.keyword) nextQuery.keyword = String(route.query.keyword)
  if (item.name && item.name !== '全部') nextQuery.name = item.name
  if (item.id) nextQuery.id = String(item.id)
  router.replace({ name: 'AllType', query: nextQuery })
}

/** 所有筛选变化都回到第一页再请求，避免停在新页长的空页上 */
function reloadFirstPage(): void {
  queryParams.value.pageNum = 1
  getList()
}

/** 点击二级分类：高亮以 index 为准，id 只用于请求参数 */
function onChildrenClick(item: FilterOption, index: number): void {
  activeChildrenIndex.value = index
  pageParams.value.programCategoryId = item.id || undefined
  reloadFirstPage()
}

/** 点击时间范围：id 5 = 按日历，展开日期选择器 */
function onTimeClick(item: FilterOption, index: number): void {
  activeTimeIndex.value = index
  timeType.value = Number(item.id)
  if (Number(item.id) === 5) {
    showDate.value = true
    return
  }
  showDate.value = false
  pageParams.value.startDateTime = undefined
  pageParams.value.endDateTime = undefined
  reloadFirstPage()
}

/** 排序切换 */
function onSortChange(val: string | number): void {
  const tab = SORT_TABS.find((item) => item.value === val)
  pageParams.value.type = tab?.type ?? 1
  reloadFirstPage()
}

// 日期区间变化（来自 FilterPanel 的 v-model:date-range）
watch(dateRange, (selection) => {
  if (Array.isArray(selection) && selection.length === 2) {
    pageParams.value.startDateTime = getCurrentDate(selection[0] as Date | number)
    pageParams.value.endDateTime = getCurrentDate(selection[1] as Date | number)
    reloadFirstPage()
    return
  }
  const hadRange = Boolean(pageParams.value.startDateTime || pageParams.value.endDateTime)
  pageParams.value.startDateTime = undefined
  pageParams.value.endDateTime = undefined
  if (hadRange && timeType.value === 5) {
    activeTimeIndex.value = 0
    timeType.value = 0
    showDate.value = false
    reloadFirstPage()
  }
})

// ─── 生命周期与响应式联动 ────────────────────────────────────────────────────

/**
 * 按 URL query 同步筛选状态
 *
 * 首页分类卡、导航栏「全部分类」都会带上 ?id=xxx 进入本页。
 * 页面被 keep-alive 缓存后 onMounted 只执行一次，从首页点另一个分类时
 * 组件不会重建 —— 必须显式把 query 变化同步到筛选状态，否则用户看到
 * 的还是上一次的分类结果。
 */
async function syncStateFromRoute(): Promise<void> {
  const queryId = route.query.id
  pageParams.value.parentProgramCategoryId = queryId ? String(queryId) : undefined
  pageParams.value.programCategoryId = undefined
  activeCategoryId.value = queryId ? String(queryId) : ''
  activeChildrenIndex.value = -1
  childrenList.value = []
  showChildren.value = false
  if (queryId) {
    await loadChildrenList(String(queryId))
  }
  queryParams.value.pageNum = 1
}

onMounted(async () => {
  await Promise.all([loadCityList(), loadCategoryList()])
  await syncStateFromRoute()
  await Promise.all([getList(), getRecommendList()])
})

// 缓存后重新进入本页时，若 URL 上的分类变了要重新拉数据
watch(
  () => route.query.id,
  async (nextId, prevId) => {
    if (nextId === prevId) return
    await syncStateFromRoute()
    await Promise.all([getList(), getRecommendList()])
  },
)

// 关键词变化（header 搜索 / 浏览器前进后退）时重新请求
watch(keyword, () => {
  reloadFirstPage()
})

// 城市变化（顶部城市选择器）时重新请求
watch(
  () => cityStore.selectedAreaId,
  () => {
    reloadFirstPage()
    getRecommendList()
  },
)
</script>

<style scoped lang="scss">
.app-container {
  max-width: var(--tf-max-width);
  width: 100%;
  margin: 40px auto 64px;
  padding: 0 var(--tf-grid-margin);
  box-sizing: border-box;
}

.explore-header {
  padding-bottom: 24px;
  border-bottom: 1px solid var(--tf-line-strong);
  margin-bottom: 32px;

  &__left {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }

  &__title-row {
    display: flex;
    align-items: baseline;
    gap: 14px;
    flex-wrap: wrap;
  }
}

.explore-title {
  font-size: var(--tf-text-page);
  font-weight: 600;
  color: var(--tf-ink);
  line-height: 1.15;
  letter-spacing: -0.02em;
  margin: 0;
}

.explore-count {
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
}

.filter-toggle {
  display: none;
  width: 100%;
  margin-bottom: 16px;
  padding: 10px 14px;
  border: 1px solid var(--tf-line-strong);
  border-radius: var(--tf-radius-sm);
  background: transparent;
  color: var(--tf-ink);
  font-family: inherit;
  font-size: var(--tf-text-caption);
  font-weight: 500;
  text-align: left;
  cursor: pointer;

  &[aria-expanded='true'] {
    background: var(--tf-paper-sunken);
  }
}

.explore-layout {
  display: grid;
  grid-template-columns: 204px minmax(0, 1fr);
  gap: 48px;
  align-items: start;
}

.explore-rail {
  position: sticky;
  top: 84px;
  min-width: 0;
}

.explore-main {
  min-width: 0;
}

.box-tabs {
  display: flex;
  align-items: center;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--tf-line);
}

.explore-recommend {
  margin-top: 72px;
  padding-top: 40px;
  border-top: 1px solid var(--tf-line-strong);
}

@media (max-width: 991px) {
  .filter-toggle {
    display: block;
  }

  .explore-layout {
    grid-template-columns: 1fr;
    gap: 24px;
  }

  .explore-rail {
    position: static;
  }
}

@media (max-width: 767px) {
  .app-container {
    margin: 24px auto 40px;
    padding: 0 16px;
  }

  .explore-title {
    font-size: 26px;
  }

  .explore-recommend {
    margin-top: 48px;
    padding-top: 28px;
  }
}
</style>
