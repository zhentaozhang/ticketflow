<template>
  <section class="show-header-card">
    <h1 class="show-header-card__title">{{ title }}</h1>
    <div class="show-header-card__meta">
      <span>{{ areaName }} | {{ place }}</span>
      <span>{{ showTimeText }}</span>
    </div>
    <!-- 合计金额只在底部结算栏展示，这里避免同一屏出现两个「合计」 -->
    <div v-if="seats.length" class="show-header-card__price-tag">
      共 <span class="count">{{ count }}</span> 张
    </div>
    <div v-else class="show-header-card__price-tag">
      票档 <span class="price">￥{{ unitPrice }}</span>
      <span class="count">× {{ count }} 张</span>
    </div>

    <div v-if="seats.length" class="seat-info">
      <span class="seat-label">已选座位：</span>
      <span class="seat-list">
        <span v-for="seat in seats" :key="seat.id" class="seat-item">
          {{ seat.rowCode }}排{{ seat.colCode }}座 (￥{{ seat.price }})
        </span>
      </span>
    </div>

    <div class="order-notice">按付款顺序配票，优先连座配票</div>
  </section>
</template>

<script setup lang="ts">
/**
 * 下单确认页顶部的演出信息卡。
 *
 * 下单页的展示卡，只负责演出信息与票价汇总；
 * 轮询、下单、观演人勾选留在父级，不混进来。
 */
import type { Seat } from '@/types/seat'

interface Props {
  title?: string
  areaName?: string
  place?: string
  /** 已格式化的场次文案（含星期） */
  showTimeText?: string
  /** 单价（普通票档下单时用于展示「单价 × 张数」） */
  unitPrice?: number | string
  /** 张数 */
  count: number
  /** 选座下单时的座位明细，普通票档下单为空数组 */
  seats?: Seat[]
}

withDefaults(defineProps<Props>(), {
  title: '',
  areaName: '',
  place: '',
  showTimeText: '',
  unitPrice: '',
  seats: () => [],
})
</script>

<style scoped lang="scss">
.show-header-card {
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-left: 4px solid var(--tf-primary-strong);
  border-radius: var(--tf-radius-lg);
  padding: 32px 40px;
  color: var(--tf-text-primary);
  box-shadow: var(--tf-shadow-sm);
  display: flex;
  flex-direction: column;
  gap: 12px;

  &__title {
    font-size: 24px;
    font-weight: 700;
    margin: 0;
    line-height: 1.3;
  }

  &__meta {
    display: flex;
    flex-wrap: wrap;
    gap: 24px;
    font-size: 14px;
    color: var(--tf-text-secondary);
  }

  &__price-tag {
    font-size: 14px;
    font-weight: 500;
    color: var(--tf-text-secondary);
    margin-top: 4px;

    .price {
      font-size: 24px;
      font-weight: 700;
      color: var(--tf-primary);
    }

    .count {
      font-weight: 600;
      color: var(--tf-text-primary);
    }
  }
}

.seat-info {
  margin-top: 4px;
  padding: 10px 16px;
  background: var(--tf-surface-sunken);
  border-radius: var(--tf-radius-sm);
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  flex-wrap: wrap;

  .seat-item {
    margin-right: 8px;
    font-weight: 600;
  }
}

.order-notice {
  font-size: 12px;
  color: var(--tf-text-muted);
}

@media (max-width: 767px) {
  .show-header-card {
    padding: 20px;

    &__title {
      font-size: 18px;
    }

    &__meta {
      flex-direction: column;
      gap: 6px;
      font-size: 13px;
    }
  }
}
</style>
