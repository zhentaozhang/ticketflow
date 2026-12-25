<template>
  <div class="app-container">
    <div class="breadcrumb-bar">
      <el-button class="back-btn" plain size="small" @click="goBack">
        <el-icon><ArrowLeft /></el-icon>
        <span>返回</span>
      </el-button>
      <el-breadcrumb separator="/">
        <el-breadcrumb-item :to="{ path: '/' }">首页</el-breadcrumb-item>
        <el-breadcrumb-item :to="{ name: 'AllType' }">全部分类</el-breadcrumb-item>
        <el-breadcrumb-item>{{ detailList.title || '演出详情' }}</el-breadcrumb-item>
      </el-breadcrumb>
    </div>

    <WaitingRoomOverlay
      v-model="waitingVisible"
      :program-id="String(detailList.id ?? '')"
      @admitted="onAdmissionPass"
    />

    <div class="wrapper">
      <div class="box-left">
        <DetailHeroSkeleton v-if="loading" />

        <template v-else>
          <DetailHero
            :detail-list="detailList"
            :ticket-category-vo-list="ticketCategoryVoList"
            :active-index="activeIndex"
            :num="num"
            :all-price="allPrice"
            :poster-fallback="posterFallback"
            @select-ticket="ticketClick"
            @update:num="handleChange"
            @buy="nowBuy"
            @seat-buy="seatBuy"
          />

          <DetailSections
            :detail-list="detailList"
            :detail-is-image-url="detailIsImageUrl"
            :detail-html="detailHtml"
            :detail-text="detailText"
            :ticket-need-info="ticketNeedInfo"
            :watch-need-info="watchNeedInfo"
            :active-tab="activeTab"
            @switch-tab="detailClick"
            @change-active="activeTab = $event"
          />
        </template>
      </div>

      <DetailSidebar :detail-list="detailList" :recommend-list="recommendList" :loading="recommendLoading" />
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 演出详情页
 *
 * 拆分前本文件 1175 行：模板 275 行、脚本 220 行、样式 680 行，
 * 一个改动要在千行里翻找，样式还和模板隔着几百行。
 * 现在只留「取数 + 票档选中状态 + 购买跳转」，展示层拆成三个子组件：
 *
 *   components/DetailHero.vue      海报 + 标题/时间/场馆 + 票档 + 数量 + 合计
 *   components/DetailSections.vue  吸顶 Tab + 活动介绍 + 购票/观演须知
 *   components/DetailSidebar.vue   服务说明 + 推荐列表
 *   components/DetailHeroSkeleton.vue 骨架屏
 *
 * 票档选中状态（activeIndex / ticketCategoryId / countPrice）必须留在父级，
 * 因为下单要带走；其余全是纯展示。
 */
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft } from '@element-plus/icons-vue'
import { toast } from '@/utils/toast'
import DOMPurify from 'dompurify'

import DetailHero from './components/DetailHero.vue'
import DetailSections from './components/DetailSections.vue'
import DetailSidebar from './components/DetailSidebar.vue'
import DetailHeroSkeleton from './components/DetailHeroSkeleton.vue'

import { getProgramDetails } from '@/api/contentDetail'
import WaitingRoomOverlay from '@/components/waiting-room/WaitingRoomOverlay.vue'
import { enterWaitingRoom, saveAdmissionPass } from '@/api/waitingRoom'
import { isSuccessResponse } from '@/utils/response'
import { getProgramRecommendList } from '@/api/recommendlist'
import { useAuth } from '@/composables/useAuth'
import { toPositiveInt } from '@/utils/number'
import {
  savePendingOrder,
  saveSeatContext,
  toRouterState,
  type PendingOrderContext,
} from '@/utils/orderContext'
import type { ProgramDetailVo, ProgramItem, TicketCategoryVo } from '@/types/api'

