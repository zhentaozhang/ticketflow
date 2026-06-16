<template>
  <div class="home-skeleton">
    <div v-for="n in sections" :key="n" class="skeleton-section">
      <el-skeleton animated>
        <template #template>
          <div class="skeleton-header">
            <el-skeleton-item variant="rect" class="skeleton-title" />
            <el-skeleton-item variant="text" class="skeleton-more" />
          </div>
          <div class="skeleton-grid">
            <el-skeleton-item variant="image" class="skeleton-card-large" />
            <div class="skeleton-grid-right">
              <el-skeleton-item v-for="i in 3" :key="i" variant="rect" class="skeleton-card-small" />
            </div>
          </div>
        </template>
      </el-skeleton>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 首页首屏骨架屏。
 *
 * 首页骨架屏。尺寸收进样式并与 HomeSection 的真实卡片对齐
 * （210px 大卡 + 78×106 缩略图）：用内联 style 硬编码会和真实卡片对不上，
 * 加载完会明显跳一下。
 */
interface Props {
  /** 骨架分区数量，与首屏预期的分类数一致 */
  sections?: number
}

withDefaults(defineProps<Props>(), { sections: 2 })
</script>

<style scoped lang="scss">
.home-skeleton {
  margin-top: 32px;
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.skeleton-section {
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  padding: 24px;
  box-shadow: var(--tf-shadow-sm);
  border: 1px solid var(--tf-border);
}

.skeleton-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 20px;
}

.skeleton-title {
  width: 140px;
  height: 28px;
  border-radius: 6px;
}

.skeleton-more {
  width: 70px;
  height: 20px;
}

.skeleton-grid {
  display: grid;
  grid-template-columns: 210px minmax(0, 1fr);
  gap: 16px;
}

.skeleton-card-large {
  width: 100%;
  height: 360px;
  border-radius: var(--tf-radius-md);
}

.skeleton-grid-right {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.skeleton-card-small {
  height: 122px;
  border-radius: var(--tf-radius-md);
}

@media (max-width: 991px) {
  .skeleton-grid {
    grid-template-columns: 1fr;
  }

  .skeleton-card-large {
    height: 220px;
  }

  .skeleton-grid-right {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 767px) {
  .skeleton-section {
    padding: 16px;
  }

  .skeleton-grid-right {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
