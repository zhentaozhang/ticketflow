<template>
  <div class="seat-filter">
    <div class="seat-filter__time">{{ showTime }} {{ showWeekTime }}</div>
    <div class="seat-filter__tags">
      <button
        v-for="price in priceList"
        :key="price"
        type="button"
        class="price-tag"
        :class="{ active: String(selected) === String(price) }"
        @click="emit('update:selected', price)"
      >
        <span class="color-dot" :style="{ backgroundColor: colorOf(price) }"></span>
        <span class="price-text">{{ String(selected) === String(price) ? `${price}元` : `¥${price}` }}</span>
      </button>
      <button
        type="button"
        class="price-tag"
        :class="{ active: selected === '' }"
        @click="emit('update:selected', '')"
      >
        <span class="price-text">全部</span>
      </button>
    </div>
    <!-- 点选价位是「高亮对应价位、其余淡出」，并非隐藏座位，
         避免用户误以为低价座位不存在 -->
    <div class="seat-filter__hint">点击价位可高亮同价位座位</div>
  </div>
</template>

<script setup lang="ts">
/**
 * 选座页 - 场次与价位筛选条。
 *
 * 价位标签必须是 <button type="button"> 而不是 <div @click>：
 * 键盘可达，语义也更准确（它确实是可切换的控件）。
 */
interface Props {
  showTime?: string
  showWeekTime?: string
  priceList: Array<string | number>
  /** 当前高亮价位，'' 表示全部 */
  selected: string | number
  /** 价位 → 颜色，由父级用色板一次算好 */
  colorOf: (price: string | number) => string
}

withDefaults(defineProps<Props>(), { showTime: '', showWeekTime: '' })

const emit = defineEmits<{ (e: 'update:selected', price: string | number): void }>()
</script>

<style scoped lang="scss">
.seat-filter {
  padding-bottom: 20px;
  border-bottom: 1px solid var(--tf-line);
  margin-bottom: 12px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 14px 24px;
}

.seat-filter__time {
  font-family: var(--tf-font-mono);
  font-size: var(--tf-text-body);
  color: var(--tf-ink);
  font-weight: 500;
}

.seat-filter__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.seat-filter__hint {
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-3);
}

.price-tag {
  display: inline-flex;
  align-items: center;
  padding: 5px 12px;
  border: 1px solid var(--tf-line-strong);
  border-radius: var(--tf-radius-sm);
  cursor: pointer;
  transition: border-color var(--tf-dur-fast) var(--tf-ease),
    background-color var(--tf-dur-fast) var(--tf-ease),
    color var(--tf-dur-fast) var(--tf-ease);
  background: transparent;
  font: inherit;
  color: var(--tf-ink-2);

  &:hover {
    border-color: var(--tf-ink);
    color: var(--tf-ink);
  }

  &.active {
    border-color: var(--tf-ink);
    background: var(--tf-ink);
    color: var(--tf-on-ink);
  }
}

.color-dot {
  width: 10px;
  height: 10px;
  border-radius: 2px;
  margin-right: 7px;
}

.price-text {
  font-family: var(--tf-font-mono);
  font-size: var(--tf-text-caption);

  .active & {
    color: var(--tf-on-ink);
    font-weight: 600;
  }
}
</style>
