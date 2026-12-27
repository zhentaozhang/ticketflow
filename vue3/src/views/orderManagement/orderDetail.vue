<template>
  <div class="orderDetail">
    <div class="app-container" v-if="orderDetail">
      <!-- 订单状态头部 -->
      <div class="status-header">
        <div class="status-header__left">
          <h2 class="status-title">{{ getOrderStatus(orderDetail.orderStatus) }}</h2>
          <span class="order-num">订单号: {{ orderDetail.orderNumber }}</span>
        </div>
        <div class="status-header__right">
          <template v-if="isPayableStatus(orderDetail.orderStatus)">
            <div class="price-action-group">
              <span class="price-label">需付款:</span>
              <span class="price">￥{{ orderDetail.orderPrice }}</span>
              <el-button class="action-btn" type="primary" @click="payOrder(String(orderDetail.orderNumber))">去支付</el-button>
              <el-button class="action-btn" type="danger" plain @click="cancelOrder(String(orderDetail.orderNumber))">取消订单</el-button>
            </div>
          </template>
          <template v-else-if="isPaidStatus(orderDetail.orderStatus)">
            <div class="price-action-group">
              <span class="price-label">实付款:</span>
              <span class="price">￥{{ orderDetail.orderPrice }}</span>
              <el-button
                class="action-btn"
                type="warning"
                plain
                :disabled="hasActiveRefund"
                @click="openRefundDialog"
              >
                {{ hasActiveRefund ? '退票处理中' : '申请退票' }}
              </el-button>
            </div>
          </template>
          <template v-else-if="Number(orderDetail.orderStatus) === 5">
            <div class="price-action-group">
              <span class="price-label">退款处理中:</span>
              <span class="price">￥{{ orderDetail.orderPrice }}</span>
            </div>
          </template>
          <template v-else-if="Number(orderDetail.orderStatus) === 4">
            <div class="price-action-group">
              <span class="price-label">已退金额:</span>
              <span class="price">￥{{ orderDetail.orderPrice }}</span>
            </div>
          </template>
        </div>
      </div>

      <!-- 票品摘要：单条订单用卡片承载；单行表格在移动端会横向溢出 -->
      <div class="detail-card">
        <h3 class="detail-card__title">票品信息</h3>
        <div class="program-summary">
          <img
            :src="orderDetail.programItemPicture"
            class="program-summary__poster"
            alt=""
            loading="lazy"
            decoding="async"
            @error="onImageError"
          />
          <div class="program-summary__main">
            <div class="program-summary__title">{{ orderDetail.programTitle }}</div>
            <div class="program-summary__meta">演出场次：{{ orderDetail.programShowTime || '-' }}</div>
            <div class="program-summary__meta">演出场馆：{{ orderDetail.programPlace || '-' }}</div>
          </div>
        </div>

        <ul v-if="orderDetail.orderTicketInfoVoList?.length" class="ticket-lines">
          <li
            v-for="(item, index) in orderDetail.orderTicketInfoVoList"
            :key="`${index}-${item.seatInfo}`"
            class="ticket-line"
          >
            <span class="ticket-line__seat">{{ item.seatInfo }}</span>
            <span class="ticket-line__price">￥{{ item.price }}</span>
            <span class="ticket-line__qty">× {{ item.quantity }}</span>
            <span class="ticket-line__subtotal">￥{{ item.relPrice }}</span>
          </li>
        </ul>
        <p v-else class="ticket-lines__empty">暂无票品明细</p>
      </div>

      <!-- 订单信息网格 -->
      <div class="info-grid">
        <div class="info-card">
          <h3 class="info-card__title">配送信息</h3>
          <div class="info-card__content">
            <div class="info-item"><label>配送方式：</label><span>{{ orderDetail.distributionMode || '-' }}</span></div>
            <div class="info-item"><label>取票方式：</label><span>{{ orderDetail.takeTicketMode || '-' }}</span></div>
            <!-- 电子票没有实体收货人，只展示配送方式与取票方式 -->
            <template v-if="!isElectronicTicket">
              <div class="info-item"><label>收货人：</label><span>{{ orderDetail.userAndTicketUserInfoVo?.userInfoVo?.name || '-' }}</span></div>
              <div class="info-item"><label>手机号：</label><span>{{ maskMobile(orderDetail.userAndTicketUserInfoVo?.userInfoVo?.mobile) || '-' }}</span></div>
            </template>
          </div>
        </div>
        <div class="info-card">
          <h3 class="info-card__title">订单信息</h3>
          <div class="info-card__content">
            <div class="info-item"><label>订单编号：</label><span>{{ orderDetail.orderNumber }}</span></div>
            <div class="info-item"><label>创建时间：</label><span>{{ orderDetail.createOrderTime || '-' }}</span></div>
          </div>
        </div>
        <div class="info-card">
          <h3 class="info-card__title">发票信息</h3>
          <div class="info-card__content">
            <div class="info-item"><label>发票类型：</label><span>未开具</span></div>
            <p class="info-card__hint">如需发票，请在演出开始前联系客服开具。</p>
          </div>
        </div>
        <div class="info-card">
          <h3 class="info-card__title">金额明细</h3>
          <div class="info-card__content">
            <div class="info-item"><label>商品总价：</label><span class="highlight">￥{{ orderDetail.orderPrice }}</span></div>
          </div>
        </div>
      </div>

      <!-- 购票人信息 -->
      <div class="detail-card">
        <h3 class="detail-card__title">购票人信息</h3>
        <div class="ticket-users">
          <div class="user-card" v-for="ticketUserInfo in (orderDetail?.userAndTicketUserInfoVo?.ticketUserInfoVoList || [])" :key="ticketUserInfo.id ?? ticketUserInfo.idNumber">
            <div class="user-card__header">{{ ticketUserInfo.relName }}</div>
            <div class="user-card__body">
              <div class="info-item"><label>证件类型：</label><span>{{ getIdTypeName(ticketUserInfo.idType ?? '') }}</span></div>
              <div class="info-item"><label>证件号码：</label><span>{{ maskIdNumber(ticketUserInfo.idNumber) }}</span></div>
            </div>
          </div>
        </div>
      </div>

      <!-- 电子票夹（已支付 / 退款中 / 已退单） -->
      <div v-if="showPostPaySections" class="detail-card">
        <h3 class="detail-card__title">电子票夹</h3>
        <el-skeleton v-if="ticketsLoading" :rows="2" animated />
        <div v-else-if="ticketList.length" class="wallet-list">
          <div v-for="ticket in ticketList" :key="String(ticket.ticketNo)" class="wallet-card">
            <div class="wallet-card__head">
              <span class="wallet-card__no tf-mono">票号 {{ ticket.ticketNo }}</span>
              <el-tag :type="getVerifyStatusTagType(ticket.verifyStatus)" size="small" round>
                {{ getVerifyStatusText(ticket.verifyStatus) }}
              </el-tag>
            </div>
            <div class="wallet-card__body">
              <div class="info-item">
                <label>座位信息：</label>
                <span>{{ ticket.seatInfo || '-' }}</span>
              </div>
              <div class="info-item">
                <label>核销码：</label>
                <span class="wallet-card__qr tf-mono">{{ ticket.qrCode || '-' }}</span>
                <el-button
                  v-if="ticket.qrCode"
                  link
                  type="primary"
                  size="small"
                  class="wallet-card__copy"
                  @click="copyQrCode(ticket.qrCode)"
                >
                  复制
                </el-button>
              </div>
              <div v-if="ticket.verifyTime" class="info-item">
                <label>核销时间：</label>
                <span class="tf-mono">{{ ticket.verifyTime }}</span>
              </div>
            </div>
          </div>
        </div>
        <p v-else class="ticket-lines__empty">暂无电子票记录</p>
      </div>

      <!-- 退票记录（有记录时展示） -->
      <div v-if="showPostPaySections && (refundsLoading || refundList.length)" class="detail-card">
        <h3 class="detail-card__title">退票记录</h3>
        <el-skeleton v-if="refundsLoading" :rows="2" animated />
        <div v-else class="refund-list">
          <div v-for="refund in refundList" :key="String(refund.applyNo)" class="refund-card">
            <div class="refund-card__head">
              <span class="refund-card__no tf-mono">申请单号 {{ refund.applyNo }}</span>
              <el-tag :type="getRefundStatusTagType(refund.applyStatus)" size="small" round>
                {{ getRefundStatusText(refund.applyStatus) }}
              </el-tag>
            </div>
            <div class="refund-card__body">
              <div v-if="refund.refundAmount !== undefined && refund.refundAmount !== null" class="info-item">
                <label>退款金额：</label>
                <span class="highlight">￥{{ refund.refundAmount }}</span>
              </div>
              <div class="info-item">
                <label>退票原因：</label>
                <span>{{ refund.reason || '未填写' }}</span>
              </div>
              <div v-if="refund.auditRemark" class="info-item">
                <label>审核备注：</label>
                <span>{{ refund.auditRemark }}</span>
              </div>
              <div v-if="refund.createTime" class="info-item">
                <label>申请时间：</label>
                <span class="tf-mono">{{ refund.createTime }}</span>
              </div>
              <div v-if="refund.auditTime" class="info-item">
                <label>审核时间：</label>
                <span class="tf-mono">{{ refund.auditTime }}</span>
              </div>
              <div v-if="refund.refundTime" class="info-item">
                <label>退款时间：</label>
                <span class="tf-mono">{{ refund.refundTime }}</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- 申请退票弹窗 -->
      <el-dialog
        v-model="refundDialogVisible"
        title="申请退票"
        width="440px"
        :close-on-click-modal="!refundSubmitting"
      >
        <el-form label-position="top">
          <el-form-item label="退票原因（选填，最多 256 字）">
            <el-input
              v-model="refundReason"
              type="textarea"
              :rows="3"
              maxlength="256"
              show-word-limit
              placeholder="请简要说明退票原因，例如行程变更"
            />
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button :disabled="refundSubmitting" @click="refundDialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="refundSubmitting" @click="submitRefundApply">
            提交申请
          </el-button>
        </template>
      </el-dialog>

    </div>
    <div class="app-container empty-state" v-else>
      <el-skeleton v-if="loading" :rows="6" animated />
      <TfEmpty
        v-else
        icon="order"
        title="未找到该订单"
        description="该订单可能已被取消或不存在"
      >
        <template #action>
          <el-button type="primary" @click="router.push({ name: 'OrderManagement' })">返回订单列表</el-button>
        </template>
      </TfEmpty>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getIdTypeName } from '@/utils/idType'
