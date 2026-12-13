<template>
  <div class="filter-panel" :class="{ 'filter-panel--open': mobileOpen }">
    <div class="filter-row">
      <span class="filter-label">城市：</span>
      <div class="filter-chips">
        <button
          v-for="item in visibleCities"
          :key="item.id"
          type="button"
          class="filter-chip"
          :class="{ 'filter-chip--active': isActiveCity(item.id) }"
          :aria-pressed="isActiveCity(item.id)"
          @click="emit('city-click', item)"
        >
          {{ item.name }}
        </button>
        <button
          v-if="cities.length > cityLimit"
          type="button"
          class="toggle-more-btn"
          @click="emit('update:expanded', !expanded)"
        >
          {{ expanded ? '收起 ▴' : '更多 ▾' }}
        </button>
      </div>
    </div>

    <div class="filter-row">
      <span class="filter-label">分类：</span>
      <div class="filter-chips">
        <button
          v-for="item in categories"
          :key="item.id"
          type="button"
          class="filter-chip"
          :class="{ 'filter-chip--active': isActiveCategory(item.id) }"
          :aria-pressed="isActiveCategory(item.id)"
          @click="emit('category-click', item)"
        >
          {{ item.name }}
        </button>
      </div>
    </div>

    <div v-if="showChildren && children.length" class="filter-row filter-row--sub">
      <span class="filter-label">子类：</span>
      <div class="filter-chips">
        <button
          v-for="(item, index) in children"
          :key="item.id"
          type="button"
          class="filter-chip"
          :class="{ 'filter-chip--active': activeChildrenIndex === index }"
          :aria-pressed="activeChildrenIndex === index"
          @click="emit('children-click', item, index)"
        >
          {{ item.name }}
        </button>
      </div>
    </div>

    <div class="filter-row">
      <span class="filter-label">时间：</span>
      <div class="filter-chips">
        <button
          v-for="(item, index) in TIME_OPTIONS"
          :key="item.id"
          type="button"
          class="filter-chip"
          :class="{ 'filter-chip--active': activeTimeIndex === index }"
          :aria-pressed="activeTimeIndex === index"
          @click="emit('time-click', item, index)"
        >
          {{ item.name }}
        </button>
        <div v-if="showDate" class="date-picker-wrap">
          <el-date-picker
            :model-value="dateRange"
            type="daterange"
            start-placeholder="开始时间"
            end-placeholder="结束时间"
            size="default"
            @update:model-value="emit('update:dateRange', $event)"
          />
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 分类页 - 级联筛选面板（城市 / 分类 / 子类 / 时间）
 *
 * 筛选状态由父级持有（它直接决定请求参数），这里只负责渲染与派发意图事件。
 *
 * 高亮判定不能直接用 `===`：分类 id 有两个来源（URL query 恒为字符串、
 * 接口返回可能是 number），从 URL 进入时高亮永不命中。父级用归一化函数
 * 判定后传入，子组件只读。
 */
import { computed } from 'vue'
import type { AreaItem } from '@/types/api'

interface FilterOption {
  id: number | string
  name: string
}

interface Props {
  cities: FilterOption[]
  categories: FilterOption[]
  children: FilterOption[]
  /** 已选城市 id（来自 city store，null 表示全国） */
  activeCityId: number | string | null
  activeCategoryId: number | string
  activeChildrenIndex: number
  activeTimeIndex: number
  showChildren: boolean
  showDate: boolean
  /** 城市列表是否展开（超出 cityLimit 时才有意义） */
  expanded: boolean
  dateRange: unknown
  cityLimit?: number
  /** 移动端筛选面板是否展开（桌面端始终展示） */
  mobileOpen?: boolean
}

const props = withDefaults(defineProps<Props>(), { cityLimit: 22, mobileOpen: false })

