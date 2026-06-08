<template>
  <aside class="detail-sidebar">
    <!-- 服务保障卡片：徽标逻辑与下单页共用同一组件 -->
    <div class="service-card">
      <div class="service-card__header">
        <el-icon :size="18"><Lock /></el-icon>
        <span>服务说明与须知</span>
      </div>
      <div class="service-card__body">
        <ServiceBadges :detail-list="detailList" variant="inline" />
      </div>
    </div>

    <!-- 推荐列表：与 allType 侧栏共用 components/recommend-list -->
    <RecommendList :items="recommendList" title="为你推荐" :loading="loading" />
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
  width: 300px;
  flex-shrink: 0;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.service-card {
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-lg);
  padding: 18px 16px;
  box-shadow: var(--tf-shadow-sm);
  box-sizing: border-box;
  width: 100%;

  &__header {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 15px;
    font-weight: 700;
    color: var(--tf-text-primary);
    padding-bottom: 12px;
    border-bottom: 1px dashed var(--tf-border);
    margin-bottom: 14px;

    .el-icon {
      color: var(--tf-primary);
    }
  }

  &__body {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
}

@media (max-width: 991px) {
  .detail-sidebar {
    width: 100%;
    flex-direction: column;
  }
}
</style>
