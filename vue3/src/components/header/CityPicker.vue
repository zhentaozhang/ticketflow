<template>
  <div class="tf-city-picker" ref="cityRef">
    <button
      type="button"
      class="tf-city-btn"
      :aria-expanded="cityPanelOpen"
      aria-haspopup="dialog"
      @click="toggleCityPanel"
    >
      <el-icon :size="14"><Location /></el-icon>
      <span class="city-name">{{ cityStore.currentCity.name || '选择城市' }}</span>
      <el-icon :size="11" :class="{ 'rotate-180': cityPanelOpen }"><CaretBottom /></el-icon>
    </button>

    <!-- 城市选择浮层 -->
    <Transition name="tf-pop">
      <div v-if="cityPanelOpen" class="city-dropdown" role="dialog" aria-label="选择城市" @click.stop>
        <!-- 顶部：当前城市 + 搜索 -->
        <div class="city-dropdown__header">
          <div class="city-dropdown__current">
            当前：<span class="city-current-badge">{{ cityStore.currentCity.name || '全国' }}</span>
          </div>
          <el-input
            v-model="citySearchKey"
            placeholder="搜索城市名称..."
            clearable
            size="small"
            :prefix-icon="Search"
            style="width: 170px;"
          />
        </div>

      <!-- 搜索模式：展示搜索结果 -->
      <div v-if="citySearchKey.trim()" class="city-dropdown__body">
        <div v-if="searchedCities.length" class="city-grid">
          <button
            v-for="item in searchedCities"
            :key="item.id"
            type="button"
            class="city-grid-item"
            :class="{ 'city-grid-item--active': item.name === cityStore.currentCity.name }"
            @click="selectCity(item)"
          >{{ item.name }}</button>
        </div>
        <div v-else class="city-empty">暂无匹配城市</div>
      </div>

      <!-- 非搜索模式：热门城市 + 字母分组 -->
      <template v-else>
        <!-- 热门城市 -->
        <div class="city-dropdown__section">
          <div class="city-section-title">热门城市</div>
          <div class="city-hot-chips">
            <button
              type="button"
              class="city-hot-chip"
              :class="{ 'city-hot-chip--active': cityStore.currentCity.id === null }"
              @click="selectNationwide"
            >全国</button>
            <button
              v-for="item in hotCityDedup"
              :key="item.id"
              type="button"
              class="city-hot-chip"
              :class="{ 'city-hot-chip--active': normalizeCityName(item.name) === normalizeCityName(cityStore.currentCity.name) }"
              @click="selectCity(item)"
            >{{ item.name }}</button>
          </div>
        </div>

        <!-- 字母分组 -->
        <div class="city-dropdown__section">
          <div class="city-section-title-row">
            <span class="city-section-title">更多城市</span>
            <div class="city-letter-tabs">
              <button
                v-for="tab in letterTabs"
                :key="tab.key"
                type="button"
                class="city-letter-tab"
                :class="{ 'city-letter-tab--active': cityTabActive === tab.key }"
                @click.stop="cityTabActive = tab.key"
              >{{ tab.label }}</button>
            </div>
          </div>
          <div v-if="groupedCities.length" class="city-grid">
            <button
              v-for="item in groupedCities"
              :key="item.id"
              type="button"
              class="city-grid-item"
              :class="{ 'city-grid-item--active': normalizeCityName(item.name) === normalizeCityName(cityStore.currentCity.name) }"
              @click="selectCity(item)"
            >{{ item.name }}</button>
          </div>
          <div v-else class="city-empty">该分组暂无城市</div>
        </div>
      </template>
      </div>
    </Transition>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { Location, CaretBottom, Search } from '@element-plus/icons-vue'
import { useCityStore } from '@/store/modules/city'
import type { AreaItem } from '@/types/api'