const emit = defineEmits<{
  (e: 'city-click', item: FilterOption | AreaItem): void
  (e: 'category-click', item: FilterOption): void
  (e: 'children-click', item: FilterOption, index: number): void
  (e: 'time-click', item: FilterOption, index: number): void
  (e: 'update:expanded', value: boolean): void
  (e: 'update:dateRange', value: unknown): void
}>()

/** 时间快捷项：id 与后端 timeType 约定一致，5 = 按日历（展开日期选择器） */
const TIME_OPTIONS: FilterOption[] = [
  { name: '全部', id: 0 },
  { name: '今天', id: 1 },
  { name: '明天', id: 2 },
  { name: '一周内', id: 3 },
  { name: '一个月内', id: 4 },
  { name: '按日历', id: 5 },
]

const visibleCities = computed(() =>
  props.expanded ? props.cities : props.cities.slice(0, props.cityLimit),
)

/** 高亮判定统一走字符串比较：URL query 是字符串、接口可能是 number */
function isActiveCity(cityId: number | string | null | undefined): boolean {
  return String(cityId ?? '') === String(props.activeCityId ?? '')
}

function isActiveCategory(categoryId: number | string | null | undefined): boolean {
  return String(categoryId ?? '') === String(props.activeCategoryId ?? '')
}
</script>

<style scoped lang="scss">
.filter-panel {
  display: flex;
  flex-direction: column;
  gap: 28px;
}

.filter-row {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-bottom: 24px;
  border-bottom: 1px solid var(--tf-line);

  &:last-child {
    border-bottom: 0;
    padding-bottom: 0;
  }

  &--sub {
    padding-left: 12px;
    border-left: 1px solid var(--tf-line-strong);
  }
}

.filter-label {
  font-family: var(--tf-font-mono);
  font-size: var(--tf-text-label);
  font-weight: 600;
  letter-spacing: 0.1em;
  color: var(--tf-ink-3);
  text-transform: uppercase;
}

.filter-chips {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 2px;
  min-width: 0;
}

.filter-chip {
  cursor: pointer;
  font-family: inherit;
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-2);
  text-align: left;
  padding: 6px 10px;
  border: 0;
  border-left: 2px solid transparent;
  border-radius: 0;
  background: transparent;
  user-select: none;
  transition: color var(--tf-dur-fast) var(--tf-ease),
    border-color var(--tf-dur-fast) var(--tf-ease),
    background-color var(--tf-dur-fast) var(--tf-ease);

  &:hover:not(.filter-chip--active) {
    color: var(--tf-ink);
    background: var(--tf-paper-sunken);
  }

  &--active {
    color: var(--tf-ink);
    font-weight: 600;
    border-left-color: var(--tf-ink);
    background: var(--tf-paper-sunken);
  }
}

.toggle-more-btn {
  align-self: flex-start;
  margin-top: 4px;
  background: transparent;
  border: none;
  color: var(--tf-ink-3);
  font-family: inherit;
  font-size: var(--tf-text-micro);
  font-weight: 500;
  cursor: pointer;
  padding: 4px 10px;

  &:hover {
    color: var(--tf-ink);
    text-decoration: underline;
  }
}

.date-picker-wrap {
  margin-top: 8px;
  width: 100%;

  :deep(.el-date-editor) {
    width: 100%;
  }
}

@media (max-width: 991px) {
  .filter-panel {
    display: none;
    padding: 18px 0;
    border-top: 1px solid var(--tf-line);
    border-bottom: 1px solid var(--tf-line);
    gap: 18px;

    &--open {
      display: flex;
    }
  }

  .filter-row {
    padding-bottom: 16px;
  }

  .filter-chips {
    flex-direction: row;
    flex-wrap: wrap;
    gap: 6px;
  }

  .filter-chip {
    border-left: 0;
    border: 1px solid var(--tf-line);
    border-radius: var(--tf-radius-sm);
    padding: 5px 10px;

    &--active {
      background: var(--tf-ink);
      color: var(--tf-on-ink);
      border-color: var(--tf-ink);
    }
  }
}
</style>
