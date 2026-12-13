<template>
  <section class="home-section">
    <header class="section-head">
      <div class="section-head__left">
        <span v-if="sectionIndex" class="section-head__num tf-mono">{{ sectionIndex }}</span>
        <span v-if="sectionIndex" class="section-head__slash tf-mono" aria-hidden="true">/</span>
        <h2 class="section-head__title tf-display">{{ category.categoryName }}</h2>
        <span v-if="programs.length" class="section-head__count tf-mono">
          {{ programs.length }} 场
        </span>
      </div>
      <router-link
        :to="{ path: '/allType/index', query: { type: 1, name: category.categoryName, id: category.categoryId } }"
        class="section-head__more"
      >
        <span>查看全部</span>
        <span class="section-head__arrow" aria-hidden="true">→</span>
      </router-link>
    </header>

    <div v-if="programs.length" class="section-grid">
      <router-link :to="{ name: 'detail', params: { id: top.id } }" class="feature-poster">
        <div class="feature-poster__media">
          <img
            :src="top.itemPicture || fallback"
            :alt="top.title"
            loading="lazy"
            decoding="async"
            @error="(e) => onImageError(e, fallback)"
          />
        </div>
        <div class="feature-poster__body">
          <h3 class="feature-poster__title">{{ top.title }}</h3>
          <p class="feature-poster__meta">{{ top.place }} · {{ top.showTime }}</p>
          <div class="feature-poster__foot">
            <TfPrice :value="top.minPrice" suffix="起" size="lg" />
            <span class="feature-poster__cta">选座 →</span>
          </div>
        </div>
      </router-link>

      <div class="section-rows">
        <router-link
          v-for="item in rest"
          :key="item.id"
          :to="{ name: 'detail', params: { id: item.id } }"
          class="program-row"
        >
          <div class="program-row__thumb">
            <img
              :src="item.itemPicture || fallback"
              :alt="item.title"
              loading="lazy"
              decoding="async"
              @error="(e) => onImageError(e, fallback)"
            />
          </div>
          <div class="program-row__info">
            <h3 class="program-row__title">{{ item.title }}</h3>
            <p class="program-row__meta">{{ item.place }}</p>
            <p class="program-row__time tf-mono">{{ item.showTime }} {{ item.showWeekTime }}</p>
            <div class="program-row__foot">
              <TfPrice :value="item.minPrice" suffix="起" size="sm" />
              <span class="program-row__link">选座 →</span>
            </div>
          </div>
        </router-link>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
/**
 * 首页单个分类分区：左边 1 张主打大卡 + 右边其余节目的网格。
 *
 * 首页分区组件。缩略图必须带 lazy / 宽高 / 兜底，
 * 否则列表一多就是成片的 CLS 与裂图。
 */
import { computed } from 'vue'
import TfPrice from '@/components/ui/TfPrice.vue'
import { onImageError } from '@/utils/image'
import type { ProgramHomeCategory } from '@/types/api'

interface Props {
  category: ProgramHomeCategory
  /** 海报兜底图（由父级统一提供，避免每个分区各存一份地址） */
  fallback: string
  /** 章节编号，如 01 / 02 */
  sectionIndex?: string
}

const props = defineProps<Props>()

const programs = computed(() => props.category.programListVoList ?? [])
const top = computed(() => programs.value[0])
const rest = computed(() => programs.value.slice(1))
</script>

<style scoped lang="scss">
.home-section {
  margin-top: var(--tf-section-gap);
  width: 100%;
  box-sizing: border-box;
  content-visibility: auto;
  contain-intrinsic-size: auto 480px;

  &:first-child {
    margin-top: 64px;
  }
}

.section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--tf-line-strong);
  margin-bottom: 32px;
}

.section-head__left {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
}

.section-head__num {
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
  letter-spacing: 0.06em;
}

.section-head__slash {
  font-size: var(--tf-text-caption);
  color: var(--tf-line-strong);
}

.section-head__title {
  margin: 0;
  font-size: var(--tf-text-section);
  font-weight: 600;
  color: var(--tf-ink);
  line-height: 1.18;
  letter-spacing: -0.02em;
}

.section-head__count {
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-3);
  margin-left: 4px;
}

.section-head__more {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--tf-text-caption);
  font-weight: 500;
  color: var(--tf-ink-2);
  text-decoration: none;
  flex-shrink: 0;
  transition: color var(--tf-dur-fast) var(--tf-ease);

  &:hover {
    color: var(--tf-ink);

    .section-head__arrow {
      transform: translateX(3px);
    }
  }
}

