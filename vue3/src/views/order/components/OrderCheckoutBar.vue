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
  margin-top: 12px;
  padding-top: 24px;
  border-top: 1px solid var(--tf-border);
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 32px;

  &__terms {
    flex: 1;
    font-size: 12px;
    color: var(--tf-text-secondary);
    line-height: 1.6;
  }

  &__actions {
    display: flex;
    align-items: center;
    gap: 24px;
  }
}

.total-price {
  font-size: 14px;
  color: var(--tf-text-primary);
  white-space: nowrap;

  .currency {
    color: var(--tf-primary);
    font-weight: 700;
  }

  .amount {
    font-size: 28px;
    font-weight: 700;
    color: var(--tf-primary);
  }
}

.submit-btn {
  padding: 0 36px;
  font-size: 16px;
  font-weight: 600;
  height: 48px;
  border-radius: var(--tf-radius-full);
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
