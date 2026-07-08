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
      <div class="order-item" v-for="order in orderList" :key="order.orderNumber">
        <div class="order-item__header">
          <span class="order-item__num">订单号：{{ order.orderNumber }}</span>
          <el-tag :type="getOrderStatusTagType(order.orderStatus)" size="small" round>
            {{ getOrderStatus(order.orderStatus) }}
          </el-tag>
        </div>

        <div class="order-item__body">
          <div class="order-item__show">
            <img
              :src="order.programItemPicture"
              alt=""
              class="order-item__cover"
              loading="lazy"
              decoding="async"
              width="60"
              height="80"
              @error="onImageError"
            />
            <div class="order-item__info">
              <div class="order-item__title">{{ order.programTitle }}</div>
              <div class="order-item__meta">演出场次：{{ order.programShowTime }}</div>
              <div class="order-item__meta">演出场馆：{{ order.programPlace }}</div>
            </div>
          </div>

          <div class="order-item__stats">{{ order.ticketCount }} 张</div>

          <div class="order-item__price-col">
            <div class="order-item__price">￥{{ order.orderPrice }}</div>
          </div>

          <div class="order-item__actions">
            <!-- 用命名路由并显式给出 params：靠字符串拼 URL 一旦路径改了就静默失效 -->
            <el-button
              size="small"
              plain
              @click="router.push({ name: 'orderDetail', params: { orderNumber: order.orderNumber } })"
            >
              订单详情
            </el-button>
            <el-button
              v-if="isPayableStatus(order.orderStatus)"
              size="small"
              type="primary"
              @click="payOrder(order.orderNumber)"
            >
              支付订单
            </el-button>
            <el-button
              v-if="canCancelStatus(order.orderStatus)"
              size="small"
              type="danger"
              plain
              @click="cancelOrder(order.orderNumber)"
            >
              取消订单
            </el-button>
          </div>
        </div>
      </div>

      <!-- 后端 select/list 是强制分页的（默认 20、上限 50），但返回体只有数组、
           没有总数，前端拿不到 totalSize。所以这里不做「第 N / 共 M 页」——
           那需要在不知道 M 的情况下猜，一旦猜错页码就点了没反应。
           只给上一页/下一页，并用手上的条数判断边界。 -->
      <div v-if="orderList.length > 0" class="order-pager">
        <el-button size="small" :disabled="page <= 1 || loading" @click="goPage(page - 1)">
          上一页
        </el-button>
        <span class="order-pager__index">第 {{ page }} 页</span>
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

import { computed, ref, onMounted, onActivated } from 'vue'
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
} from '@/utils/orderStatus'
import { onImageError } from '@/utils/image'
import { useAuth } from '@/composables/useAuth'
import { isSuccessResponse } from '@/utils/response'
import PageCard from '@/components/page-card/index.vue'
import TfEmpty from '@/components/ui/TfEmpty.vue'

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
/** 本页取满一页，才可能有下一页；取不满说明已经到底 */
const hasNextPage = computed(() => orderList.value.length === PAGE_SIZE)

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
function buildListParams() {
  return { userId: userId.value ?? '', page: page.value, size: PAGE_SIZE }
}

async function getOrderList(): Promise<void> {
  loading.value = true
  try {
    const response = await getOrderListApi(buildListParams())
    // 后端 selectList 返回 ApiResponse<List<OrderListVo>>，data 本身就是数组。
    // 之前在 mock 里写成 { list, totalSize }，导致这里 Array.isArray 恒假、
    // 列表永远空态 —— 契约以 controller 签名为准，mock 跟着改。
    orderList.value = Array.isArray(response?.data) ? response.data : []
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
  justify-content: center;
  gap: 12px;
  padding-top: 16px;

  &__index {
    font-size: 13px;
    color: var(--tf-text-secondary);
  }
}

.state-block {
  padding: 40px 24px 56px;
}

.order-list {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.order-item {
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-md);
  overflow: hidden;
  transition: box-shadow 0.2s;

  &:hover {
    box-shadow: var(--tf-shadow-md);
  }

  &__header {
    padding: 10px 16px;
    background: var(--tf-bg);
    border-bottom: 1px solid var(--tf-border);
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
  }

  &__num {
    font-size: 12px;
    color: var(--tf-text-secondary);
    font-family: monospace;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  &__body {
    display: grid;
    /* 固定四列（如 1fr 80px 130px 180px）会在中屏以下横向溢出；
       auto-fit + minmax 让列在窄屏自动折行 */
    grid-template-columns: minmax(200px, 1fr) 70px 110px 150px;
    align-items: center;
    padding: 14px 16px;
    gap: 12px;
  }

  &__show {
    display: flex;
    gap: 12px;
    align-items: flex-start;
    min-width: 0;
  }

  &__cover {
    width: 60px;
    height: 80px;
    object-fit: cover;
    border-radius: var(--tf-radius-sm);
    flex-shrink: 0;
    border: 1px solid var(--tf-border);
    background: var(--tf-bg);
  }

  &__info {
    flex: 1;
    min-width: 0;
  }

  &__title {
    font-size: 14px;
    font-weight: 600;
    color: var(--tf-text-primary);
    margin-bottom: 4px;
    line-height: 1.4;
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    overflow: hidden;
  }

  &__meta {
    font-size: 12px;
    color: var(--tf-text-secondary);
    margin-top: 2px;
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  &__stats {
    text-align: center;
    font-size: 14px;
    font-weight: 600;
    color: var(--tf-text-primary);
  }

  &__price-col {
    text-align: center;
  }

  &__price {
    font-size: 18px;
    font-weight: 700;
    color: var(--tf-primary);
  }

  &__actions {
    display: flex;
    flex-direction: column;
    gap: 8px;
    align-items: stretch;

    /* el-button 相邻时自带 margin-left，纵向排列下会左右错位 */
    :deep(.el-button + .el-button) {
      margin-left: 0;
    }
  }
}

@media (max-width: 991px) {
  .order-item {
    &__body {
      grid-template-columns: 1fr 1fr;
      row-gap: 14px;
    }

    &__show {
      grid-column: 1 / -1;
    }

    &__stats,
    &__price-col {
      text-align: left;
    }

    &__actions {
      grid-column: 1 / -1;
      flex-direction: row;
      flex-wrap: wrap;
      align-items: center;
      justify-content: flex-end;
    }
  }
}
</style>