import { getOrderStatus, isPayableStatus, isPaidStatus } from '@/utils/orderStatus'
import { maskIdNumber, maskMobile } from '@/utils/mask'
import { onImageError } from '@/utils/image'
import {
  applyOrderRefundApi,
  cancelOrderApi,
  getOrderDetailApi,
  getOrderRefundListApi,
  getOrderTicketListApi,
} from '@/api/order'
import type { OrderDetailVo, RefundApplyVo, TicketVo } from '@/types/api'
import { toast } from '@/utils/toast'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import { isSuccessResponse } from '@/utils/response'
import TfEmpty from '@/components/ui/TfEmpty.vue'

type TagType = 'success' | 'info' | 'warning' | 'danger' | 'primary'

// 已支付(3) / 已退单(4) / 退款中(5) 才展示电子票夹与退票记录
const POST_PAY_STATUSES = new Set([3, 4, 5])

const VERIFY_STATUS_MAP: Record<number, { text: string; type: TagType }> = {
  1: { text: '未核销', type: 'success' },
  2: { text: '已核销', type: 'info' },
  3: { text: '已作废', type: 'danger' },
}

const REFUND_STATUS_MAP: Record<number, { text: string; type: TagType }> = {
  1: { text: '待审核', type: 'warning' },
  2: { text: '退款中', type: 'warning' },
  3: { text: '已退款', type: 'success' },
  4: { text: '已拒绝', type: 'danger' },
  5: { text: '退款失败', type: 'danger' },
}