/** 海报兜底：轻量占位，不再复用首页 1MB 的 banner */
const posterFallback =
  'data:image/svg+xml;charset=utf-8,' +
  encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" width="240" height="320"><rect width="240" height="320" fill="#E2E8F0"/><text x="120" y="164" font-size="14" fill="#94A3B8" text-anchor="middle">暂无海报</text></svg>',
  )

const route = useRoute()
const router = useRouter()

const loading = ref(true)
const detailList = ref<ProgramDetailVo>({})
const ticketCategoryVoList = ref<TicketCategoryVo[]>([])
const ticketNeedInfo = ref<Array<{ name: string; value: string }>>([])
const watchNeedInfo = ref<Array<{ name: string; value: string }>>([])
const recommendList = ref<ProgramItem[]>([])
// 推荐面板独立加载态：详情已渲染但推荐还在路上时，不该先闪一下「暂无推荐」
const recommendLoading = ref(false)

const { isLoggedIn } = useAuth()

// ─── 票档与数量（下单要用，必须留在本组件） ──────────────────────────────────
const activeIndex = ref<number>(0)
const num = ref<number>(1)
const countPrice = ref<number | string>('')
const ticketCategoryId = ref<string | number>('')
const allPrice = computed<number>(() => Number(countPrice.value) * num.value)

// ─── 正文 Tab 高亮 ────────────────────────────────────────────────────────────
const activeTab = ref<number>(1)

/**
 * 节目 id 必须响应式且保持 string
 *
 * 后端主键为 64 位雪花 ID（超过 JS Number.MAX_SAFE_INTEGER），不能用 Number() 强转，
 * 否则低位精度丢失会导致查不到节目。这里校验纯数字字符串后原样透传。
 */
const programId = computed<string>(() => {
  const raw = Array.isArray(route.params.id) ? route.params.id[0] : route.params.id
  const text = String(raw ?? '').trim()
  return /^\d+$/.test(text) ? text : ''
})

/** 纯图片 URL：协议头 or 以图片扩展名结尾，且不含标签 */
const IMAGE_URL_PATTERN = /^(https?:)?\/\/\S+\.(png|jpe?g|gif|webp|svg|bmp)(\?\S*)?$/i

/** detail 字段是否为「单个图片地址」形态 */
const detailIsImageUrl = computed<boolean>(() => {
  const raw = detailList.value.detail
  if (typeof raw !== 'string') return false
  const text = raw.trim()
  if (!text || text.includes('<')) return false
  return IMAGE_URL_PATTERN.test(text)
})

/**
 * 富文本型 detail 的清洗后 HTML
 *
 * v-html 直接渲染后端富文本存在注入风险（后端数据可能来自运营后台或第三方导入），
 * 这里用 DOMPurify 做白名单清洗，只放行排版相关标签与属性。
 */
const detailHtml = computed<string>(() => {
  const raw = detailList.value.detail
  if (typeof raw !== 'string') return ''
  const text = raw.trim()
  if (!text || !text.includes('<')) return ''
  return DOMPurify.sanitize(text, {
    ALLOWED_TAGS: ['div', 'p', 'span', 'br', 'img', 'strong', 'b', 'em', 'i', 'u', 'ul', 'ol', 'li', 'h1', 'h2', 'h3', 'h4', 'table', 'thead', 'tbody', 'tr', 'td', 'th', 'a'],
    ALLOWED_ATTR: ['src', 'alt', 'title', 'class', 'style', 'href', 'width', 'height', 'colspan', 'rowspan'],
    ALLOW_DATA_ATTR: false,
  })
})

/** 纯文本型 detail：非图片 URL 且不含 HTML 标签时直接按段落渲染 */
const detailText = computed<string>(() => {
  const raw = detailList.value.detail
  if (typeof raw !== 'string') return ''
  const text = raw.trim()
  if (!text || text.includes('<') || detailIsImageUrl.value) return ''
  return text
})

/**
 * 数据加载统一入口
 *
 * 两个请求都走 watch(programId, { immediate: true })：写在 setup 顶层会在组件
 * 创建期就发出、且 programId 变了不会重发；用 watch 让首次进入与切换节目
 * 走同一条路径。
 */
