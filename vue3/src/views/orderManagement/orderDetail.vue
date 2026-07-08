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
            </div>
          </template>
        </div>
      </div>

      <!-- 票品摘要：单条订单用卡片承载，不再用 el-table（单行表格在移动端必然横向溢出） -->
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
            <!-- 电子票没有实体收货人，不再渲染「收货人 - / 手机号 -」两行 -->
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
import { computed, ref, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getIdTypeName } from '@/utils/idType'
import { getOrderStatus, isPayableStatus, isPaidStatus } from '@/utils/orderStatus'
import { maskIdNumber, maskMobile } from '@/utils/mask'
import { onImageError } from '@/utils/image'
import { getOrderDetailApi, cancelOrderApi } from '@/api/order'
import type { OrderDetailVo } from '@/types/api'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import { isSuccessResponse } from '@/utils/response'
import TfEmpty from '@/components/ui/TfEmpty.vue'

// route.params.orderNumber 的类型是 string | string[]，这里统一成 string，
// 否则每个调用点（取消订单/去支付/查详情）都要各自兜一次数组情况。
const orderNumber = computed(() => String(route.params.orderNumber ?? ''))
// 订单详情是单个对象，直接持有对象而不是 push 进数组：
// 数组会在重复调用时累积多条脏数据，模板还得靠 orderData[0] 取值。
const orderDetail = ref<OrderDetailVo | null>(null)
const loading = ref(false)
const route = useRoute()
const router = useRouter()

/**
 * 是否电子票。
 *
 * 订单 VO 没有 `electronicDeliveryTicket` 字段，后端用 `distributionMode`
 * 下发中文文案（如「电子票」）。这里按关键词判断：电子票没有实体收货人，
 * 配送信息里不该出现「收货人 - / 手机号 -」这类空行。
 */
const isElectronicTicket = computed(() => (orderDetail.value?.distributionMode ?? '').includes('电子'))

onMounted(() => {
  getOrderDetail()
})

function getOrderDetail(): void {
  loading.value = true
  getOrderDetailApi({ orderNumber: orderNumber.value }).then((response) => {
    if (isSuccessResponse(response) && response.data) {
      orderDetail.value = response.data
    } else {
      ElMessage.error(response.message || '获取订单详情失败或未找到该订单')
    }
  }).catch(() => {
    ElMessage.error('网络异常，获取订单详情失败')
  }).finally(() => {
    loading.value = false
  })
}

function cancelOrder(orderNumber: string): void {
  ElMessageBox.confirm(
    '确认取消该订单吗？',
    '提示',
    {
      confirmButtonText: '确定',
      cancelButtonText: '暂不',
      type: 'warning',
    }
  ).then(() => {
    cancelOrderApi({ orderNumber }).then((response) => {
      if (isSuccessResponse(response)) {
        ElMessage({ message: '取消成功', type: 'success' })
        getOrderDetail()
      } else {
        ElMessage({ message: response.message || '取消失败，请稍后重试', type: 'error' })
      }
    })
  }).catch(() => {})
}

function payOrder(orderNumber: string): void {
  router.replace({ name: 'PayMethod', params: { orderNumber } })
}
</script>

