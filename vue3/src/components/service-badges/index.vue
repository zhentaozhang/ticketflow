<template>
  <div class="service-badges" :class="`service-badges--${variant}`">
    <div v-for="badge in visibleBadges" :key="badge.key" class="service-badge-row">
      <span class="service-badge" :class="badge.tone">
        <span class="service-badge__dot" aria-hidden="true" />
        {{ badge.text }}
      </span>
      <div v-if="showExplain && badge.explain" class="service-badge-desc">
        {{ badge.explain }}
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { CircleCheck, CircleClose, Document, Iphone, Ticket, User, UserFilled } from '@element-plus/icons-vue'
import type { ProgramDetailVo } from '@/types/api'
import { codeEquals, codeIsOn } from '@/utils/code'

/**
 * 服务说明徽标
 *
 * 详情页与下单页共用这一份「退改 / 实名 / 选座 / 票介质 / 发票」判断。
 * 判断必须用 hasValue 而不是 `!== ''` 或 `!= ''`：detailList 还是空对象 `{}` 时
 * `undefined !== ''` 为 true，会提前渲染出错误的徽标。
 *
 * 这里统一成一个组件：
 * - 用 hasValue 明确判断「后端确实下发了这个字段」
 * - 徽标文案与色调集中定义，两处调用不会漂移
 */
const props = withDefaults(
  defineProps<{
    detailList: ProgramDetailVo
    /** inline: 详情页侧栏紧凑样式；card: 下单页横排样式 */
    variant?: 'inline' | 'card'
    /** 是否展示后端下发的额外说明文字 */
    showExplain?: boolean
  }>(),
  {
    variant: 'inline',
    showExplain: true,
  },
)

/** 后端未下发 / 下发了空串都视为「无此项」，不再凭空渲染徽标 */
function hasValue(value: unknown): boolean {
  return value !== undefined && value !== null && value !== ''
}

interface Badge {
  key: string
  text: string
  tone: string
  icon: unknown
  explain?: string
}

const visibleBadges = computed<Badge[]>(() => {
  const d = props.detailList || {}
  const badges: Badge[] = []

  if (hasValue(d.permitRefund)) {
    const value = d.permitRefund
    badges.push({
      key: 'permitRefund',
      text: codeEquals(value, 0) ? '不支持退' : codeEquals(value, 1) ? '条件退' : '全部退',
      tone: codeEquals(value, 0) ? 'service-badge--warn' : 'service-badge--success',
      icon: codeEquals(value, 0) ? CircleClose : CircleCheck,
      explain: d.refundExplain,
    })
  }

  if (hasValue(d.relNameTicketEntrance)) {
    const isRealName = codeIsOn(d.relNameTicketEntrance)
    badges.push({
      key: 'relNameTicketEntrance',
      text: isRealName ? '实名购票和入场' : '不实名购票和入场',
      tone: isRealName ? 'service-badge--success' : 'service-badge--info',
      icon: isRealName ? UserFilled : User,
      explain: d.relNameTicketEntranceExplain,
    })
  }

  if (hasValue(d.permitChooseSeat)) {
    const canChooseSeat = codeIsOn(d.permitChooseSeat)
    badges.push({
      key: 'permitChooseSeat',
      text: canChooseSeat ? '支持选座' : '不支持选座',
      tone: canChooseSeat ? 'service-badge--success' : 'service-badge--info',
      icon: Ticket,
      explain: d.chooseSeatExplain,
    })
  }

  if (hasValue(d.electronicDeliveryTicket)) {
    const value = d.electronicDeliveryTicket
    badges.push({
      key: 'electronicDeliveryTicket',
      text: codeEquals(value, 0) ? '无票' : codeEquals(value, 1) ? '电子票' : '快递票',
      tone: 'service-badge--success',
      icon: Iphone,
      explain: d.electronicDeliveryTicketExplain,
    })
  }

  if (hasValue(d.electronicInvoice)) {
    const isElectronic = codeIsOn(d.electronicInvoice)
    badges.push({
      key: 'electronicInvoice',
      text: isElectronic ? '电子发票' : '纸质发票',
      tone: 'service-badge--success',
      icon: Document,
      explain: d.electronicInvoiceExplain,
    })
  }

  return badges.map((badge) => {
    // 后端的 explain 经常只是把徽标文案再说一遍（「电子票」/「电子票」）。
    // 完全相同的说明不再渲染，避免徽标行变成同义句堆叠。
    const explain = badge.explain?.trim()
    return explain && explain !== badge.text ? { ...badge, explain } : { ...badge, explain: undefined }
  })
})
</script>

<style scoped lang="scss">
.service-badges {
  display: flex;
  flex-direction: column;
}

.service-badges--card {
  flex-direction: row;
  flex-wrap: wrap;
  gap: 8px 16px;

  .service-badge-row {
    padding: 0;
    border-bottom: 0;
  }
}

.service-badge-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 0;
  border-bottom: 1px solid var(--tf-line);

  &:first-child {
    padding-top: 0;
  }

  &:last-child {
    border-bottom: 0;
    padding-bottom: 0;
  }
}

.service-badge {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: var(--tf-text-caption);
  font-weight: 500;
  line-height: 1.4;
  color: var(--tf-ink);
  white-space: nowrap;
}

.service-badge__dot {
  width: 6px;
  height: 6px;
  border-radius: var(--tf-radius-pill);
  flex-shrink: 0;
  background: var(--tf-ink-3);
}

.service-badge--success .service-badge__dot {
  background: var(--tf-success);
}

.service-badge--warn .service-badge__dot {
  background: var(--tf-warning);
}

.service-badge--info .service-badge__dot {
  background: var(--tf-ink-3);
}

.service-badge-desc {
  padding-left: 14px;
  font-size: var(--tf-text-micro);
  line-height: 1.6;
  color: var(--tf-ink-3);
}
</style>
