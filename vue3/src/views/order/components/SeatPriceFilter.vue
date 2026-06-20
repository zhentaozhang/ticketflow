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
  background: var(--tf-surface);
  padding: 15px 20px;
  margin-bottom: 15px;
  border-radius: var(--tf-radius-md);
}

.seat-filter__time {
  font-size: 16px;
  color: var(--tf-text-primary);
  margin-bottom: 15px;
  font-weight: 500;
}

.seat-filter__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.seat-filter__hint {
  width: 100%;
  text-align: center;
  font-size: 12px;
  color: var(--tf-text-muted);
  margin-top: 6px;
}

.price-tag {
  display: inline-flex;
  align-items: center;
  padding: 6px 12px;
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-control);
  cursor: pointer;
  transition: all 0.2s;
  background: var(--tf-surface);
  /* 重置 button 默认样式 */
  font: inherit;
  color: inherit;

  &:hover {
    border-color: var(--tf-primary);
  }

  &:focus-visible {
    outline: 2px solid var(--tf-primary);
    outline-offset: 2px;
  }

  &.active {
    border-color: var(--tf-primary);
    /* 主色浅底，暗色下自动变成半透明红 */
    background: var(--tf-primary-light);
  }
}

.color-dot {
  width: 12px;
  height: 12px;
  border-radius: 50%;
  margin-right: 6px;
}

.price-text {
  font-size: 14px;
  color: var(--tf-text-secondary);

  .active & {
    color: var(--tf-primary);
    font-weight: 500;
  }
}
</style>
