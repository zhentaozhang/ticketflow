<template>
  <div class="box-detail">
    <div class="detail-hero">
      <!-- 海报图区 -->
      <div class="poster-box">
        <img
          :src="detailList.itemPicture || posterFallback"
          alt="海报"
          class="poster-img"
          @error="(e) => onImageError(e, posterFallback)"
        />
        <span v-if="isPreSell" class="poster-badge">预售中</span>
      </div>

      <!-- 详情与选购区 -->
      <div class="info-box">
        <div class="title-row">
          <span v-if="isElectronicTicket" class="tips-pill">
            <el-icon><Ticket /></el-icon>
            电子票
          </span>
          <h1 class="main-title">{{ detailList.title }}</h1>
        </div>

        <div class="meta-rows">
          <div class="meta-item">
            <el-icon><Calendar /></el-icon>
            <span class="meta-label">时间：</span>
            <span class="meta-value">{{ showTimeText || '演出时间待定' }}</span>
          </div>
          <div class="meta-item">
            <el-icon><Location /></el-icon>
            <span class="meta-label">场馆：</span>
            <span class="meta-value">{{ venueText }}</span>
          </div>
        </div>

        <!-- 预售须知 -->
        <div v-if="isPreSell" class="notice-banner">
          <div class="notice-banner__tag">
            <el-icon><Warning /></el-icon>
            预售提醒
          </div>
          <div class="notice-banner__content">
            <div>{{ detailList.preSellInstruction }}</div>
            <div class="sub-text">{{ detailList.importantNotice }}</div>
          </div>
        </div>

        <!-- 城市/场次在 meta-rows 已经展示过，这里不再重复 -->
        <div class="option-row">
          <span class="option-label">票档</span>
          <div class="option-content ticket-grid">
            <button
              v-for="(item, index) in ticketCategoryVoList"
              :key="item.id ?? index"
              type="button"
              class="ticket-chip"
              :class="{ 'ticket-chip--active': activeIndex === index }"
              :aria-pressed="activeIndex === index"
              @click="emit('select-ticket', item, index)"
            >
              <span class="price-text">{{ item.introduce }}</span>
            </button>
            <TfEmpty
              v-if="!ticketCategoryVoList.length"
              size="sm"
              icon="ticket"
              title="暂无可售票档"
              class="ticket-empty"
            />
          </div>
        </div>

        <div class="option-row">
          <span class="option-label">数量</span>
          <div class="option-content quantity-wrapper">
            <TfStepper
              :model-value="num"
              :min="1"
              :max="maxTickets"
              @update:model-value="emit('update:num', $event)"
            />
            <span class="num-limit">每笔订单限购 {{ maxTickets }} 张</span>
          </div>
        </div>

        <!-- 合计与购买按钮 -->
        <div class="checkout-bar">
          <div class="price-block tf-tabular">
            <span class="price-label">合计</span>
            <span class="price-symbol">￥</span>
            <span class="price-amount">{{ allPrice > 0 ? allPrice : '—' }}</span>
          </div>

          <div class="action-block">
            <button
              v-if="!canChooseSeat"
              type="button"
              class="buy-btn buy-btn--primary"
              :disabled="!hasTickets"
              @click="emit('buy')"
            >
              {{ hasTickets ? '立即购买' : '暂未开售' }}
            </button>
            <button
              v-else
              type="button"
              class="buy-btn buy-btn--accent"
              :disabled="!hasTickets"
              @click="emit('seat-buy')"
            >
              {{ hasTickets ? '选座购买' : '暂未开售' }}
            </button>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 详情页 Hero 卡片：海报 + 标题/时间/场馆 + 票档选择 + 数量 + 合计与购买。
 *
 * 只做「展示 + 抛事件」，票档选中状态由父组件持有（下单要用），数据加载留在父级。
 *
 * 海报兜底用调用方传进来的轻量占位，不复用首页 1MB banner。
 */