.section-head__arrow {
  display: inline-block;
  transition: transform var(--tf-dur-fast) var(--tf-ease);
}

.section-grid {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  gap: 40px;
  align-items: start;
}

.feature-poster {
  display: flex;
  flex-direction: column;
  text-decoration: none;
  color: var(--tf-ink);
  transition: transform var(--tf-dur-base) var(--tf-ease);

  &:hover {
    transform: translateY(-2px);

    .feature-poster__media img {
      transform: scale(1.025);
    }

    .feature-poster__title {
      color: var(--tf-stamp-text);
    }

    .feature-poster__cta {
      color: var(--tf-ink);
    }
  }
}

.feature-poster__media {
  width: 100%;
  aspect-ratio: 3 / 4;
  border-radius: var(--tf-radius-xs);
  overflow: hidden;
  background: var(--tf-paper-sunken);

  img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
    transition: transform var(--tf-dur-slow) var(--tf-ease);
  }
}

.feature-poster__body {
  padding-top: 16px;
}

.feature-poster__title {
  margin: 0 0 8px;
  font-size: var(--tf-text-card);
  font-weight: 600;
  line-height: 1.38;
  color: var(--tf-ink);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  transition: color var(--tf-dur-fast) var(--tf-ease);
}

.feature-poster__meta {
  margin: 0 0 14px;
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.feature-poster__foot {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--tf-line);
}

.feature-poster__cta {
  font-size: var(--tf-text-caption);
  font-weight: 500;
  color: var(--tf-ink-2);
  transition: color var(--tf-dur-fast) var(--tf-ease);
}

.section-rows {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  align-content: start;
  gap: 0 32px;
  min-width: 0;
}

.program-row {
  display: flex;
  gap: 16px;
  padding: 20px 0;
  border-bottom: 1px solid var(--tf-line);
  text-decoration: none;
  color: var(--tf-ink);
  min-width: 0;
  transition: transform var(--tf-dur-base) var(--tf-ease);

  &:nth-child(-n + 2) {
    padding-top: 0;
  }

  &:hover {
    .program-row__thumb img {
      transform: scale(1.03);
    }

    .program-row__title {
      color: var(--tf-stamp-text);
    }

    .program-row__link {
      color: var(--tf-ink);
    }
  }
}

.program-row__thumb {
  flex-shrink: 0;
  width: 96px;
  aspect-ratio: 3 / 4;
  border-radius: var(--tf-radius-xs);
  overflow: hidden;
  background: var(--tf-paper-sunken);

  img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
    transition: transform var(--tf-dur-slow) var(--tf-ease);
  }
}

.program-row__info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.program-row__title {
  margin: 0 0 8px;
  font-size: var(--tf-text-body);
  font-weight: 600;
  line-height: 1.45;
  color: var(--tf-ink);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  transition: color var(--tf-dur-fast) var(--tf-ease);
}

.program-row__meta,
.program-row__time {
  margin: 0 0 4px;
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-3);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.program-row__foot {
  margin-top: auto;
  padding-top: 10px;
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.program-row__link {
  font-size: var(--tf-text-micro);
  font-weight: 500;
  color: var(--tf-ink-2);
  white-space: nowrap;
  transition: color var(--tf-dur-fast) var(--tf-ease);
}

@media (max-width: 1024px) {
  .section-grid {
    grid-template-columns: 240px minmax(0, 1fr);
    gap: 28px;
  }

  .section-rows {
    grid-template-columns: minmax(0, 1fr);
  }

  .program-row:nth-child(2) {
    padding-top: 20px;
  }
}

@media (max-width: 767px) {
  .home-section {
    margin-top: 56px;

    &:first-child {
      margin-top: 40px;
    }
  }

  .section-head {
    margin-bottom: 20px;
  }

  .section-head__title {
    font-size: 22px;
  }

  .section-grid {
    grid-template-columns: minmax(0, 1fr);
    gap: 24px;
  }

  .section-rows {
    grid-template-columns: minmax(0, 1fr);
  }

  .feature-poster {
    flex-direction: row;
    gap: 16px;
    padding-bottom: 20px;
    border-bottom: 1px solid var(--tf-line);
    min-width: 0;
  }

  .feature-poster__media {
    width: 112px;
    flex-shrink: 0;
  }

  .feature-poster__body {
    flex: 1;
    min-width: 0;
    padding-top: 0;
    display: flex;
    flex-direction: column;
  }

  .feature-poster__title {
    font-size: 16px;
  }

  .feature-poster__foot {
    margin-top: auto;
    border-top: 0;
    padding-top: 8px;
  }

  .program-row:first-child {
    padding-top: 0;
  }
}
</style>