/**
 * 城市选择只写 city store 一个来源。
 *
 * 通知只能有一个来源：store 写入。不要再额外 emit('updateValue') /
 * emit('cityChange')，否则消费方要同时维护 `watch(cityStore.selectedAreaId)`
 * 和 `handleUpdate(value)` 两条路径，两处 0/1/'0'/'1' 的归一逻辑还各写一遍，
 * 改一处必漏另一处。
 */
const cityStore = useCityStore()

const cityRef = ref<HTMLElement | null>(null)
const cityPanelOpen = ref(false)
const citySearchKey = ref('')
const cityTabActive = ref('all')

const letterTabs = [
  { key: 'all', label: '全部' },
  { key: 'AE', label: 'A-E' },
  { key: 'FJ', label: 'F-J' },
  { key: 'KN', label: 'K-N' },
  { key: 'PW', label: 'P-W' },
  { key: 'XZ', label: 'X-Z' },
]

/**
 * 取城市名首字母：拉丁字母直接大写，中文按 zh-CN 排序边界逐段比较
 * （如「北」>=「芭」→ B），无法归类返回 '#'。
 */
function getInitialLetter(name: string): string {
  if (!name) return '#'
  const ch = name.trim().charAt(0)
  if (/[a-zA-Z]/.test(ch)) return ch.toUpperCase()

  const zones: { letter: string; boundary: string }[] = [
    { letter: 'Z', boundary: '座' },
    { letter: 'Y', boundary: '压' },
    { letter: 'X', boundary: '昔' },
    { letter: 'W', boundary: '挖' },
    { letter: 'T', boundary: '塌' },
    { letter: 'S', boundary: '撒' },
    { letter: 'R', boundary: '然' },
    { letter: 'Q', boundary: '期' },
    { letter: 'P', boundary: '啪' },
    { letter: 'O', boundary: '哦' },
    { letter: 'N', boundary: '拿' },
    { letter: 'M', boundary: '妈' },
    { letter: 'L', boundary: '垃' },
    { letter: 'K', boundary: '喀' },
    { letter: 'J', boundary: '击' },
    { letter: 'H', boundary: '哈' },
    { letter: 'G', boundary: '噶' },
    { letter: 'F', boundary: '发' },
    { letter: 'E', boundary: '蛾' },
    { letter: 'D', boundary: '搭' },
    { letter: 'C', boundary: '擦' },
    { letter: 'B', boundary: '芭' },
    { letter: 'A', boundary: '啊' },
  ]

  for (const zone of zones) {
    if (ch.localeCompare(zone.boundary, 'zh-CN') >= 0) {
      return zone.letter
    }
  }
  return '#'
}

/** 去掉行政区划后缀（市/省/自治区/特别行政区等），用于城市去重与高亮比对。 */
function normalizeCityName(name: string): string {
  if (!name) return ''
  return name.trim().replace(/(市|特别行政区|自治区|省|地区|盟|州|县)$/, '')
}

/** 热门城市：过滤「全国/全部」与空名，按规范化名称去重。 */
const hotCityDedup = computed<AreaItem[]>(() => {
  const seen = new Set<string>()
  return cityStore.hotCities.filter(item => {
    if (!item || !item.name) return false
    const trimmed = item.name.trim()
    if (!trimmed || trimmed === '全国' || trimmed === '全部') return false
    const norm = normalizeCityName(trimmed)
    if (seen.has(norm)) return false
    seen.add(norm)
    return true
  })
})

/** 搜索结果：热门 + 其余城市合并，按名称包含匹配、规范化去重后按 zh-CN 排序。 */
const searchedCities = computed<AreaItem[]>(() => {
  const key = citySearchKey.value.trim()
  if (!key) return []
  const lower = key.toLowerCase()
  const seen = new Set<string>()
  const combined = [...cityStore.hotCities, ...cityStore.otherCities]
  const filtered = combined.filter(item => {
    if (!item || !item.name) return false
    const trimmed = item.name.trim()
    if (!trimmed || trimmed === '全国' || trimmed === '全部') return false
    if (!trimmed.toLowerCase().includes(lower)) return false
    const norm = normalizeCityName(trimmed)
    if (seen.has(norm)) return false
    seen.add(norm)
    return true
  })
  return filtered.sort((a, b) => a.name.localeCompare(b.name, 'zh-CN'))
})