import { computed } from 'vue'
import { Calendar, Location, Ticket, Warning } from '@element-plus/icons-vue'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import TfStepper from '@/components/ui/TfStepper.vue'
import { formatDateWithWeekday } from '@/utils/date'
import { onImageError } from '@/utils/image'
import { codeIsOn } from '@/utils/code'
import { toPositiveInt } from '@/utils/number'
import type { ProgramDetailVo, TicketCategoryVo } from '@/types/api'

interface Props {
  detailList: ProgramDetailVo
  ticketCategoryVoList: TicketCategoryVo[]
  /** 已选中的票档下标 */
  activeIndex: number | string
  /** 购买数量 */
  num: number
  /** 合计金额（父组件的 computed，避免两处算法不一致） */
  allPrice: number
  /** 海报兜底图 */
  posterFallback: string
}

const props = defineProps<Props>()

const emit = defineEmits<{
  (e: 'select-ticket', item: TicketCategoryVo, index: number): void
  (e: 'update:num', value: number): void
  (e: 'buy'): void
  (e: 'seat-buy'): void
}>()

/**
 * 限购张数由后端下发（ProgramVo.perOrderLimitPurchaseCount）。
 * 6 只是接口缺失时的兜底值 —— 原来三处各自写死 6，运营改规则后
 * 前端仍然显示 6，用户按 6 张下单会被后端拒绝。
 */
const DEFAULT_MAX_TICKETS = 6
const maxTickets = computed<number>(() =>
  toPositiveInt(props.detailList.perOrderLimitPurchaseCount, DEFAULT_MAX_TICKETS),
)

const isElectronicTicket = computed<boolean>(() => codeIsOn(props.detailList.electronicDeliveryTicket))

const showTimeText = computed<string>(() =>
  formatDateWithWeekday(props.detailList.showTime, props.detailList.showWeekTime),
)

/**
 * ProgramVo.preSell / permitChooseSeat 都是 Integer（1是 0否），
 * JSON 里是数字。不能写 `=== '1'` / `!== '1'`，两处判定都恒为假：
 * 预售角标永不显示，主按钮永远走「立即购买」，允许选座的活动点不进座位页。
 */
const isPreSell = computed<boolean>(() => codeIsOn(props.detailList.preSell))
const canChooseSeat = computed<boolean>(() => codeIsOn(props.detailList.permitChooseSeat))
const hasTickets = computed<boolean>(() => props.ticketCategoryVoList.length > 0)
const venueText = computed<string>(() => {
  const parts = [props.detailList.areaName, props.detailList.place]
    .map((v) => String(v ?? '').trim())
    .filter(Boolean)
  return parts.length ? parts.join(' · ') : '场馆待定'
})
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

.detail-hero {
  display: flex;
  gap: 24px;
  width: 100%;
  box-sizing: border-box;
}

.poster-box {
  position: relative;
  width: 230px;
  height: 310px;
  flex-shrink: 0;

  .poster-img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    border-radius: var(--tf-radius-md);
    box-shadow: var(--tf-shadow-md);
    border: 1px solid var(--tf-border);
  }

  .poster-badge {
    position: absolute;
    top: 12px;
    left: 12px;
    padding: 4px 10px;
    background: var(--tf-primary-strong);
    color: var(--tf-on-primary);
    font-size: 12px;
    font-weight: 700;
    border-radius: var(--tf-radius-full);
  }
}

.info-box {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 16px;
  box-sizing: border-box;
}

.title-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;

  .tips-pill {
    flex-shrink: 0;
    display: inline-flex;
    align-items: center;
    gap: 4px;
    padding: 4px 10px;
    background: var(--tf-primary-light);
    color: var(--tf-primary-text);
    font-size: 12px;
    font-weight: 700;
    border-radius: var(--tf-radius-full);
    margin-top: 4px;
  }

  .main-title {
    margin: 0;
    font-size: 22px;
    font-weight: 700;
    line-height: 1.4;
    color: var(--tf-text-primary);
  }
}

