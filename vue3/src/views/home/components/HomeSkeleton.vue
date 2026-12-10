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
  max-width: var(--tf-max-width);
  margin: 64px auto 0;
  padding: 0 var(--tf-grid-margin);
  display: flex;
  flex-direction: column;
  gap: 64px;
}

.skeleton-section {
  padding: 0;
}

.skeleton-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--tf-line);
  margin-bottom: 32px;
}

.skeleton-title {
  width: 180px;
  height: 28px;
  border-radius: var(--tf-radius-xs);
}

.skeleton-more {
  width: 72px;
  height: 18px;
}

.skeleton-grid {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  gap: 40px;
}

.skeleton-card-large {
  width: 100%;
  height: 373px;
  border-radius: var(--tf-radius-xs);
}

.skeleton-grid-right {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  align-content: start;
  gap: 24px 32px;
}

.skeleton-card-small {
  height: 128px;
  border-radius: var(--tf-radius-xs);
}

@media (max-width: 991px) {
  .skeleton-grid {
    grid-template-columns: 1fr;
  }

  .skeleton-card-large {
    height: 220px;
  }
}

@media (max-width: 767px) {
  .home-skeleton {
    padding: 0 16px;
    margin-top: 40px;
  }

  .skeleton-grid-right {
    grid-template-columns: 1fr;
  }
}
</style>
