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
          <!-- 地区只在 meta 行出现一次，标题不再重复城市 -->
          <div class="meta-line">
            <el-icon><Location /></el-icon>
            {{ item.areaName }} | {{ item.place }}
          </div>
          <div class="meta-line">
            <el-icon><Calendar /></el-icon>
            {{ formatDateWithWeekday(item.showTime, item.showWeekTime) }}
          </div>

          <div class="item-footer">
            <div class="price-range tf-tabular">
              <span class="price-symbol">￥</span><strong>{{ item.minPrice }}</strong><span v-if="item.maxPrice"> - {{ item.maxPrice }}</span> <span class="unit">元起</span>
            </div>
            <div class="item-actions">
              <el-tag type="success" size="small" round class="status-tag">售票中</el-tag>
              <router-link :to="{ name: 'detail', params: { id: item.id } }" class="buy-btn">
                抢票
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
    gap: 20px;
    padding: 16px;
    background: var(--tf-surface);
    border: 1px solid var(--tf-border);
    border-radius: var(--tf-radius-md);
  }

  ul {
    margin: 0;
    padding: 16px;
    list-style: none;
    display: flex;
    flex-direction: column;
    gap: 20px;

    li {
      display: flex;
      gap: 20px;
      padding: 16px;
      border-radius: var(--tf-radius-md);
      border: 1px solid var(--tf-border);
      background: var(--tf-surface);
      transition: all 0.25s;

      &:hover {
        box-shadow: var(--tf-shadow-md);
        border-color: var(--tf-primary-light);
        
        .poster-img {
          transform: scale(1.03);
        }
      }

      .poster-link {
        flex-shrink: 0;
        width: 140px;
        height: 186px;
        border-radius: var(--tf-radius-md);
        overflow: hidden;
        display: block;
        border: 1px solid var(--tf-border);

        .poster-img {
          width: 100%;
          height: 100%;
          object-fit: cover;
          transition: transform 0.3s ease;
        }
      }

      .item-info {
        flex: 1;
        min-width: 0;
        display: flex;
        flex-direction: column;
        gap: 8px;

        .item-title {
          font-size: 16px;
          font-weight: 700;
          line-height: 1.4;

          .title-link {
            color: var(--tf-text-primary);
            text-decoration: none;
            transition: color 0.2s;

            &:hover {
              color: var(--tf-primary-text);
            }
          }
        }

        .meta-line {
          display: flex;
          align-items: center;
          gap: 4px;
          font-size: 13px;
          color: var(--tf-text-secondary);
          overflow: hidden;
          white-space: nowrap;
          text-overflow: ellipsis;
        }

        .item-footer {
          margin-top: auto;
          display: flex;
          align-items: center;
          justify-content: space-between;
          padding-top: 12px;
          border-top: 1px dashed var(--tf-border);

          .price-range {
            font-size: 13px;
            color: var(--tf-text-secondary);

            .price-symbol {
              font-size: 14px;
              color: var(--tf-primary);
              font-weight: 700;
            }

            strong {
              font-size: 22px;
              color: var(--tf-primary);
              font-weight: 800;
            }

            .unit {
              font-size: 12px;
              color: var(--tf-text-muted);
            }
          }

          .item-actions {
            display: flex;
            align-items: center;
            gap: 10px;
            flex-shrink: 0;

            .buy-btn {
              display: inline-flex;
              align-items: center;
              white-space: nowrap;
              padding: 7px 16px;
              background: var(--tf-primary-strong);
              color: var(--tf-on-primary);
              font-size: var(--tf-text-sm);
              font-weight: 600;
              border-radius: var(--tf-radius-control);
              text-decoration: none;
              transition: background-color var(--tf-duration-fast) var(--tf-ease),
                transform var(--tf-duration-fast) var(--tf-ease);

              &:hover {
                background: var(--tf-primary-hover);
              }

              &:active {
                transform: scale(0.97);
              }
            }
          }
        }
      }
    }
  }
}

/*
 * 窄屏
 *
 * 卡片不能始终是「海报 140px + 文字」的横向两列：宽度不足时文字区只剩 ~160px，
 * 底部的价格与「抢票」按钮被挤到换行 —— 按钮里的「抢票 →」折成三行并溢出卡片。
 * 窄屏下卡片竖排（海报在上、信息在下），底部价格与按钮各占一行。
 */
@media (max-width: 767px) {
  .program-list ul {
    padding: 12px;
    gap: 14px;

    li {
      flex-direction: column;
      gap: 12px;
      padding: 12px;

      .poster-link {
        width: 100%;
        height: 180px;
      }

      .item-info {
        .item-footer {
          flex-wrap: wrap;
          gap: 10px;

          .item-actions {
            margin-left: auto;
          }
        }
      }
    }
  }
}
</style>
