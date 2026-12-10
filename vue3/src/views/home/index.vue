<template>
  <div class="home-page">
    <HomeBanner :images="bannerImages" :categories="categories" />

    <HomeSkeleton v-if="loading" :sections="2" />

    <template v-else-if="hasData">
      <div class="home-sections">
        <HomeSection
          v-for="(item, idx) in sections"
          :key="item.categoryId"
          :category="item"
          :fallback="posterFallback"
          :section-index="String(idx + 1).padStart(2, '0')"
        />
      </div>
    </template>

    <div v-else class="empty-state-box">
      <TfEmpty
        icon="ticket"
        size="lg"
        title="当前暂无可售演出"
        description="您可以切换左上角城市，或进入分类大厅探索全国热门演出"
      >
        <template #action>
          <router-link to="/allType/index">
            <el-button type="primary" plain>浏览全部分类</el-button>
          </router-link>
        </template>
      </TfEmpty>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 首页。
 *
 * 只负责数据装配与三块组合，模板保持在一屏以内：
 * - HomeBanner   轮播 + 一级分类（分类图标从缺失的精灵图改为 Element Plus 图标）
 * - HomeSkeleton 首屏骨架（尺寸与真实卡片对齐，不再用内联 style 硬编码）
 * - HomeSection  单个分类分区（大卡 + 网格，缩略图补 lazy/宽高/兜底）
 * 取数走 composables/useHomePrograms。
 */
import { onMounted } from 'vue'
import posterFallback from '@/assets/section/ticketFlow-640.webp'
import HomeBanner from './components/HomeBanner.vue'
import HomeSection from './components/HomeSection.vue'
import HomeSkeleton from './components/HomeSkeleton.vue'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import { useHomePrograms } from '@/views/home/useHomePrograms'

// 默认展示现代演艺 Hero 横幅；后续接入运营多图轮播时传入对应 URL 数组即可
const bannerImages: string[] = []

const { loading, categories, sections, hasData, loadCategories } = useHomePrograms()

onMounted(() => {
  void loadCategories()
})
</script>

<style scoped lang="scss">
.home-page {
  width: 100%;
  padding-bottom: 48px;
  box-sizing: border-box;
  overflow-x: clip;
}

.home-sections {
  max-width: var(--tf-max-width);
  margin: 0 auto;
  padding: 0 var(--tf-grid-margin);
}

.empty-state-box {
  max-width: var(--tf-max-width);
  margin: 48px auto;
  padding: 64px 24px;
  border-top: 1px solid var(--tf-line);
  border-bottom: 1px solid var(--tf-line);
}

@media (max-width: 767px) {
  .home-page {
    padding-bottom: 24px;
  }

  .home-sections {
    padding: 0 16px;
  }

  .empty-state-box {
    margin: 24px 16px;
    padding: 40px 16px;
  }
}
</style>