const LETTER_RANGE: Record<string, string[]> = {
  'AE': ['A', 'B', 'C', 'D', 'E'],
  'FJ': ['F', 'G', 'H', 'I', 'J'],
  'KN': ['K', 'L', 'M', 'N'],
  'PW': ['P', 'Q', 'R', 'S', 'T', 'W'],
  'XZ': ['X', 'Y', 'Z'],
}

/** 字母分组下的城市：按首字母区间筛选、规范化去重后按 zh-CN 排序。 */
const groupedCities = computed<AreaItem[]>(() => {
  const seen = new Set<string>()
  let list = cityStore.otherCities.slice()
  if (cityTabActive.value !== 'all') {
    const allowed = LETTER_RANGE[cityTabActive.value] || []
    list = list.filter(item => allowed.includes(getInitialLetter(item.name)))
  }
  const deduped = list.filter(item => {
    if (!item || !item.name) return false
    const norm = normalizeCityName(item.name)
    if (seen.has(norm)) return false
    seen.add(norm)
    return true
  })
  return deduped.sort((a, b) => a.name.localeCompare(b.name, 'zh-CN'))
})

/** 展开时按需拉取城市数据；收起时重置搜索词与字母分组。 */
function toggleCityPanel() {
  cityPanelOpen.value = !cityPanelOpen.value
  if (cityPanelOpen.value) {
    cityStore.fetchAllCityData()
  } else {
    citySearchKey.value = ''
    cityTabActive.value = 'all'
  }
}

function closeCityPanel() {
  cityPanelOpen.value = false
  citySearchKey.value = ''
  cityTabActive.value = 'all'
}

function handleOutsideClick(e: MouseEvent) {
  if (cityRef.value && !cityRef.value.contains(e.target as Node)) {
    closeCityPanel()
  }
}

function selectNationwide(): void {
  cityStore.setCity({ id: null, name: '全国' })
  closeCityPanel()
}

function selectCity(params: AreaItem): void {
  cityStore.setCity({ id: params.id, name: params.name })
  closeCityPanel()
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && cityPanelOpen.value) closeCityPanel()
}

onMounted(() => {
  cityStore.initCity()
  document.addEventListener('click', handleOutsideClick)
  document.addEventListener('keydown', onKeydown)
})

onUnmounted(() => {
  document.removeEventListener('click', handleOutsideClick)
  document.removeEventListener('keydown', onKeydown)
})
</script>

<style scoped lang="scss">
.tf-city-btn,
.city-hot-chip,
.city-letter-tab,
.city-grid-item {
  font-family: inherit;
  line-height: inherit;
}

.tf-city-picker {
  position: relative;
  display: inline-flex;
  align-items: center;
}

.tf-city-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 34px;
  padding: 0 10px;
  background: transparent;
  border: 1px solid var(--tf-line);
  border-radius: var(--tf-radius-sm);
  font-size: var(--tf-text-caption);
  font-weight: 500;
  color: var(--tf-ink-2);
  cursor: pointer;
  transition: border-color var(--tf-dur-fast) var(--tf-ease),
    color var(--tf-dur-fast) var(--tf-ease),
    background-color var(--tf-dur-fast) var(--tf-ease);
  user-select: none;

  .city-name {
    max-width: 80px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .el-icon {
    transition: transform var(--tf-dur-base) var(--tf-ease);
  }

  &:hover {
    border-color: var(--tf-line-strong);
    color: var(--tf-ink);
    background: var(--tf-paper-sunken);
  }

  &:active {
    transform: translateY(1px);
  }

  .rotate-180 {
    transform: rotate(180deg);
  }
}

