<template>
  <PageCard title="我的订单" flush>
    <template #actions>
      <el-button size="small" text :loading="loading" @click="getOrderList">刷新</el-button>
    </template>

    <!-- 加载与空态必须分开：只用 v-if="orderList.length === 0" 的话，
         首屏请求未返回时也会显示「暂无订单记录」，用户看到的是假空态。 -->
    <div v-if="loading && orderList.length === 0" class="state-block">
      <el-skeleton :rows="4" animated />
    </div>

    <div v-else-if="orderList.length === 0" class="state-block">
      <TfEmpty
        icon="order"
        title="暂无订单记录"
        description="快去挑选心仪的现场演出吧"
      >
        <template #action>
          <router-link :to="{ name: 'Home' }">
            <el-button type="primary" plain size="small">去看看演出</el-button>
          </router-link>
        </template>
      </TfEmpty>
    </div>

    <div class="order-list" v-else>
      <div class="order-table-head" aria-hidden="true">
        <span>订单号</span>
        <span>演出</span>
        <span>场次</span>
        <span>金额</span>
        <span>状态</span>
        <span class="order-table-head__right">操作</span>
      </div>

      <div class="order-row" v-for="order in orderList" :key="order.orderNumber">
        <div class="order-row__num tf-mono">{{ order.orderNumber }}</div>

        <div class="order-row__show">
          <img
            :src="order.programItemPicture"
            alt=""
            class="order-row__cover"
            loading="lazy"
            decoding="async"
            width="48"
            height="64"
            @error="onImageError"
          />
          <div class="order-row__info">
            <div class="order-row__title">{{ order.programTitle }}</div>
            <div class="order-row__meta">{{ order.programPlace }} · {{ order.ticketCount }} 张</div>
          </div>
        </div>

        <div class="order-row__time tf-mono">{{ order.programShowTime }}</div>

        <div class="order-row__price tf-mono">¥{{ order.orderPrice }}</div>

        <div class="order-row__status">
          <TfStatus
            :label="getOrderStatus(order.orderStatus)"
            :tone="getOrderStatusTagType(order.orderStatus) === 'warning' ? 'warning' : getOrderStatusTagType(order.orderStatus) === 'success' ? 'success' : 'muted'"
          />
        </div>

        <div class="order-row__actions">
          <el-button
            v-if="isPayableStatus(order.orderStatus)"
            size="small"
            type="primary"
            @click="payOrder(order.orderNumber)"
          >
            去支付
          </el-button>
          <el-button
            v-else
            size="small"
            plain
            @click="router.push({ name: 'orderDetail', params: { orderNumber: order.orderNumber } })"
          >
            详情
          </el-button>
          <button
            v-if="isPayableStatus(order.orderStatus)"
            type="button"
            class="row-text-link"
            @click="router.push({ name: 'orderDetail', params: { orderNumber: order.orderNumber } })"
          >
            详情
          </button>
          <button
            v-if="canCancelStatus(order.orderStatus)"
            type="button"
            class="row-text-link row-text-link--danger"
            @click="cancelOrder(order.orderNumber)"
          >
            取消
          </button>
        </div>
      </div>

      <div v-if="orderList.length > 0" class="order-pager">
        <el-button size="small" :disabled="page <= 1 || loading" @click="goPage(page - 1)">
          上一页
        </el-button>
        <span class="order-pager__index tf-mono">第 {{ page }} 页</span>
        <el-button size="small" :disabled="!hasNextPage || loading" @click="goPage(page + 1)">
          下一页
        </el-button>
      </div>
    </div>
  </PageCard>
</template>

<script setup lang="ts">
/**
 * 组件名固定为 OrderManagement
 *
 * keep-alive 的 include 匹配的是组件 name。SFC 不声明时取文件名，
 * 本文件叫 index.vue，编译后 __name 是 "index" —— 与 App.vue 里的
 * 缓存名单（'OrderManagement'）永远匹配不上，缓存实际没有生效。
 */
defineOptions({ name: 'OrderManagement' })

