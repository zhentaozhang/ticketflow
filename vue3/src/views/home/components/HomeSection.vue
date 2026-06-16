<template>
  <section class="home-section">
    <div class="section-header">
      <div class="title-left">
        <span class="title-text">{{ category.categoryName }}</span>
      </div>
      <router-link
        :to="{ path: '/allType/index', query: { type: 1, name: category.categoryName, id: category.categoryId } }"
        class="more-pill"
      >
        查看全部 <el-icon><ArrowRight /></el-icon>
      </router-link>
    </div>

    <!-- 空分组直接不渲染整块，避免出现只有标题没有内容的分区 -->
    <div v-if="programs.length" class="box">
      <!-- 左侧主打大卡 -->
      <router-link :to="{ name: 'detail', params: { id: top.id } }" class="show-card show-card--large">
        <img
          :src="top.itemPicture || fallback"
          :alt="top.title"
          loading="lazy"
          decoding="async"
          @error="(e) => onImageError(e, fallback)"
        />
        <span class="rank-badge">TOP 1</span>
        <div class="show-card__overlay">
          <div class="show-card__tag">热门推荐</div>
          <div class="show-card__title">{{ top.title }}</div>
          <div class="show-card__meta">
            <span>{{ top.place }}</span>
          </div>
          <div class="show-card__price-row">
            <span class="price-symbol">￥</span>
            <span class="price-val">{{ top.minPrice }}</span>
            <span class="price-unit">起</span>
          </div>
        </div>
      </router-link>

      <!-- 右侧小卡网格 -->
      <div class="box-right">
        <router-link
          v-for="item in rest"
          :key="item.id"
          :to="{ name: 'detail', params: { id: item.id } }"
          class="show-card show-card--small"
        >
          <div class="show-card__thumb">
            <img
              :src="item.itemPicture || fallback"
              :alt="item.title"
              loading="lazy"
              decoding="async"
              @error="(e) => onImageError(e, fallback)"
            />
          </div>
          <div class="show-card__info">
            <div class="show-card__info-title">{{ item.title }}</div>
            <div class="show-card__info-meta">
              <el-icon><Location /></el-icon>
              <span>{{ item.place }}</span>
            </div>
            <div class="show-card__info-meta">
              <el-icon><Calendar /></el-icon>
              <span>{{ item.showTime }} {{ item.showWeekTime }}</span>
            </div>
            <div class="show-card__info-bottom">
              <div class="show-card__info-price tf-tabular">
                ￥<strong>{{ item.minPrice }}</strong> <span>起</span>
              </div>
              <span class="buy-pill">抢票</span>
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
import { ArrowRight, Calendar, Location } from '@element-plus/icons-vue'
import { onImageError } from '@/utils/image'
import type { ProgramHomeCategory } from '@/types/api'

interface Props {
  category: ProgramHomeCategory
  /** 海报兜底图（由父级统一提供，避免每个分区各存一份地址） */
  fallback: string
}

const props = defineProps<Props>()

const programs = computed(() => props.category.programListVoList ?? [])
const top = computed(() => programs.value[0])
const rest = computed(() => programs.value.slice(1))
</script>

<style scoped lang="scss">
.home-section {
  margin-top: 24px;
  padding: 24px;
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  border: 1px solid var(--tf-border);
  box-shadow: var(--tf-shadow-sm);
  box-sizing: border-box;
  width: 100%;
  overflow: hidden;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 18px;
  width: 100%;
  box-sizing: border-box;
}

.title-left {
  display: flex;
  align-items: center;
  gap: 10px;

  .title-accent-bar {
    width: 4px;
    height: 20px;
    background: var(--tf-primary);
    border-radius: 2px;
  }

  .title-text {
    font-size: 20px;
    font-weight: 700;
    color: var(--tf-text-primary);
  }

  .title-sub-tag {
    font-size: 12px;
    color: var(--tf-primary);
    background: var(--tf-primary-light);
    padding: 2px 8px;
    border-radius: var(--tf-radius-full);
    font-weight: 600;
  }
}

.more-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 13px;
  font-weight: 600;
  color: var(--tf-text-secondary);
  padding: 4px 12px;
  border-radius: var(--tf-radius-full);
  transition: all 0.2s;
  text-decoration: none;

  &:hover {
    color: var(--tf-primary);
    background: var(--tf-primary-light);
  }
}

.box {
  display: grid;
  grid-template-columns: 210px minmax(0, 1fr);
  gap: 16px;
  width: 100%;
  box-sizing: border-box;
}