function getVerifyStatusText(status: number): string {
  return VERIFY_STATUS_MAP[Number(status)]?.text ?? '未知'
}

function getVerifyStatusTagType(status: number): TagType {
  return VERIFY_STATUS_MAP[Number(status)]?.type ?? 'info'
}

function getRefundStatusText(status: number): string {
  return REFUND_STATUS_MAP[Number(status)]?.text ?? '未知'
}

function getRefundStatusTagType(status: number): TagType {
  return REFUND_STATUS_MAP[Number(status)]?.type ?? 'info'
}

// route.params.orderNumber 的类型是 string | string[]，这里统一成 string，
// 否则每个调用点（取消订单/去支付/查详情）都要各自兜一次数组情况。
const route = useRoute()
const router = useRouter()
const orderNumber = computed(() => String(route.params.orderNumber ?? ''))
// 订单详情是单个对象，直接持有对象而不是 push 进数组：
// 数组会在重复调用时累积多条脏数据，模板还得靠 orderData[0] 取值。
const orderDetail = ref<OrderDetailVo | null>(null)
const loading = ref(false)
const ticketList = ref<TicketVo[]>([])
const ticketsLoading = ref(false)
const refundList = ref<RefundApplyVo[]>([])
const refundsLoading = ref(false)
const refundDialogVisible = ref(false)
const refundReason = ref('')
const refundSubmitting = ref(false)