.city-dropdown {
  position: absolute;
  top: calc(100% + 10px);
  left: 0;
  width: 480px;
  max-width: 90vw;
  background: var(--tf-paper-raised);
  border: 1px solid var(--tf-line-strong);
  border-radius: var(--tf-radius-md);
  box-shadow: var(--tf-shadow-2);
  z-index: var(--tf-z-dropdown);
  padding: 18px;
  box-sizing: border-box;

  &__header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding-bottom: 12px;
    border-bottom: 1px solid var(--tf-line);
    margin-bottom: 14px;
  }

  &__current {
    font-size: var(--tf-text-caption);
    color: var(--tf-ink-2);
    display: flex;
    align-items: center;
    gap: 8px;

    .city-current-badge {
      display: inline-block;
      padding: 2px 8px;
      background: var(--tf-paper-sunken);
      color: var(--tf-ink);
      border: 1px solid var(--tf-line-strong);
      border-radius: var(--tf-radius-sm);
      font-weight: 600;
      font-size: var(--tf-text-micro);
    }
  }

  &__section {
    margin-bottom: 16px;
    &:last-child { margin-bottom: 0; }
  }
}

.city-section-title {
  font-size: var(--tf-text-label);
  font-weight: 600;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--tf-ink-3);
  margin-bottom: 8px;

  &-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 8px;
  }
}

.city-hot-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.city-hot-chip {
  padding: 4px 10px;
  background: transparent;
  border: 1px solid var(--tf-line);
  border-radius: var(--tf-radius-sm);
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-2);
  cursor: pointer;
  transition: border-color var(--tf-dur-fast) var(--tf-ease),
    background-color var(--tf-dur-fast) var(--tf-ease),
    color var(--tf-dur-fast) var(--tf-ease);

  &:hover:not(.city-hot-chip--active) {
    border-color: var(--tf-line-strong);
    color: var(--tf-ink);
    background: var(--tf-paper-sunken);
  }

  &--active {
    background: var(--tf-ink);
    color: var(--tf-on-ink);
    border-color: var(--tf-ink);
    font-weight: 600;
  }
}

.city-letter-tabs {
  display: flex;
  gap: 4px;
}

.city-letter-tab {
  padding: 2px 6px;
  font-family: var(--tf-font-mono);
  font-size: var(--tf-text-label);
  border: 0;
  background: transparent;
  border-radius: var(--tf-radius-sm);
  color: var(--tf-ink-3);
  cursor: pointer;
  transition: color var(--tf-dur-fast) var(--tf-ease),
    background-color var(--tf-dur-fast) var(--tf-ease);

  &:hover:not(.city-letter-tab--active) {
    color: var(--tf-ink);
  }

  &--active {
    background: var(--tf-ink);
    color: var(--tf-on-ink);
    font-weight: 600;
  }
}

.city-grid {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 6px;
  max-height: 180px;
  overflow-y: auto;
  padding-right: 4px;

  &-item {
    padding: 5px 6px;
    text-align: center;
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-2);
    border: 0;
    background: transparent;
    border-radius: var(--tf-radius-sm);
    cursor: pointer;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    transition: background-color var(--tf-dur-fast) var(--tf-ease),
      color var(--tf-dur-fast) var(--tf-ease);

    &:hover:not(.city-grid-item--active) {
      background: var(--tf-paper-sunken);
      color: var(--tf-ink);
    }

    &--active {
      background: var(--tf-ink);
      color: var(--tf-on-ink);
      font-weight: 600;
    }
  }
}

.city-empty {
  padding: 24px 0;
  text-align: center;
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-3);
}

@media (max-width: 767px) {
  .tf-city-btn {
    height: 32px;
    padding: 0 8px;
    gap: 3px;
    font-size: var(--tf-text-micro);

    .city-name {
      max-width: 48px;
    }
  }
}
</style>
