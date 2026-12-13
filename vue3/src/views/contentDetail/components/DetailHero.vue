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

      <div class="info-box">
        <div class="title-block">
          <div class="title-eyebrow">
            <span v-if="isElectronicTicket" class="tf-label">E-TICKET · 电子票</span>
            <span v-if="isPreSell" class="presell-flag tf-mono">预售中</span>
          </div>
          <h1 class="main-title tf-display">{{ detailList.title }}</h1>
        </div>

        <dl class="meta-rows">
          <div class="meta-item">
            <dt class="meta-label">时间</dt>
            <dd class="meta-value tf-mono">{{ showTimeText || '演出时间待定' }}</dd>
          </div>
          <div class="meta-item">
            <dt class="meta-label">场馆</dt>
            <dd class="meta-value">{{ venueText }}</dd>
          </div>
        </dl>

        <div v-if="isPreSell" class="notice-banner">
          <div class="notice-banner__tag">预售提醒</div>
          <div class="notice-banner__content">
            <div>{{ detailList.preSellInstruction }}</div>
            <div class="sub-text">{{ detailList.importantNotice }}</div>
          </div>
        </div>

        <div class="option-block">
          <span class="option-label tf-label">选择票档 · TIER</span>
          <div class="ticket-rows">
            <button
              v-for="(item, index) in ticketCategoryVoList"
              :key="item.id ?? index"
              type="button"
              class="ticket-row"
              :class="{ 'ticket-row--active': activeIndex === index }"
              :aria-pressed="activeIndex === index"
              @click="emit('select-ticket', item, index)"
            >
              <span class="ticket-row__name">{{ item.introduce }}</span>
              <span class="ticket-row__price tf-mono">¥{{ item.price }}</span>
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
          <span class="option-label tf-label">数量</span>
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

        <div class="checkout-bar">
          <div class="price-block tf-tabular">
            <span class="price-label">合计</span>
            <span class="price-symbol">¥</span>
            <span class="price-amount tf-mono">{{ allPrice > 0 ? allPrice : '—' }}</span>
          </div>

          <div class="action-block">
            <button
              v-if="!canChooseSeat"
              type="button"
              class="tf-btn tf-btn--stamp tf-btn--lg buy-cta"
              :disabled="!hasTickets"
              @click="emit('buy')"
            >
              {{ hasTickets ? '立即购买' : '暂未开售' }}
            </button>
            <button
              v-else
              type="button"
              class="tf-btn tf-btn--stamp tf-btn--lg buy-cta"
              :disabled="!hasTickets"
              @click="emit('seat-buy')"
            >
              {{ hasTickets ? '选座购买 →' : '暂未开售' }}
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
  padding-bottom: 44px;
  margin-bottom: 40px;
  border-bottom: 1px solid var(--tf-line-strong);
  box-sizing: border-box;
  width: 100%;
}

.detail-hero {
  display: flex;
  gap: 36px;
  width: 100%;
  box-sizing: border-box;
  align-items: flex-start;
}

.poster-box {
  position: relative;
  width: 280px;
  aspect-ratio: 3 / 4;
  flex-shrink: 0;
  border-radius: var(--tf-radius-xs);
  overflow: hidden;
  background: var(--tf-paper-sunken);

  .poster-img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }

  .poster-badge {
    position: absolute;
    top: 12px;
    left: 12px;
    padding: 3px 8px;
    background: var(--tf-stamp);
    color: var(--tf-on-stamp);
    font-size: var(--tf-text-label);
    font-weight: 600;
    letter-spacing: 0.06em;
    border-radius: var(--tf-radius-xs);
  }
}

.info-box {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 22px;
}

.title-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.title-eyebrow {
  display: flex;
  align-items: center;
  gap: 12px;
}

.presell-flag {
  font-size: var(--tf-text-label);
  font-weight: 600;
  color: var(--tf-stamp-text);
  letter-spacing: 0.08em;
}

.main-title {
  margin: 0;
  font-size: var(--tf-text-page);
  font-weight: 600;
  line-height: 1.22;
  letter-spacing: -0.02em;
  color: var(--tf-ink);
}

.meta-rows {
  margin: 0;
  border-top: 1px solid var(--tf-line);
  border-bottom: 1px solid var(--tf-line);

  .meta-item {
    display: grid;
    grid-template-columns: 56px minmax(0, 1fr);
    gap: 12px;
    padding: 12px 0;
    border-bottom: 1px solid var(--tf-line);
    font-size: var(--tf-text-caption);

    &:last-child {
      border-bottom: 0;
    }
  }

  .meta-label {
    color: var(--tf-ink-3);
    font-weight: 500;
  }

  .meta-value {
    margin: 0;
    color: var(--tf-ink);
    font-weight: 500;
  }
}

.notice-banner {
  display: flex;
  gap: 14px;
  padding: 12px 16px;
  background: var(--tf-paper-sunken);
  border-left: 2px solid var(--tf-warning);

  &__tag {
    flex-shrink: 0;
    font-size: var(--tf-text-micro);
    font-weight: 600;
    color: var(--tf-warning-text);
  }

  &__content {
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-2);
    line-height: 1.6;

    .sub-text {
      color: var(--tf-ink-3);
      margin-top: 2px;
    }
  }
}

.option-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.ticket-rows {
  display: flex;
  flex-direction: column;
  border-top: 1px solid var(--tf-line);
}

.ticket-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  width: 100%;
  padding: 12px 14px;
  border: 0;
  border-bottom: 1px solid var(--tf-line);
  border-left: 2px solid transparent;
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: background-color var(--tf-dur-fast) var(--tf-ease),
    border-color var(--tf-dur-fast) var(--tf-ease);

  &__name {
    font-size: var(--tf-text-body);
    color: var(--tf-ink-2);
  }

  &__price {
    font-size: var(--tf-text-body);
    font-weight: 600;
    color: var(--tf-ink);
    flex-shrink: 0;
  }

  &:hover:not(&--active) {
    background: var(--tf-paper-sunken);
  }

  &--active {
    background: var(--tf-paper-sunken);
    border-left-color: var(--tf-ink);

    .ticket-row__name {
      color: var(--tf-ink);
      font-weight: 600;
    }

    .ticket-row__price {
      color: var(--tf-stamp-text);
    }
  }
}

.ticket-empty {
  width: 100%;
  padding: 16px 0;
}

.option-row {
  display: flex;
  align-items: center;
  gap: 16px;

  .option-content {
    display: flex;
    align-items: center;
    gap: 14px;
    flex-wrap: wrap;
  }
}

.num-limit {
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-3);
}

.checkout-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  padding-top: 22px;
  border-top: 1px solid var(--tf-line-strong);

  .price-block {
    display: flex;
    align-items: baseline;
    gap: 3px;

    .price-label {
      font-size: var(--tf-text-caption);
      color: var(--tf-ink-3);
      margin-right: 8px;
    }

    .price-symbol {
      font-size: 18px;
      color: var(--tf-stamp-text);
      font-weight: 600;
    }

    .price-amount {
      font-size: 38px;
      font-weight: 600;
      color: var(--tf-stamp-text);
      line-height: 1;
      letter-spacing: -0.02em;
    }
  }

  .buy-cta {
    min-width: 168px;
  }
}

@media (max-width: 767px) {
  .detail-hero {
    flex-direction: column;
    gap: 24px;
  }

  .poster-box {
    width: 180px;
  }

  .main-title {
    font-size: 26px;
  }

  .checkout-bar {
    flex-direction: column;
    align-items: stretch;

    .buy-cta {
      width: 100%;
    }
  }
}
</style>