<style scoped lang="scss">
.orderDetail {
  width: 100%;

  background: var(--tf-bg);
  display: flex;
  flex-direction: column;

  .app-container {
    width: min(1200px, 100% - 40px);
    margin: 24px auto 60px;
    flex: 1;

    /* 状态头部 */
    .status-header {
      background: var(--tf-surface);
      border: 1px solid var(--tf-border);
      border-radius: var(--tf-radius-lg);
      padding: 30px 40px;
      margin-bottom: 24px;
      display: flex;
      justify-content: space-between;
      align-items: center;
      box-shadow: var(--tf-shadow-sm);

      &__left {
        display: flex;
        flex-direction: column;
        gap: 8px;

        .status-title {
          font-size: 28px;
          font-weight: 700;
          color: var(--tf-text-primary);
          margin: 0;
        }

        .order-num {
          font-size: 14px;
          color: var(--tf-text-secondary);
          font-family: monospace;
        }
      }

      &__right {
        .price-action-group {
          display: flex;
          align-items: center;
          gap: 12px;
        }

        .price-label {
          font-size: 14px;
          color: var(--tf-text-secondary);
        }

        .price {
          font-size: 28px;
          font-weight: 700;
          color: var(--tf-primary);
        }
        
        .action-btn {
          margin-left: 8px;
        }
      }
    }

    /* 详情卡片通用样式 */
    .detail-card {
      background: var(--tf-surface);
      border: 1px solid var(--tf-border);
      border-radius: var(--tf-radius-lg);
      padding: 24px 32px;
      margin-bottom: 24px;
      box-shadow: var(--tf-shadow-sm);

      &__title {
        font-size: 18px;
        font-weight: 600;
        color: var(--tf-text-primary);
        margin: 0 0 20px 0;
        padding-bottom: 16px;
        border-bottom: 1px solid var(--tf-border);
      }
    }

    /* 订单信息网格 */
    .info-grid {
      display: grid;
      grid-template-columns: repeat(4, 1fr);
      gap: 20px;
      margin-bottom: 24px;

      .info-card {
        background: var(--tf-surface);
        border: 1px solid var(--tf-border);
        border-radius: var(--tf-radius-lg);
        padding: 24px;
        box-shadow: var(--tf-shadow-sm);

        &__title {
          font-size: 16px;
          font-weight: 600;
          color: var(--tf-text-primary);
          margin: 0 0 16px 0;
        }

        &__content {
          display: flex;
          flex-direction: column;
          gap: 12px;
        }

        &__hint {
          margin: 0;
          font-size: var(--tf-text-xs);
          line-height: 1.6;
          color: var(--tf-text-muted);
        }
      }
    }

    /* 信息条目通用样式 */
    .info-item {
      display: flex;
      font-size: 14px;
      line-height: 1.5;

      label {
        color: var(--tf-text-secondary);
        width: 80px;
        flex-shrink: 0;
      }

      span {
        color: var(--tf-text-primary);
        word-break: break-all;

        &.highlight {
          color: var(--tf-primary);
          font-weight: 600;
        }
      }
    }

    /* 票品摘要 */
    .program-summary {
      display: flex;
      gap: 16px;
      align-items: flex-start;

      &__poster {
        width: 72px;
        height: 96px;
        object-fit: cover;
        border-radius: var(--tf-radius-md);
        border: 1px solid var(--tf-border);
        flex-shrink: 0;
      }

      &__main {
        display: flex;
        flex-direction: column;
        gap: 6px;
        min-width: 0;
      }

      &__title {
        font-size: var(--tf-text-md);
        font-weight: 600;
        color: var(--tf-text-primary);
      }

      &__meta {
        font-size: var(--tf-text-sm);
        color: var(--tf-text-secondary);
      }
    }

    .ticket-lines {
      list-style: none;
      margin: 20px 0 0;
      padding: 0;
      border-top: 1px solid var(--tf-border);

      &__empty {
        margin: 20px 0 0;
        padding-top: 16px;
        border-top: 1px solid var(--tf-border);
        font-size: var(--tf-text-sm);
        color: var(--tf-text-muted);
      }
    }

    .ticket-line {
      display: grid;
      grid-template-columns: minmax(0, 1fr) 96px 56px 96px;
      gap: 12px;
      align-items: center;
      padding: 12px 0;
      border-bottom: 1px solid var(--tf-border);
      font-size: var(--tf-text-base);

      &__seat {
        color: var(--tf-text-primary);
      }

      &__price,
      &__qty {
        color: var(--tf-text-secondary);
        text-align: right;
      }

      &__subtotal {
        color: var(--tf-primary);
        font-weight: 600;
        text-align: right;
      }
    }

    /* 购票人卡片 */
    .ticket-users {
      display: flex;
      gap: 20px;
      flex-wrap: wrap;

      .user-card {
        width: 280px;
        border: 1px solid var(--tf-border);
        border-radius: var(--tf-radius-md);
        overflow: hidden;

        &__header {
          background: var(--tf-bg);
          padding: 12px 16px;
          font-weight: 600;
          color: var(--tf-text-primary);
          border-bottom: 1px solid var(--tf-border);
        }

        &__body {
          padding: 16px;
          display: flex;
          flex-direction: column;
          gap: 12px;
        }
      }
    }

    /* 窄屏：本页原本一个断点都没有。
       .status-header 恒为 flex row，右侧「需付款：￥760.00 + 去支付 + 取消订单」
       在 390px 视口下 right 到 521px，把整页撑出 286px 横向滚动；
       .info-grid 固定 4 列同样放不下。 */
    @media (max-width: 767px) {
      width: min(1200px, 100% - 24px);
      margin: 16px auto 40px;

      .status-header {
        flex-direction: column;
        align-items: stretch;
        gap: 16px;
        padding: 20px;

        &__left .status-title {
          font-size: 22px;
        }

        &__right .price-action-group {
          flex-wrap: wrap;
          gap: 8px;

          .price {
            font-size: 22px;
          }

          .action-btn {
            margin-left: 0;
          }
        }
      }

      .detail-card {
        padding: 16px 12px;

        &__title {
          font-size: 16px;
          margin-bottom: 12px;
          padding-bottom: 10px;
        }
      }

      .info-grid {
        grid-template-columns: repeat(2, minmax(0, 1fr));
        gap: 12px;

        .info-card {
          padding: 16px;
        }
      }

      .info-item label {
        width: 64px;
      }

      /* 4 字标签（配送方式/订单编号）在 2 列网格里 64px 放不下，窄屏改为上下排 */
      .info-item {
        flex-direction: column;
        gap: 2px;

        label {
          width: auto;
        }
      }

      .ticket-users .user-card {
        width: 100%;
      }

      .ticket-line {
        grid-template-columns: minmax(0, 1fr) auto;
        row-gap: 4px;
        font-size: var(--tf-text-sm);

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
