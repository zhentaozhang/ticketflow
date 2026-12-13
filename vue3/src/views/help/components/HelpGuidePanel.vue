<template>
  <HelpPanel title="如何购票 (购票指南)" desc="只需 4 步，轻松开启您的美好演出之旅：">
    <div class="guide-steps">
      <div v-for="(step, i) in GUIDE_STEPS" :key="step.title" class="step-card">
        <div class="step-card__num">0{{ i + 1 }}</div>
        <div class="step-card__info">
          <h3 class="step-card__title">{{ step.title }}</h3>
          <p class="step-card__desc">{{ step.desc }}</p>
        </div>
      </div>
    </div>

    <div class="guide-tips">
      <h4>购票小贴士</h4>
      <ul>
        <li>热销演出建议提前登录并绑定实名观演人信息，以便抢票时快速提交。</li>
        <li>每笔订单的限购张数以演出详情页显示为准；实名制项目每张票需对应一位观演人证件。</li>
      </ul>
    </div>
  </HelpPanel>
</template>

<script setup lang="ts">
/** 帮助中心 - 购票指南。 */
import HelpPanel from './HelpPanel.vue'
import { GUIDE_STEPS } from '@/views/help/helpContent'
</script>

<style scoped lang="scss">
.guide-steps {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 32px;
}

.step-card {
  display: flex;
  gap: 16px;
  padding: 20px;
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-md);
  background: var(--tf-bg);

  &__num {
    font-size: var(--tf-text-2xl);
    font-weight: var(--tf-weight-bold);
    color: var(--tf-primary);
    line-height: 1.2;
    font-variant-numeric: tabular-nums;
  }

  &__title {
    margin: 0 0 6px;
    font-size: var(--tf-text-base);
    font-weight: var(--tf-weight-bold);
    color: var(--tf-text-primary);
  }

  &__desc {
    margin: 0;
    font-size: var(--tf-text-sm);
    color: var(--tf-text-secondary);
    line-height: var(--tf-leading-normal);
  }
}

.guide-tips {
  padding: 16px 20px;
  background: var(--tf-primary-light);
  border-radius: var(--tf-radius-md);

  h4 {
    margin: 0 0 8px;
    font-size: var(--tf-text-base);
    color: var(--tf-primary-text);
  }

  ul {
    margin: 0;
    padding-left: 18px;
    font-size: var(--tf-text-sm);
    color: var(--tf-text-secondary);
    line-height: var(--tf-leading-normal);
  }
}

@media (max-width: 767px) {
  .guide-steps {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
