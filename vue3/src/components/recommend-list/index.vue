<template>
  <div
    class="recommend-list"
    :class="{
      'recommend-list--card': card,
      'recommend-list--horizontal': horizontal,
    }"
  >
    <div v-if="title" class="recommend-list__title tf-display">{{ title }}</div>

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
          <div class="recommend-item__venue tf-mono">{{ formatDateWithWeekday(item.showTime, item.showWeekTime) }}</div>
          <div class="recommend-item__price">
            <TfPrice :value="item.minPrice" suffix="起" size="sm" />
          </div>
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
import TfPrice from '@/components/ui/TfPrice.vue'
import type { ProgramItem } from '@/types/api'

interface Props {
  /** 推荐节目列表 */
  items: ProgramItem[]
  /** 面板标题，传空则不渲染标题栏 */
  title?: string
  /** 是否自带卡片外观（边框/圆角/底色）；嵌在已有卡片里时传 false */
  card?: boolean
  /** 横向多列海报模式（用于分类页底部） */
  horizontal?: boolean
  /** 加载中：不显示空态，避免请求途中闪一下「暂无推荐」 */
  loading?: boolean
}

withDefaults(defineProps<Props>(), {
  title: '为你推荐',
  card: false,
  horizontal: false,
  loading: false,
})
</script>

<style scoped lang="scss">
.recommend-list {
  &--card {
    padding: 0;
  }

  &__title {
    font-size: 22px;
    font-weight: 600;
    color: var(--tf-ink);
    letter-spacing: -0.02em;
    margin-bottom: 20px;
    padding-bottom: 12px;
    border-bottom: 1px solid var(--tf-line);
  }

  &__items {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
  }

  &--horizontal {
    .recommend-list__items {
      display: grid;
      grid-template-columns: repeat(5, minmax(0, 1fr));
      gap: 24px;
    }

    .recommend-item {
      flex-direction: column;
      padding: 0;
      border-bottom: 0;
      gap: 10px;

      &__poster {
        width: 100%;
        aspect-ratio: 3 / 4;

        img {
          width: 100%;
          height: 100%;
        }
      }
    }
  }
}

.recommend-item {
  display: flex;
  gap: 14px;
  padding: 16px 0;
  border-bottom: 1px solid var(--tf-line);

  &:first-child {
    padding-top: 0;
  }

  &:last-child {
    border-bottom: 0;
  }

  &__poster {
    flex-shrink: 0;
    border-radius: var(--tf-radius-xs);
    overflow: hidden;
    background: var(--tf-paper-sunken);

    img {
      display: block;
      width: 68px;
      height: 92px;
      object-fit: cover;
      transition: transform var(--tf-dur-slow) var(--tf-ease);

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
    font-size: var(--tf-text-caption);
    font-weight: 600;
    color: var(--tf-ink);
    text-decoration: none;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    line-height: 1.4;
    transition: color var(--tf-dur-fast) var(--tf-ease);

    &:hover {
      color: var(--tf-stamp-text);
    }
  }

  &__venue {
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-3);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  &__price {
    margin-top: auto;
    padding-top: 6px;
  }
}

@media (max-width: 1024px) {
  .recommend-list--horizontal .recommend-list__items {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .recommend-list--horizontal .recommend-list__items {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 16px;
  }
}
</style>
