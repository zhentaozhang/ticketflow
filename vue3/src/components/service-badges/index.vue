<template>
  <div class="service-badges" :class="`service-badges--${variant}`">
    <div v-for="badge in visibleBadges" :key="badge.key" class="service-badge-row">
      <span class="service-badge" :class="badge.tone">
        <el-icon><component :is="badge.icon" /></el-icon>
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
  gap: 12px;
}

.service-badges--card {
  flex-direction: row;
  flex-wrap: wrap;
  gap: 8px;
}

.service-badge-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.service-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  border-radius: var(--tf-radius-full);
  font-size: 12px;
  font-weight: 600;
  line-height: 1.4;
  white-space: nowrap;
}

/*
 * 徽标用语义令牌（底色 soft + 文字 *-text），不再把 500 号色当文字色：
 * 12px 粗体属于 WCAG 的「小字」，要求 4.5:1，而 #10B981-on-#ECFDF5 只有
 * 2.41:1、#F59E0B-on-#FFF7ED 只有 2.02:1。换令牌后亮色 5.21 / 4.88 / 6.92，
 * 暗色 6.77 / 7.59 / 9.59（暗色块里 soft 与 text 都改成了深底浅字那一套）。
 */
.service-badge--success {
  background: var(--tf-success-soft);
  color: var(--tf-success-text);
}

.service-badge--warn {
  background: var(--tf-warning-soft);
  color: var(--tf-warning-text);
}

.service-badge--info {
  background: var(--tf-neutral-soft);
  color: var(--tf-neutral-text);
}

.service-badge-desc {
  font-size: 12px;
  line-height: 1.5;
  color: var(--tf-text-muted);
}
</style>