import { ref, onMounted, onActivated } from 'vue'
import { useRouter } from 'vue-router'
import { cancelOrderApi, getOrderListApi } from '@/api/order'
import type { OrderListItemVo } from '@/types/api'
import { toast } from '@/utils/toast'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import {
  getOrderStatus,
  getOrderStatusTagType,
  canCancelStatus,
  isPayableStatus,
  getNextPageProbeParams,
} from '@/utils/orderStatus'
import { onImageError } from '@/utils/image'
import { useAuth } from '@/composables/useAuth'
import { isSuccessResponse } from '@/utils/response'
import PageCard from '@/components/page-card/index.vue'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import TfStatus from '@/components/ui/TfStatus.vue'

const router = useRouter()
const { userId } = useAuth()
const orderList = ref<OrderListItemVo[]>([])
const loading = ref(false)

/**
 * 一次取多少条
 *
 * 后端 OrderService.selectList 的 ORDER_LIST_DEFAULT_PAGE_SIZE 是 20、
 * 上限 50，且强制 `limit offset, size`。必须传分页参数：不传就只能拿到
 * 最新 20 条、也没有翻页入口，订单超过 20 笔的用户看不到更早的订单，
 * 页面看起来像「数据丢了」。
 */
const PAGE_SIZE = 10
const page = ref(1)
/**
 * 是否还有下一页。
 *
 * 不能只靠「本页满 10 条」判断：订单数恰好是 10 的整数倍时，
 * 最后一页也是满的，会多出一次空翻页。这里在本页满时补一次 page+1&size=1
 * 的轻量探测；探测失败时保守地保留「有下一页」，让用户可以重试。
 */
const hasNextPage = ref(false)

/**
 * 列表请求参数
 *
 * userId 仍然要传：后端 OrderListDto.userId 标了 @NotNull，
 * 且 OrderService.resolveCurrentUserId 只把它当兜底 —— 网关从 token
 * 解析出的身份优先，前端传值不会造成越权。
 *
 * 注意必须在请求时取值，不能提到模块/setup 顶层算一次：本页在
 * keep-alive 名单里，退出登录后换账号再进来时组件不会重建，
 * 顶层算出的旧 userId 会一直跟着（表现是看到上一个账号的订单）。
 */
function buildListParams(targetPage = page.value, size = PAGE_SIZE) {
  return { userId: userId.value ?? '', page: targetPage, size }
}

async function getOrderList(): Promise<void> {
  loading.value = true
  try {
    const response = await getOrderListApi(buildListParams())
    // 后端 selectList 返回 ApiResponse<List<OrderListVo>>，data 本身就是数组。
    // 之前在 mock 里写成 { list, totalSize }，导致这里 Array.isArray 恒假、
    // 列表永远空态 —— 契约以 controller 签名为准，mock 跟着改。
    orderList.value = Array.isArray(response?.data) ? response.data : []
    hasNextPage.value = orderList.value.length === PAGE_SIZE
    if (hasNextPage.value) {
      try {
        const probe = getNextPageProbeParams(page.value, PAGE_SIZE)
        const next = await getOrderListApi(buildListParams(probe.page, probe.size))
        hasNextPage.value = Array.isArray(next?.data) && next.data.length > 0
      } catch {
        // 探测失败保留 true，用户点下一页会得到真实结果
      }
    }
  } catch {
    // 接口失败时保留上一次的列表（若有），避免用户从一个有数据的页面
    // 点进来时突然变成空态；错误提示由请求层统一弹出
  } finally {
    loading.value = false
  }
}

/**
 * 翻页
 *
 * 翻页时清空列表：否则新页数据到达前会短暂显示上一页的内容，
 * 用户会以为翻页没生效又点一次。
 */
async function goPage(next: number): Promise<void> {
  if (next < 1 || next === page.value) return
  page.value = next
  orderList.value = []
  await getOrderList()
}

/**
 * 取消订单
 *
 * 必须二次确认：这行的按钮和「订单详情」紧挨着，误触就直接把一个待支付订单
 * 关闭掉了，而后端取消是终态、无法撤销。
 */
