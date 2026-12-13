<template>
  <HelpPanel title="退换票服务说明">
    <div class="policy-alert">
      <el-icon><WarningFilled /></el-icon>
      <span>{{ REFUND_NOTICE }}</span>
    </div>

    <div class="policy-sections">
      <div v-for="item in REFUND_SECTIONS" :key="item.heading" class="policy-item">
        <h3>{{ item.heading }}</h3>
        <p>{{ item.body }}</p>
      </div>
    </div>
  </HelpPanel>
</template>

<script setup lang="ts">
/** 帮助中心 - 退换票说明。正文移到 data/help.ts，组件只负责排版。 */
import { WarningFilled } from '@element-plus/icons-vue'
import HelpPanel from './HelpPanel.vue'
import { REFUND_NOTICE, REFUND_SECTIONS } from '@/views/help/helpContent'
</script>

<style scoped lang="scss">
.policy-alert {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 14px 18px;
  background: var(--tf-warning-soft);
  border: 1px solid var(--tf-warning-border);
  border-radius: var(--tf-radius-md);
  color: var(--tf-text-primary);
  font-size: var(--tf-text-sm);
  font-weight: var(--tf-weight-medium);
  margin-bottom: 24px;
}

.policy-sections {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.policy-item {
  h3 {
    margin: 0 0 8px;
    font-size: var(--tf-text-base);
    font-weight: var(--tf-weight-bold);
    color: var(--tf-text-primary);
  }

  p {
    margin: 0;
    font-size: var(--tf-text-base);
    color: var(--tf-text-secondary);
    line-height: var(--tf-leading-relaxed);
    white-space: pre-line;
  }
}
</style>