.meta-rows {
  display: flex;
  flex-direction: column;
  gap: 8px;

  .meta-item {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 14px;
    color: var(--tf-text-secondary);

    .el-icon {
      color: var(--tf-primary);
      font-size: 16px;
    }

    .meta-label {
      color: var(--tf-text-muted);
    }

    .meta-value {
      color: var(--tf-text-primary);
      font-weight: 500;
    }
  }
}

.notice-banner {
  display: flex;
  gap: 12px;
  padding: 12px 16px;
  background: var(--tf-warning-soft);
  border: 1px solid var(--tf-warning-border);
  border-radius: var(--tf-radius-md);

  &__tag {
    flex-shrink: 0;
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-size: 12px;
    font-weight: 700;
    color: var(--tf-warning-text);
  }

  &__content {
    font-size: 12px;
    color: var(--tf-warning-strong);
    line-height: 1.5;

    .sub-text {
      color: var(--tf-warning-text);
      margin-top: 2px;
    }
  }
}

.option-row {
  display: flex;
  align-items: flex-start;
  gap: 16px;

  .option-label {
    flex-shrink: 0;
    width: 44px;
    font-size: 14px;
    color: var(--tf-text-muted);
    line-height: 32px;
  }

  .option-content {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 10px;
  }
}

.ticket-grid {
  flex-wrap: wrap;
}

.ticket-empty {
  width: 100%;
  background: var(--tf-surface-sunken);
  border-radius: var(--tf-radius-control);
  border: 1px dashed var(--tf-border);
}

.ticket-chip {
  padding: 8px 16px;
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-control);
  cursor: pointer;
  transition: border-color var(--tf-duration-fast) var(--tf-ease),
    background-color var(--tf-duration-fast) var(--tf-ease),
    transform var(--tf-duration-fast) var(--tf-ease);
  background: var(--tf-surface);
  font: inherit;
  color: inherit;

  &:active {
    transform: scale(0.97);
  }

  .price-text {
    font-size: var(--tf-text-base);
    color: var(--tf-text-primary);
    font-weight: 600;
  }

  &:hover {
    border-color: var(--tf-primary);
  }

  &--active {
    border-color: var(--tf-primary);
    background: var(--tf-primary-light);

    .price-text {
      color: var(--tf-primary-text);
    }
  }
}

.quantity-wrapper {
  gap: 12px;

  .num-limit {
    font-size: 12px;
    color: var(--tf-text-muted);
  }
}

.checkout-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-top: 4px;
  padding-top: 16px;
  border-top: 1px dashed var(--tf-border);

  .price-block {
    display: flex;
    align-items: baseline;
    gap: 2px;

    .price-label {
      font-size: 13px;
      color: var(--tf-text-muted);
      margin-right: 6px;
    }

    .price-symbol {
      font-size: 16px;
      color: var(--tf-primary);
      font-weight: 700;
    }

    .price-amount {
      font-size: 28px;
      font-weight: 800;
      color: var(--tf-primary);
      line-height: 1;
    }
  }

  .action-block {
    display: flex;
    gap: 12px;
  }
}

.buy-btn {
  min-width: 140px;
  height: 42px;
  padding: 0 24px;
  border: none;
  border-radius: var(--tf-radius-control);
  font-family: inherit;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color var(--tf-duration-fast) var(--tf-ease),
    transform var(--tf-duration-fast) var(--tf-ease);

  &--primary,
  &--accent {
    background: var(--tf-primary-strong);
    color: var(--tf-on-primary);

    &:hover:not(:disabled) {
      background: var(--tf-primary-hover);
    }

    &:active:not(:disabled) {
      transform: scale(0.97);
    }

    &:disabled {
      background: var(--tf-neutral-soft);
      color: var(--tf-text-muted);
      border: 1px solid var(--tf-border);
      cursor: not-allowed;
    }
  }
}

@media (max-width: 767px) {
  .detail-hero {
    flex-direction: column;
  }

  .poster-box {
    width: 100%;
    height: 240px;
  }

  .checkout-bar {
    flex-direction: column;
    align-items: stretch;

    .action-block {
      width: 100%;
    }

    .buy-btn {
      flex: 1;
    }
  }
}
</style>