async function cancelOrder(orderNumber: string): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确定要取消订单 ${orderNumber} 吗？取消后座位将被释放，无法恢复。`,
      '取消订单',
      { type: 'warning', confirmButtonText: '确定取消', cancelButtonText: '再想想' },
    )
  } catch {
    return
  }

  try {
    const response = await cancelOrderApi({ orderNumber })
    if (isSuccessResponse(response)) {
      toast.success('订单已取消')
      await getOrderList()
      // 取消后当前页可能已经空了：退到上一页，避免用户停在一个空列表上
      if (orderList.value.length === 0 && page.value > 1) {
        page.value -= 1
        await getOrderList()
      }
    } else {
      toast.error(response?.message || '取消失败，请稍后重试')
    }
  } catch {
    // 错误提示由请求层统一弹出
  }
}

function payOrder(orderNumber: string): void {
  router.replace({ name: 'PayMethod', params: { orderNumber } })
}

onMounted(() => {
  void getOrderList()
})

// 本页在 keep-alive 缓存名单里：从支付页返回、或从订单详情取消订单后回到列表，
// onMounted 不会再触发，订单状态会停留在进入本页时的旧快照。
// 首次进入已经由 onMounted 加载，这里跳过第一次激活避免重复请求。
const isFirstActivate = ref(true)
onActivated(() => {
  if (isFirstActivate.value) {
    isFirstActivate.value = false
    return
  }
  void getOrderList()
})
</script>

<style scoped lang="scss">
.order-pager {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  padding-top: 24px;

  &__index {
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-3);
  }
}

.state-block {
  padding: 40px 0 56px;
}

.order-list {
  display: flex;
  flex-direction: column;
}

.order-table-head {
  display: grid;
  grid-template-columns: 140px minmax(200px, 1.5fr) 136px 96px 88px 116px;
  gap: 16px;
  padding: 12px 0;
  border-bottom: 1px solid var(--tf-line-strong);
  font-family: var(--tf-font-mono);
  font-size: var(--tf-text-label);
  letter-spacing: 0.08em;
  color: var(--tf-ink-3);

  &__right {
    text-align: right;
  }
}

.order-row {
  display: grid;
  grid-template-columns: 140px minmax(200px, 1.5fr) 136px 96px 88px 116px;
  gap: 16px;
  align-items: center;
  padding: 18px 0;
  border-bottom: 1px solid var(--tf-line);

  &__num {
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-3);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  &__show {
    display: flex;
    gap: 12px;
    align-items: center;
    min-width: 0;
  }

  &__cover {
    width: 48px;
    height: 64px;
    object-fit: cover;
    border-radius: var(--tf-radius-xs);
    flex-shrink: 0;
    background: var(--tf-paper-sunken);
  }

  &__info {
    flex: 1;
    min-width: 0;
  }

  &__title {
    font-size: var(--tf-text-caption);
    font-weight: 600;
    color: var(--tf-ink);
    line-height: 1.4;
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    overflow: hidden;
  }

  &__meta {
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-3);
    margin-top: 3px;
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  &__time {
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-2);
  }

  &__price {
    font-size: var(--tf-text-body);
    font-weight: 600;
    color: var(--tf-stamp-text);
  }

  &__actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: flex-end;
    gap: 8px;
  }
}

.row-text-link {
  background: transparent;
  border: 0;
  padding: 2px 4px;
  font-family: inherit;
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-2);
  cursor: pointer;

  &:hover {
    color: var(--tf-ink);
    text-decoration: underline;
  }

  &--danger {
    color: var(--tf-ink-3);

    &:hover {
      color: var(--tf-stamp-text);
    }
  }
}

@media (max-width: 991px) {
  .order-table-head {
    display: none;
  }

  .order-row {
    grid-template-columns: 1fr auto;
    gap: 10px 12px;

    &__num {
      grid-column: 1;
    }

    &__status {
      grid-column: 2;
      justify-self: end;
    }

    &__show {
      grid-column: 1 / -1;
    }

    &__time {
      grid-column: 1;
    }

    &__price {
      grid-column: 2;
      justify-self: end;
    }

    &__actions {
      grid-column: 1 / -1;
      justify-content: flex-end;
    }
  }
}
</style>