/**
 * 是否电子票。
 *
 * 订单 VO 没有 `electronicDeliveryTicket` 字段，后端用 `distributionMode`
 * 下发中文文案（如「电子票」）。这里按关键词判断：电子票没有实体收货人，
 * 配送信息里不该出现「收货人 - / 手机号 -」这类空行。
 */
const isElectronicTicket = computed(() => (orderDetail.value?.distributionMode ?? '').includes('电子'))

const showPostPaySections = computed(() =>
  orderDetail.value ? POST_PAY_STATUSES.has(Number(orderDetail.value.orderStatus)) : false,
)

// 存在待审核(1)或退款中(2)的申请时禁用「申请退票」，避免重复提交
const hasActiveRefund = computed(() =>
  refundList.value.some((item) => {
    const status = Number(item.applyStatus)
    return status === 1 || status === 2
  }),
)

watch(
  orderNumber,
  (num) => {
    orderDetail.value = null
    ticketList.value = []
    refundList.value = []
    if (!num) return
    void getOrderDetail()
  },
  { immediate: true },
)

async function fetchOrderTickets(num: string): Promise<void> {
  ticketsLoading.value = true
  try {
    const response = await getOrderTicketListApi({ orderNumber: num })
    ticketList.value = isSuccessResponse(response) && Array.isArray(response.data) ? response.data : []
  } catch {
    ticketList.value = []
  } finally {
    ticketsLoading.value = false
  }
}

// 退票列表接口按用户维度返回全部申请，这里按当前订单号过滤
async function fetchOrderRefunds(num: string): Promise<void> {
  refundsLoading.value = true
  try {
    const response = await getOrderRefundListApi()
    const all = isSuccessResponse(response) && Array.isArray(response.data) ? response.data : []
    refundList.value = all.filter((item) => String(item.orderNumber) === String(num))
  } catch {
    refundList.value = []
  } finally {
    refundsLoading.value = false
  }
}

async function getOrderDetail(): Promise<void> {
  const num = orderNumber.value
  if (!num) return
  loading.value = true
  try {
    const response = await getOrderDetailApi({ orderNumber: num })
    if (isSuccessResponse(response) && response.data) {
      orderDetail.value = response.data
      if (POST_PAY_STATUSES.has(Number(response.data.orderStatus))) {
        void Promise.all([fetchOrderTickets(num), fetchOrderRefunds(num)])
      } else {
        ticketList.value = []
        refundList.value = []
      }
    }
  } catch {
    // 错误提示由请求层统一弹出
  } finally {
    loading.value = false
  }
}

function openRefundDialog(): void {
  refundReason.value = ''
  refundDialogVisible.value = true
}

async function submitRefundApply(): Promise<void> {
  if (!orderNumber.value || refundSubmitting.value) return
  refundSubmitting.value = true
  try {
    const response = await applyOrderRefundApi({
      orderNumber: orderNumber.value,
      reason: refundReason.value.trim() || undefined,
    })
    if (isSuccessResponse(response)) {
      toast.success('退票申请已提交')
      refundDialogVisible.value = false
      await getOrderDetail()
    }
  } catch {
    // 错误提示由请求层统一弹出
  } finally {
    refundSubmitting.value = false
  }
}