watch(
  programId,
  (id) => {
    if (!id) {
      loading.value = false
      toast.error('节目参数缺失，请从列表重新进入')
      router.replace({ name: 'AllType' })
      return
    }
    // 推荐位要按「同城 + 同类」筛，依赖详情返回的 areaId / parentProgramCategoryId，
    // 所以必须等详情回来再请求。两个请求都写在 setup 顶层的话，
    // 推荐参数永远是 undefined，等于「全站随机推荐」。
    void (async () => {
      await getProgramDetailsList(id)
      await getRecommendList(id)
    })()
  },
  { immediate: true },
)

function goBack(): void {
  if (window.history.state?.back) {
    router.back()
  } else {
    router.push({ name: 'Home' })
  }
}

async function getProgramDetailsList(id: string): Promise<void> {
  loading.value = true
  try {
    const response = await getProgramDetails({ id })
    detailList.value = response?.data ?? {}

    ticketCategoryVoList.value = detailList.value.ticketCategoryVoList ?? []
    if (ticketCategoryVoList.value.length) {
      countPrice.value = ticketCategoryVoList.value[0].price
      ticketCategoryId.value = ticketCategoryVoList.value[0].id
      activeIndex.value = 0
    }

    /**
     * 购票须知 / 观演须知
     *
     * 后端这些字段全是可选的，模板里只渲染「确实下发了内容」的项；
     * value 统一兜成空串，类型也就不用允许 undefined 了。
     */
    const limit = toPositiveInt(detailList.value.perOrderLimitPurchaseCount, 0)
    ticketNeedInfo.value = [
      { name: '限购规则', value: limit > 0 ? `每笔订单限购 ${limit} 张` : '' },
      { name: '退票/换票规则', value: detailList.value.refundTicketRule ?? '' },
      { name: '入场规则', value: detailList.value.entryRule ?? '' },
      { name: '儿童购票', value: detailList.value.childPurchase ?? '' },
      { name: '发票说明', value: detailList.value.invoiceSpecification ?? '' },
      { name: '实名购票规则', value: detailList.value.realTicketPurchaseRule ?? '' },
      { name: '异常排查', value: detailList.value.abnormalOrderDescription ?? '' },
    ].filter((item) => item.value !== '')
    watchNeedInfo.value = [
      { name: '演出时长', value: detailList.value.performanceDuration ?? '' },
      { name: '入场时间', value: detailList.value.entryTime ?? '' },
      { name: '主要演员', value: detailList.value.mainActor ?? '' },
      { name: '最低演出时长', value: detailList.value.minPerformanceDuration ?? '' },
      { name: '禁止携带物品', value: detailList.value.prohibitedItem ?? '' },
      { name: '寄存说明', value: detailList.value.depositSpecification ?? '' },
    ].filter((item) => item.value !== '')
  } catch {
    detailList.value = {}
    ticketCategoryVoList.value = []
    ticketNeedInfo.value = []
    watchNeedInfo.value = []
    toast.error('节目详情加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

async function getRecommendList(id: string): Promise<void> {
  recommendLoading.value = true
  try {
    const response = await getProgramRecommendList({
      areaId: detailList.value.areaId,
      parentProgramCategoryId: detailList.value.parentProgramCategoryId,
      programId: id,
    })
    recommendList.value = Array.isArray(response?.data) ? response.data.slice(0, 6) : []
  } catch {
    recommendList.value = []
  } finally {
    recommendLoading.value = false
  }
}

function handleChange(value: number): void {
  const limit = toPositiveInt(detailList.value.perOrderLimitPurchaseCount, 6)
  num.value = Math.min(Math.max(Number(value) || 1, 1), limit)
}

function ticketClick(item: TicketCategoryVo, index: number): void {
  activeIndex.value = index
  countPrice.value = item.price
  ticketCategoryId.value = item.id
}

/**
 * Tab 点击：高亮 + 平滑滚动到锚点
 *
 * 锚点 id 由 DetailSections 的 tabs 常量提供，父级只负责滚动与高亮 ——
 * 不要在父级手写 "id 选择器字符串"，那样锚点 id 改了模板和脚本要同时改。
 */
function detailClick(selector: string, order: number): void {
  activeTab.value = order
  const element = document.querySelector(`#${selector}`)
  if (element) element.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

const waitingVisible = ref(false)
let pendingBuyAction: 'normal' | 'seat' | null = null

async function requestAdmission(action: 'normal' | 'seat'): Promise<void> {
  pendingBuyAction = action
  try {
    const response = await enterWaitingRoom(detailList.value.id ?? '')
    if (isSuccessResponse(response) && response.data) {
      if (response.data.admitted) {
        if (response.data.admissionPass) {
          saveAdmissionPass(response.data.admissionPass)
        }
        proceedBuy(action)
        return
      }
    }
  } catch {
    // 排队接口不可用时按非排队模式直接放行，避免误伤正常购票
  }
  waitingVisible.value = true
}

function onAdmissionPass(): void {
  if (pendingBuyAction) {
    proceedBuy(pendingBuyAction)
  }
}

function proceedBuy(action: 'normal' | 'seat'): void {
  if (action === 'seat') {
    saveSeatContext(detailList.value)
    router.push({
      name: 'SeatSelect',
      state: { detailList: JSON.stringify(detailList.value) },
    })
    return
  }
  const orderState: PendingOrderContext = {
    detailList: detailList.value,
    allPrice: allPrice.value,
    countPrice: countPrice.value,
    num: num.value,
    ticketCategoryId: ticketCategoryId.value,
  }
  savePendingOrder(orderState)
  router.push({ name: 'orderIndex', state: toRouterState(orderState) })
}

const nowBuy = (): void => {
  if (!ticketCategoryId.value) {
    toast.warning('请选择您要购买的票档！')
    return
  }
  if (!isLoggedIn.value) {
    toast.warning('购买门票需要先登录，请登录后继续')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }

  // 排队室开启时先取准入通行证，放行后再进入下单页
  requestAdmission('normal')
}

const seatBuy = (): void => {
  if (!isLoggedIn.value) {
    toast.warning('选座购买需要先登录，请登录后继续')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  requestAdmission('seat')
}
</script>

<style scoped lang="scss">
.app-container {
  max-width: var(--tf-max-width);
  width: 100%;
  margin: 28px auto 64px;
  padding: 0 var(--tf-grid-margin);
  box-sizing: border-box;
  overflow-x: clip;
}

.breadcrumb-bar {
  display: flex;
  align-items: center;
  gap: 16px;
  padding-bottom: 20px;
  margin-bottom: 32px;
  border-bottom: 1px solid var(--tf-line);

  .back-btn {
    border-radius: var(--tf-radius-sm);
    font-weight: 500;
    display: inline-flex;
    align-items: center;
    gap: 4px;
  }

  :deep(.el-breadcrumb__separator) {
    margin: 0 8px;
    color: var(--tf-ink-3);
  }

  :deep(.el-breadcrumb__item:last-child .el-breadcrumb__inner) {
    color: var(--tf-ink);
    font-weight: 500;
  }

  :deep(.el-breadcrumb__item:last-child .el-breadcrumb__separator) {
    display: none;
  }
}

.wrapper {
  display: flex;
  gap: 48px;
  width: 100%;
  box-sizing: border-box;
  align-items: flex-start;
}

.box-left {
  flex: 1;
  min-width: 0;
  box-sizing: border-box;
}

@media (max-width: 991px) {
  .wrapper {
    flex-direction: column;
    gap: 40px;
  }

  .box-left {
    width: 100%;
  }
}

@media (max-width: 767px) {
  .app-container {
    padding: 0 16px;
    margin-top: 16px;
  }

  .breadcrumb-bar {
    margin-bottom: 20px;
    padding-bottom: 14px;
  }
}
</style>
