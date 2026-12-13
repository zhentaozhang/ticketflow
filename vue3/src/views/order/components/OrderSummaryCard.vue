<template>
  <TfTicketStub eyebrow="ORDER SUMMARY · 购票清单" :code="`${count} TICKET${count > 1 ? 'S' : ''}`">
    <h1 class="show-header-card__title tf-display">{{ title }}</h1>
    <div class="show-header-card__meta">
      <span>{{ areaName }} · {{ place }}</span>
      <span class="tf-mono">{{ showTimeText }}</span>
    </div>

    <div v-if="seats.length" class="seat-info">
      <span class="seat-label">已选座位</span>
      <span class="seat-list">
        <span v-for="seat in seats" :key="seat.id" class="seat-item tf-mono">
          {{ seat.rowCode }}排{{ seat.colCode }}座 (¥{{ seat.price }})
        </span>
      </span>
    </div>

    <template #footer>
      <div class="show-header-card__foot">
        <div v-if="seats.length" class="show-header-card__price-tag tf-mono">
          共 <span class="count">{{ count }}</span> 张
        </div>
        <div v-else class="show-header-card__price-tag tf-mono">
          票档 <span class="price">¥{{ unitPrice }}</span>
          <span class="count"> × {{ count }} 张</span>
        </div>
        <div class="order-notice">按付款顺序配票，优先连座配票</div>
      </div>
    </template>
  </TfTicketStub>
</template>

<script setup lang="ts">
/**
 * 下单确认页顶部的演出信息卡。
 *
 * 下单页的展示卡，只负责演出信息与票价汇总；
 * 轮询、下单、观演人勾选留在父级，不混进来。
 */
import TfTicketStub from '@/components/ui/TfTicketStub.vue'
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
.show-header-card__title {
  font-size: var(--tf-text-section);
  font-weight: 600;
  margin: 0 0 10px;
  line-height: 1.25;
  letter-spacing: -0.02em;
  color: var(--tf-ink);
}

.show-header-card__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 24px;
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-2);
}

.show-header-card__foot {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.show-header-card__price-tag {
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-2);

  .price {
    font-size: 20px;
    font-weight: 600;
    color: var(--tf-stamp-text);
  }

  .count {
    font-weight: 600;
    color: var(--tf-ink);
  }
}

.seat-info {
  margin-top: 14px;
  padding: 10px 14px;
  background: var(--tf-paper-sunken);
  border-radius: var(--tf-radius-sm);
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: var(--tf-text-micro);
  flex-wrap: wrap;

  .seat-label {
    color: var(--tf-ink-3);
  }

  .seat-item {
    margin-right: 10px;
    font-weight: 500;
    color: var(--tf-ink);
  }
}

.order-notice {
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-3);
}

@media (max-width: 767px) {
  .show-header-card__title {
    font-size: 20px;
  }

  .show-header-card__meta {
    flex-direction: column;
    gap: 4px;
  }
}
</style>