async function copyQrCode(qrCode: string): Promise<void> {
  try {
    if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
      await navigator.clipboard.writeText(qrCode)
      toast.success('核销码已复制')
      return
    }
    toast.info(qrCode)
  } catch {
    toast.error('复制失败，请手动选中复制')
  }
}

function cancelOrder(num: string): void {
  ElMessageBox.confirm(
    '确认取消该订单吗？',
    '提示',
    {
      confirmButtonText: '确定',
      cancelButtonText: '暂不',
      type: 'warning',
    }
  ).then(() => {
    cancelOrderApi({ orderNumber: num }).then((response) => {
      if (isSuccessResponse(response)) {
        toast.success('取消成功')
        void getOrderDetail()
      }
    }).catch(() => {})
  }).catch(() => {})
}

function payOrder(num: string): void {
  router.replace({ name: 'PayMethod', params: { orderNumber: num } })
}
</script>

<style scoped lang="scss">
.orderDetail {
  width: 100%;
  background: var(--tf-paper);
  display: flex;
  flex-direction: column;

  .app-container {
    width: min(920px, 100% - 48px);
    margin: 40px auto 72px;
    flex: 1;

    .status-header {
      padding-bottom: 28px;
      margin-bottom: 36px;
      border-bottom: 1px solid var(--tf-line-strong);
      display: flex;
      justify-content: space-between;
      align-items: flex-end;
      gap: 20px;

      &__left {
        display: flex;
        flex-direction: column;
        gap: 8px;

        .status-title {
          font-family: var(--tf-font-display);
          font-size: var(--tf-text-page);
          font-weight: 600;
          letter-spacing: -0.02em;
          color: var(--tf-ink);
          margin: 0;
        }

        .order-num {
          font-size: var(--tf-text-caption);
          color: var(--tf-ink-3);
          font-family: var(--tf-font-mono);
        }
      }

      &__right {
        .price-action-group {
          display: flex;
          align-items: baseline;
          gap: 12px;
        }

        .price-label {
          font-size: var(--tf-text-caption);
          color: var(--tf-ink-3);
        }

        .price {
          font-family: var(--tf-font-mono);
          font-size: 32px;
          font-weight: 600;
          color: var(--tf-stamp-text);
          font-variant-numeric: tabular-nums;
        }

        .action-btn {
          margin-left: 8px;
        }
      }
    }

    .detail-card {
      padding-bottom: 32px;
      margin-bottom: 32px;
      border-bottom: 1px solid var(--tf-line);

      &:last-child {
        border-bottom: 0;
      }

      &__title {
        font-family: var(--tf-font-display);
        font-size: 20px;
        font-weight: 600;
        color: var(--tf-ink);
        margin: 0 0 20px 0;
      }
    }

    .info-grid {
      display: grid;
      grid-template-columns: repeat(2, minmax(0, 1fr));
      gap: 28px 40px;
      padding-bottom: 32px;
      margin-bottom: 32px;
      border-bottom: 1px solid var(--tf-line);

      .info-card {
        &__title {
          font-family: var(--tf-font-mono);
          font-size: var(--tf-text-label);
          font-weight: 600;
          letter-spacing: 0.1em;
          color: var(--tf-ink-3);
          margin: 0 0 12px 0;
        }

        &__content {
          display: flex;
          flex-direction: column;
          gap: 8px;
        }

        &__hint {
          margin: 0;
          font-size: var(--tf-text-micro);
          line-height: 1.6;
          color: var(--tf-ink-3);
        }
      }
    }

    .info-item {
      display: flex;
      font-size: var(--tf-text-caption);
      line-height: 1.6;

      label {
        color: var(--tf-ink-3);
        width: 78px;
        flex-shrink: 0;
      }

      span {
        color: var(--tf-ink);
        word-break: break-all;

        &.highlight {
          font-family: var(--tf-font-mono);
          color: var(--tf-stamp-text);
          font-weight: 600;
        }
      }
    }

    .program-summary {
      display: flex;
      gap: 18px;
      align-items: flex-start;

      &__poster {
        width: 72px;
        height: 96px;
        object-fit: cover;
        border-radius: var(--tf-radius-xs);
        flex-shrink: 0;
        background: var(--tf-paper-sunken);
      }

      &__main {
        display: flex;
        flex-direction: column;
        gap: 6px;
        min-width: 0;
      }

      &__title {
        font-size: var(--tf-text-lead);
        font-weight: 600;
        color: var(--tf-ink);
      }

      &__meta {
        font-size: var(--tf-text-caption);
        color: var(--tf-ink-3);
      }
    }

    .ticket-lines {
      list-style: none;
      margin: 22px 0 0;
      padding: 0;
      border-top: 1px solid var(--tf-line);

      &__empty {
        margin: 20px 0 0;
        padding-top: 16px;
        border-top: 1px solid var(--tf-line);
        font-size: var(--tf-text-caption);
        color: var(--tf-ink-3);
      }
    }

    .ticket-line {
      display: grid;
      grid-template-columns: minmax(0, 1fr) 96px 56px 96px;
      gap: 12px;
      align-items: center;
      padding: 12px 0;
      border-bottom: 1px solid var(--tf-line);
      font-size: var(--tf-text-caption);

      &__seat {
        color: var(--tf-ink);
      }

      &__price,
      &__qty {
        font-family: var(--tf-font-mono);
        color: var(--tf-ink-3);
        text-align: right;
      }

      &__subtotal {
        font-family: var(--tf-font-mono);
        color: var(--tf-stamp-text);
        font-weight: 600;
        text-align: right;
      }
    }

    .ticket-users {
      display: grid;
      grid-template-columns: repeat(2, minmax(0, 1fr));
      gap: 16px;

      .user-card {
        border: 1px solid var(--tf-line);
        border-radius: var(--tf-radius-sm);
        overflow: hidden;

        &__header {
          background: var(--tf-paper-sunken);
          padding: 10px 14px;
          font-weight: 600;
          font-size: var(--tf-text-caption);
          color: var(--tf-ink);
          border-bottom: 1px solid var(--tf-line);
        }

        &__body {
          padding: 14px;
          display: flex;
          flex-direction: column;
          gap: 8px;
        }
      }
    }

    .wallet-list,
    .refund-list {
      display: grid;
      grid-template-columns: repeat(2, minmax(0, 1fr));
      gap: 16px;
    }

    .wallet-card,
    .refund-card {
      border: 1px solid var(--tf-line);
      border-radius: var(--tf-radius-sm);
      overflow: hidden;

      &__head {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: 10px;
        background: var(--tf-paper-sunken);
        padding: 10px 14px;
        border-bottom: 1px solid var(--tf-line);
      }

      &__no {
        font-size: var(--tf-text-micro);
        font-weight: 600;
        color: var(--tf-ink);
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
      }

      &__body {
        padding: 14px;
        display: flex;
        flex-direction: column;
        gap: 8px;
      }

      &__qr {
        font-size: var(--tf-text-micro);
        color: var(--tf-ink);
        word-break: break-all;
      }

      &__copy {
        margin-left: 8px;
        flex-shrink: 0;
      }
    }

    @media (max-width: 767px) {
      width: calc(100% - 32px);
      margin: 20px auto 40px;

      .status-header {
        flex-direction: column;
        align-items: stretch;
        gap: 16px;

        &__left .status-title {
          font-size: 26px;
        }

        &__right .price-action-group {
          flex-wrap: wrap;
          gap: 8px;

          .price {
            font-size: 26px;
          }

          .action-btn {
            margin-left: 0;
          }
        }
      }

      .info-grid,
      .ticket-users,
      .wallet-list,
      .refund-list {
        grid-template-columns: 1fr;
        gap: 20px;
      }

      .ticket-line {
        grid-template-columns: minmax(0, 1fr) auto;
        row-gap: 4px;

        &__price {
          grid-column: 2;
          grid-row: 1;
        }

        &__qty {
          grid-column: 1;
          grid-row: 2;
          text-align: left;
        }

        &__subtotal {
          grid-column: 2;
          grid-row: 2;
        }
      }
    }
  }
}
</style>
