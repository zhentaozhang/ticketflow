<template>
  <div class="recommend-list" :class="{ 'recommend-list--card': card }">
    <div v-if="title" class="recommend-list__title">{{ title }}</div>

    <ul v-if="items.length" class="recommend-list__items">
      <li v-for="item in items" :key="item.id" class="recommend-item">
        <router-link :to="{ name: 'detail', params: { id: item.id } }" class="recommend-item__poster">
          <img
            :src="item.itemPicture"
            :alt="item.title"
            loading="lazy"
            decoding="async"
            width="72"
            height="96"
            @error="onImageError"
          />
        </router-link>

        <div class="recommend-item__info">
          <router-link :to="{ name: 'detail', params: { id: item.id } }" class="recommend-item__name">
            {{ item.title }}
          </router-link>
          <div class="recommend-item__venue">{{ item.place }}</div>
          <div class="recommend-item__venue">{{ formatDateWithWeekday(item.showTime, item.showWeekTime) }}</div>
          <div class="recommend-item__price tf-tabular">￥<strong>{{ item.minPrice }}</strong> 起</div>
        </div>
      </li>
    </ul>

    <TfEmpty v-else-if="!loading" size="sm" icon="ticket" title="暂无推荐演出" />
  </div>
</template>

<script setup lang="ts">
/**
 * 侧边栏推荐列表
 *
 * 「海报 + 标题 + 场馆 + 时间 + 起价」这段模板只在这里写一份：
 * allType 与 contentDetail 都用它，不要再各写一遍（连样式约 100 行 SCSS
 * 会几乎逐字重复，class 名还会混用 BEM 与非 BEM）。
 */
import { formatDateWithWeekday } from '@/utils/date'
import { onImageError } from '@/utils/image'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import type { ProgramItem } from '@/types/api'

interface Props {
  /** 推荐节目列表 */
  items: ProgramItem[]
  /** 面板标题，传空则不渲染标题栏 */
  title?: string
  /** 是否自带卡片外观（边框/圆角/底色）；嵌在已有卡片里时传 false */
  card?: boolean
  /** 加载中：不显示空态，避免请求途中闪一下「暂无推荐」 */
  loading?: boolean
}

withDefaults(defineProps<Props>(), {
  title: '为你推荐',
  card: true,
  loading: false,
})
</script>

<style scoped lang="scss">
.recommend-list {
  &--card {
    background: var(--tf-surface);
    border: 1px solid var(--tf-border);
    border-radius: var(--tf-radius-lg);
    padding: 20px 18px;
    box-shadow: var(--tf-shadow-sm);
  }

  &__title {
    font-size: 16px;
    font-weight: 700;
    color: var(--tf-text-primary);
    margin-bottom: 16px;
    padding-bottom: 10px;
    border-bottom: 1px solid var(--tf-border);
  }

  &__items {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
    gap: 16px;
  }
}

.recommend-item {
  display: flex;
  gap: 12px;

  &__poster {
    flex-shrink: 0;

    img {
      display: block;
      width: 72px;
      height: 96px;
      object-fit: cover;
      border-radius: var(--tf-radius-sm);
      border: 1px solid var(--tf-border);
      transition: transform 0.2s;

      &:hover {
        transform: scale(1.03);
      }
    }
  }

  &__info {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  &__name {
    font-size: 13px;
    font-weight: 600;
    color: var(--tf-text-primary);
    text-decoration: none;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    line-height: 1.4;

    &:hover {
      color: var(--tf-primary);
    }
  }

  &__venue {
    font-size: 12px;
    color: var(--tf-text-muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  &__price {
    font-size: 12px;
    color: var(--tf-primary);
    margin-top: auto;

    strong {
      font-size: 16px;
      font-weight: 700;
    }
  }
}
</style>