.show-card--large {
  position: relative;
  display: block;
  width: 210px;
  height: 100%;
  min-height: 360px;
  border-radius: var(--tf-radius-md);
  overflow: hidden;
  text-decoration: none;
  box-shadow: var(--tf-shadow-sm);
  border: 1px solid var(--tf-border);
  transition: all 0.25s;
  box-sizing: border-box;

  img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
    transition: transform 0.3s;
  }

  .rank-badge {
    position: absolute;
    top: 10px;
    left: 10px;
    padding: 3px 8px;
    background: rgba(15, 23, 42, 0.85);
    color: #ffffff;
    font-size: 11px;
    font-weight: 800;
    border-radius: var(--tf-radius-sm);
  }

  .show-card__overlay {
    position: absolute;
    bottom: 0;
    left: 0;
    right: 0;
    padding: 16px 14px 14px;
    background: linear-gradient(180deg, rgba(0, 0, 0, 0) 0%, rgba(15, 23, 42, 0.92) 100%);
    color: #fff;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .show-card__tag {
    font-size: 11px;
    font-weight: 700;
    color: #ffb4a8;
  }

  .show-card__title {
    font-size: 14px;
    font-weight: 700;
    line-height: 1.4;
    overflow: hidden;
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
  }

  .show-card__meta {
    font-size: 12px;
    color: rgba(255, 255, 255, 0.8);
  }

  .show-card__price-row {
    margin-top: 2px;
    display: flex;
    align-items: baseline;
    color: #ffffff;

    .price-symbol {
      font-size: 13px;
      font-weight: 700;
    }

    .price-val {
      font-size: 20px;
      font-weight: 800;
    }

    .price-unit {
      font-size: 12px;
      color: rgba(255, 255, 255, 0.8);
      margin-left: 2px;
    }
  }

  &:hover {
    transform: translateY(-2px);
    box-shadow: var(--tf-shadow-md);

    img {
      transform: scale(1.03);
    }
  }
}

.box-right {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  width: 100%;
  min-width: 0;
  box-sizing: border-box;
}

.show-card--small {
  display: flex;
  gap: 8px;
  padding: 8px;
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-md);
  text-decoration: none;
  color: inherit;
  transition: all 0.25s;
  box-sizing: border-box;
  min-width: 0;
  overflow: hidden;

  &:hover {
    transform: translateY(-2px);
    box-shadow: var(--tf-shadow-md);
    border-color: var(--tf-primary);

    .buy-pill {
      background: var(--tf-primary);
      color: var(--tf-on-primary);
    }
  }

  .show-card__thumb {
    flex-shrink: 0;
    width: 78px;
    height: 106px;
    border-radius: var(--tf-radius-sm);
    overflow: hidden;
    border: 1px solid var(--tf-border);

    img {
      width: 100%;
      height: 100%;
      object-fit: cover;
      display: block;
    }
  }

  .show-card__info {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }

  .show-card__info-title {
    font-size: var(--tf-text-sm);
    font-weight: 600;
    color: var(--tf-text-primary);
    line-height: 1.4;
    overflow: hidden;
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
  }

  .show-card__info-meta {
    font-size: var(--tf-text-xs);
    color: var(--tf-text-secondary);
    display: flex;
    align-items: center;
    gap: 4px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;

    .el-icon {
      font-size: 12px;
      color: var(--tf-text-muted);
      flex-shrink: 0;
    }

    span {
      overflow: hidden;
      text-overflow: ellipsis;
    }
  }

  .show-card__info-bottom {
    margin-top: auto;
    display: flex;
    align-items: center;
    justify-content: space-between;
  }

  .show-card__info-price {
    font-size: var(--tf-text-xs);
    color: var(--tf-primary);

    strong {
      font-size: var(--tf-text-md);
      font-weight: 700;
    }

    span {
      font-size: var(--tf-text-xs);
      color: var(--tf-text-muted);
    }
  }

  .buy-pill {
    font-size: var(--tf-text-xs);
    font-weight: 600;
    color: var(--tf-primary-text);
    background: var(--tf-primary-light);
    padding: 3px 10px;
    border-radius: var(--tf-radius-sm);
    transition: background-color var(--tf-duration-fast) var(--tf-ease),
      color var(--tf-duration-fast) var(--tf-ease);
    white-space: nowrap;
  }
}

@media (max-width: 991px) {
  .box {
    grid-template-columns: 1fr;
  }

  .show-card--large {
    width: 100%;
    height: 220px;
    min-height: 220px;
  }

  .box-right {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 767px) {
  .home-section {
    padding: 16px;
  }

  .box-right {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
