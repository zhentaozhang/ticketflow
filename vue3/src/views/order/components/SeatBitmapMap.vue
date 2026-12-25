<template>
  <div class="seat-bitmap">
    <el-skeleton v-if="loading" :rows="6" animated />
    <TfEmpty v-else-if="!rows.length" icon="ticket" title="暂无座位位图数据" />
    <template v-else>
      <div v-for="(row, rowIndex) in rows" :key="rowIndex" class="seat-bitmap-row">
        <span class="row-label">{{ rowIndex + 1 }} 排</span>
        <button
          v-for="cell in row"
          :key="cell.index"
          class="seat-cell"
          :class="{
            'is-available': cell.available,
            'is-sold': cell.sold,
            'is-locked': !cell.available && !cell.sold,
          }"
          :disabled="!cell.available"
          :title="cell.available ? '可售' : cell.sold ? '已售' : '已锁定'"
        >
          {{ cell.index + 1 }}
        </button>
      </div>
      <p class="legend">
        <span class="dot available" /> 可售
        <span class="dot locked" /> 已锁定
        <span class="dot sold" /> 已售
        <span class="version">版本：{{ vo?.version || '-' }}</span>
      </p>
    </template>
  </div>
</template>

<script setup lang="ts">
/**
 * 轻量座位位图渲染：按拓扑段与位图逐位渲染座位，避免全量 JSON 座位体。
 */
import { ref, watch } from 'vue'
import { getSeatBitmap, buildSeatGrid, type BitmapSeatCell, type SeatBitmapVo } from '@/api/seatBitmap'
import { isSuccessResponse } from '@/utils/response'
import TfEmpty from '@/components/ui/TfEmpty.vue'

const props = defineProps<{
  programId: string | number
  ticketCategoryId: string | number
}>()

const vo = ref<SeatBitmapVo | null>(null)
const rows = ref<BitmapSeatCell[][]>([])
const loading = ref(false)

async function load(): Promise<void> {
  if (!props.programId || !props.ticketCategoryId) return
  loading.value = true
  try {
    const response = await getSeatBitmap(props.programId, props.ticketCategoryId, vo.value?.version)
    if (isSuccessResponse(response) && response.data) {
      vo.value = response.data
      rows.value = buildSeatGrid(response.data)
    }
  } catch {
    rows.value = []
  } finally {
    loading.value = false
  }
}

watch(
  () => [props.programId, props.ticketCategoryId],
  () => {
    vo.value = null
    rows.value = []
    load()
  },
  { immediate: true },
)
</script>

<style scoped lang="scss">
.seat-bitmap {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: center;
}
.seat-bitmap-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
.row-label {
  width: 48px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  text-align: right;
}
.seat-cell {
  width: 26px;
  height: 24px;
  border-radius: 4px;
  border: 1px solid transparent;
  font-size: 10px;
  cursor: pointer;
  background: #c8c9cc;
  color: #fff;
}
.seat-cell.is-available {
  background: #67c23a;
}
.seat-cell.is-sold {
  background: #909399;
}
.seat-cell.is-locked {
  background: #e6a23c;
}
.seat-cell:disabled {
  cursor: not-allowed;
}
.legend {
  margin-top: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.dot {
  display: inline-block;
  width: 10px;
  height: 10px;
  margin: 0 4px 0 12px;
  border-radius: 2px;
}
.dot.available { background: #67c23a; }
.dot.locked { background: #e6a23c; }
.dot.sold { background: #909399; }
.version {
  margin-left: 12px;
}
</style>
