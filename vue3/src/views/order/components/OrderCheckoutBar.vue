<template>
  <div class="checkout-bar">
    <div class="checkout-bar__terms">
      由于票品为特殊价票券，其背后承载的文化服务具有时效性、稀缺性等特征，一旦订购成功，不支持退换。
    </div>
    <div class="checkout-bar__actions">
      <div class="total-price">
        合计：<span class="currency">￥</span>
        <span class="amount">{{ total }}</span>
      </div>
      <el-button
        type="primary"
        size="large"
        class="submit-btn"
        :loading="loading"
        @click="emit('submit')"
      >
        提交订单
      </el-button>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 下单页 - 结算条（退换说明 + 合计 + 提交按钮）。
 *
 * 退换说明、合计与提交按钮放在一起，样式随组件一起走。
 */
interface Props {
  total: number | string
  loading?: boolean
}

withDefaults(defineProps<Props>(), { loading: false })

const emit = defineEmits<{ (e: 'submit'): void }>()
</script>

<style scoped lang="scss">
.checkout-bar {
  padding-top: 24px;
  border-top: 1px solid var(--tf-line-strong);
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 28px;

  &__terms {
    flex: 1;
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-3);
    line-height: 1.65;
  }

  &__actions {
    display: flex;
    align-items: center;
    gap: 24px;
  }
}

.total-price {
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
  white-space: nowrap;
  font-family: var(--tf-font-mono);
  font-variant-numeric: tabular-nums;

  .currency {
    font-size: 16px;
    color: var(--tf-stamp-text);
    font-weight: 600;
  }

  .amount {
    font-size: 32px;
    font-weight: 600;
    color: var(--tf-stamp-text);
    letter-spacing: -0.02em;
  }
}

.submit-btn {
  padding: 0 28px;
  font-size: var(--tf-text-body);
  font-weight: 500;
  height: 44px;
  border-radius: var(--tf-radius-sm);
}

@media (max-width: 767px) {
  .checkout-bar {
    flex-direction: column;
    align-items: stretch;
    gap: 16px;

    &__actions {
      justify-content: space-between;
    }
  }
}
</style>
