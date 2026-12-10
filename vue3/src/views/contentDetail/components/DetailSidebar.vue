<template>
  <aside class="detail-sidebar">
    <div class="service-card">
      <div class="service-card__header tf-display">
        <span>服务说明与须知</span>
      </div>
      <div class="service-card__body">
        <ServiceBadges :detail-list="detailList" variant="inline" />
      </div>
    </div>

    <RecommendList :items="recommendList" title="为你推荐" :card="false" :loading="loading" />
  </aside>
</template>

<script setup lang="ts">
/**
 * 详情页右侧栏：服务说明 + 推荐列表。
 *
 * 服务说明与推荐列表。注意不要在这里再写 `.service-item / .service-badge`
 * 样式：服务徽标已由 ServiceBadges 组件自带 scoped 样式接管，
 * 写在父级只会是永远命中不到的死样式。
 */
import { Lock } from '@element-plus/icons-vue'
import ServiceBadges from '@/components/service-badges/index.vue'
import RecommendList from '@/components/recommend-list/index.vue'
import type { ProgramDetailVo, ProgramItem } from '@/types/api'

interface Props {
  detailList: ProgramDetailVo
  recommendList: ProgramItem[]
  loading?: boolean
}

withDefaults(defineProps<Props>(), { loading: false })
</script>

<style scoped lang="scss">
.detail-sidebar {
  width: 288px;
  flex-shrink: 0;
  padding-left: 32px;
  border-left: 1px solid var(--tf-line);
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: 44px;
}

.service-card {
  width: 100%;

  &__header {
    font-size: 20px;
    font-weight: 600;
    letter-spacing: -0.02em;
    color: var(--tf-ink);
    padding-bottom: 12px;
    border-bottom: 1px solid var(--tf-line);
    margin-bottom: 16px;
  }

  &__body {
    display: flex;
    flex-direction: column;
  }
}

@media (max-width: 991px) {
  .detail-sidebar {
    width: 100%;
    padding-left: 0;
    padding-top: 32px;
    border-left: 0;
    border-top: 1px solid var(--tf-line-strong);
  }
}
</style>
