<template>
  <div class="program-list">
    <div v-if="loading" class="program-state">
      <el-skeleton :rows="3" animated />
      <el-skeleton :rows="3" animated />
    </div>

    <TfEmpty
      v-else-if="!list.length"
      icon="search"
      title="没有找到符合条件的演出"
      description="试试切换城市、放宽时间范围或更换搜索关键词"
    />

    <ul v-else>
      <li v-for="item in list" :key="item.id">
        <router-link :to="{ name: 'detail', params: { id: item.id } }" class="poster-link">
          <img
            :src="item.itemPicture"
            alt=""
            class="poster-img"
            loading="lazy"
            decoding="async"
            width="180"
            height="240"
            @error="onImageError"
          />
        </router-link>
        <div class="item-info">
          <div class="item-title">
            <router-link :to="{ name: 'detail', params: { id: item.id } }" class="title-link" v-if="titleIsShow">
              {{ item.title }}
            </router-link>
            <router-link :to="{ name: 'detail', params: { id: item.id } }" class="title-link" v-else v-html="sanitizeHighlightHtml(item.title)" />
          </div>
          <div class="meta-line" v-if="titleIsShow">艺人：{{ item.actor }}</div>
          <div class="meta-line" v-else><span>艺人：</span><span v-html="sanitizeHighlightHtml(item.actor)"></span></div>
          <!-- 地区只在 meta 行出现一次，标题不重复显示城市 -->
          <div class="meta-line">
            <el-icon><Location /></el-icon>
            {{ item.areaName }} | {{ item.place }}
          </div>
          <div class="meta-line">
            <el-icon><Calendar /></el-icon>
            {{ formatDateWithWeekday(item.showTime, item.showWeekTime) }}
          </div>

          <div class="item-footer">
            <div class="price-range">
              <TfPrice :value="item.minPrice" :suffix="item.maxPrice ? `- ${item.maxPrice} 元` : '起'" size="lg" />
            </div>
            <div class="item-actions">
              <TfStatus label="售票中" tone="success" />
              <router-link :to="{ name: 'detail', params: { id: item.id } }" class="buy-link">
                选座 →
              </router-link>
            </div>
          </div>
        </div>
      </li>
    </ul>
    <pagination
      v-show="total > 0"
      :total="total"
      v-model:page="queryParams.pageNum"
      :limit="queryParams.pageSize"
      @pagination="handlePagination"
    />
  </div>
</template>

<script setup lang="ts">
import { formatDateWithWeekday } from '@/utils/date'
import { onImageError } from "@/utils/image"
import { Calendar, Location } from '@element-plus/icons-vue'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import TfPrice from '@/components/ui/TfPrice.vue'
import TfStatus from '@/components/ui/TfStatus.vue'

import type { ProgramItem } from '@/types/api'

interface Props {
  list: ProgramItem[]
  total: number
  titleIsShow?: boolean
  queryParams: { pageNum: number; pageSize: number }
  /** 请求中：优先展示骨架，避免空白列表被误读成「没有结果」 */
  loading?: boolean
}

withDefaults(defineProps<Props>(), {
  titleIsShow: true,
  loading: false,
})

const emit = defineEmits<{ (e: 'pagination'): void }>()

function handlePagination() {
  emit('pagination')
}

function sanitizeHighlightHtml(content: string | undefined): string {
  if (!content) return ''
  const escaped = content
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
  return escaped
    .replace(/&lt;em&gt;/g, '<em>')
    .replace(/&lt;\/em&gt;/g, '</em>')
}
</script>

<style scoped lang="scss">
.program-list {
  .program-state {
    display: flex;
    flex-direction: column;
    gap: 24px;
    padding: 28px 0;
  }

  ul {
    margin: 0;
    padding: 0;
    list-style: none;
    display: flex;
    flex-direction: column;

    li {
      display: flex;
      gap: 24px;
      padding: 24px 0;
      border-bottom: 1px solid var(--tf-line);
      background: transparent;
      content-visibility: auto;
      contain-intrinsic-size: auto 210px;
      transition: background-color var(--tf-dur-fast) var(--tf-ease);

      &:hover {
        .poster-img {
          transform: scale(1.03);
        }

        .title-link {
          color: var(--tf-stamp-text);
        }

        .buy-link {
          color: var(--tf-ink);
        }
      }

      .poster-link {
        flex-shrink: 0;
        width: 120px;
        height: 160px;
        border-radius: var(--tf-radius-xs);
        overflow: hidden;
        display: block;
        background: var(--tf-paper-sunken);

        .poster-img {
          width: 100%;
          height: 100%;
          object-fit: cover;
          display: block;
          transition: transform var(--tf-dur-slow) var(--tf-ease);
        }
      }

      .item-info {
        flex: 1;
        min-width: 0;
        display: flex;
        flex-direction: column;
        gap: 6px;

        .item-title {
          font-size: var(--tf-text-lead);
          font-weight: 600;
          line-height: 1.4;

          .title-link {
            color: var(--tf-ink);
            text-decoration: none;
            transition: color var(--tf-dur-fast) var(--tf-ease);
          }
        }

        .meta-line {
          display: flex;
          align-items: center;
          gap: 6px;
          font-size: var(--tf-text-caption);
          color: var(--tf-ink-3);
          overflow: hidden;
          white-space: nowrap;
          text-overflow: ellipsis;

          .el-icon {
            font-size: 13px;
            flex-shrink: 0;
          }
        }

        .item-footer {
          margin-top: auto;
          display: flex;
          align-items: baseline;
          justify-content: space-between;
          gap: 16px;
          padding-top: 12px;

          .item-actions {
            display: flex;
            align-items: center;
            gap: 18px;
            flex-shrink: 0;
          }

          .buy-link {
            font-size: var(--tf-text-caption);
            font-weight: 500;
            color: var(--tf-ink-2);
            text-decoration: none;
            white-space: nowrap;
            transition: color var(--tf-dur-fast) var(--tf-ease);
          }
        }
      }
    }
  }
}

@media (max-width: 767px) {
  .program-list ul li {
    gap: 16px;
    padding: 18px 0;

    .poster-link {
      width: 92px;
      height: 124px;
    }

    .item-info {
      .item-title {
        font-size: var(--tf-text-body);
      }

      .item-footer {
        flex-wrap: wrap;
        gap: 10px;
      }
    }
  }
}
</style>
