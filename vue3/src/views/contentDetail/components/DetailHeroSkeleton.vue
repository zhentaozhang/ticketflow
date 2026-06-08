<template>
  <div class="box-detail detail-skeleton-box">
    <el-skeleton animated>
      <template #template>
        <div class="detail-hero-skeleton">
          <el-skeleton-item variant="image" class="poster-skeleton" />
          <div class="info-skeleton">
            <el-skeleton-item variant="h1" style="width: 70%; height: 32px; margin-bottom: 20px" />
            <el-skeleton-item variant="text" style="width: 45%; margin-bottom: 12px" />
            <el-skeleton-item variant="text" style="width: 50%; margin-bottom: 24px" />
            <div style="display: flex; gap: 12px; margin-bottom: 24px">
              <el-skeleton-item variant="button" style="width: 100px; height: 36px" />
              <el-skeleton-item variant="button" style="width: 100px; height: 36px" />
            </div>
            <el-skeleton-item variant="rect" style="width: 100%; height: 48px; border-radius: 8px" />
          </div>
        </div>
      </template>
    </el-skeleton>
  </div>
</template>

<script setup lang="ts">
/**
 * 详情页 Hero 骨架屏
 *
 * 骨架屏只是占位，与真实内容分开维护：它的 el-skeleton-item 嵌套有 20 行，
 * 混在真实内容模板里会掩盖结构。
 */
</script>

<style scoped lang="scss">
.box-detail {
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  border: 1px solid var(--tf-border);
  box-shadow: var(--tf-shadow-sm);
  padding: 28px 24px;
  margin-bottom: 24px;
  box-sizing: border-box;
  width: 100%;
  overflow: hidden;
}

.detail-hero-skeleton {
  display: flex;
  gap: 24px;
  width: 100%;
}

.poster-skeleton {
  width: 230px;
  height: 310px;
  border-radius: var(--tf-radius-md);
  flex-shrink: 0;
}

.info-skeleton {
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: center;
}

@media (max-width: 767px) {
  .detail-hero-skeleton {
    flex-direction: column;
  }

  .poster-skeleton {
    width: 100%;
    height: 200px;
  }
}
</style>
