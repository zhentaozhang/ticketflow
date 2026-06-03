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
  { name: '本周末', id: 3 },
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
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  border: 1px solid var(--tf-border);
  padding: 24px;
  margin-bottom: 24px;
  box-shadow: var(--tf-shadow-sm);
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.filter-row {
  display: flex;
  align-items: flex-start;
  gap: 12px;

  &--sub {
    padding-left: 20px;
    border-left: 2px solid var(--tf-primary);
  }
}

.filter-label {
  width: 54px;
  font-size: 14px;
  font-weight: 700;
  color: var(--tf-text-secondary);
  padding-top: 5px;
  flex-shrink: 0;
  text-align: right;
}

.filter-chips {
  flex: 1;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 10px;
  min-width: 0;
}

.filter-chip {
  cursor: pointer;
  font-family: inherit;
  font-size: var(--tf-text-sm);
  color: var(--tf-text-primary);
  transition: color var(--tf-duration-fast) var(--tf-ease),
    background-color var(--tf-duration-fast) var(--tf-ease),
    border-color var(--tf-duration-fast) var(--tf-ease),
    transform var(--tf-duration-fast) var(--tf-ease);
  padding: 5px 12px;
  border-radius: var(--tf-radius-control);
  background: var(--tf-bg);
  border: 1px solid var(--tf-border);
  user-select: none;

  &:hover:not(.filter-chip--active) {
    color: var(--tf-primary-text);
    background: var(--tf-primary-light);
    border-color: var(--tf-primary-light);
  }

  &:active {
    transform: scale(0.97);
  }

  &:focus-visible {
    outline: 2px solid var(--tf-primary);
    outline-offset: 2px;
  }

  &--active {
    background: var(--tf-primary-strong);
    color: var(--tf-on-primary);
    font-weight: 600;
    border-color: var(--tf-primary-strong);
  }
}

.toggle-more-btn {
  background: transparent;
  border: none;
  color: var(--tf-primary-text);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  padding: 4px 8px;

  &:hover {
    text-decoration: underline;
  }
}

.date-picker-wrap {
  margin-left: 8px;
}

@media (max-width: 767px) {
  /* 手机首屏优先给演出列表：筛选默认收起，由页面上的「筛选」按钮展开 */
  .filter-panel {
    display: none;
    padding: 16px 12px;
    gap: 12px;

    &--open {
      display: flex;
    }
  }

  .filter-row {
    flex-direction: column;
    gap: 6px;

    &--sub {
      padding-left: 12px;
    }
  }

  .filter-label {
    width: auto;
    text-align: left;
    padding-top: 0;
  }

  .date-picker-wrap {
    margin-left: 0;
    width: 100%;
  }
}
</style>
