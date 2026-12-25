<template>
  <el-dialog
    :model-value="visible"
    width="420px"
    :close-on-click-modal="false"
    :close-on-press-escape="false"
    :show-close="false"
    title="正在排队"
    @update:model-value="onVisibleChange"
  >
    <div class="waiting-room-body">
      <p class="position">当前位次：<strong>{{ state?.seq ?? '-' }}</strong></p>
      <p class="ahead">前方还有 <strong>{{ state?.aheadCount ?? '-' }}</strong> 人</p>
      <p class="estimate">预计等待约 {{ state?.estimatedSeconds ?? '-' }} 秒</p>
      <el-progress :percentage="progress" :show-text="false" />
      <p class="tip">请勿关闭页面，放行后将自动进入下单</p>
    </div>
  </el-dialog>
</template>

<script setup lang="ts">
/**
 * 虚拟排队室进度浮层：轮询排队进度，拿到准入通行证后自动放行。
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { toast } from '@/utils/toast'
import { isSuccessResponse } from '@/utils/response'
import { pollWaitingRoom, saveAdmissionPass, type WaitingRoomVo } from '@/api/waitingRoom'

const props = defineProps<{
  modelValue: boolean
  programId: string | number
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'admitted', pass: string): void
}>()

const state = ref<WaitingRoomVo | null>(null)
let timer: ReturnType<typeof setInterval> | null = null

const visible = computed(() => props.modelValue)
const progress = computed(() => {
  if (!state.value) return 0
  if (state.value.admitted) return 100
  const total = state.value.seq || 1
  return Math.min(99, Math.max(0, Math.round((state.value.cursor / total) * 100)))
})

function stopPolling(): void {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

function handleState(vo: WaitingRoomVo): void {
  state.value = vo
  if (vo.admitted) {
    stopPolling()
    if (vo.admissionPass) {
      saveAdmissionPass(vo.admissionPass)
      emit('admitted', vo.admissionPass)
    }
    emit('update:modelValue', false)
  }
}

async function poll(): Promise<void> {
  try {
    const response = await pollWaitingRoom(props.programId)
    if (isSuccessResponse(response) && response.data) {
      handleState(response.data)
    }
  } catch {
    // 轮询瞬时失败不打断排队，等待下一次轮询
  }
}

function startPolling(): void {
  stopPolling()
  poll()
  timer = setInterval(poll, 2000)
}

function onVisibleChange(value: boolean): void {
  if (!value) {
    stopPolling()
  }
  emit('update:modelValue', value)
}

watch(
  () => props.modelValue,
  (value) => {
    if (value) {
      startPolling()
    } else {
      stopPolling()
    }
  },
  { immediate: true },
)

watch(
  () => props.programId,
  () => {
    state.value = null
    if (props.modelValue) {
      startPolling()
    }
  },
)

onBeforeUnmount(stopPolling)
</script>

<style scoped lang="scss">
.waiting-room-body {
  text-align: center;
  line-height: 1.8;
}
.position strong,
.ahead strong {
  font-size: 20px;
  color: var(--el-color-primary);
}
.tip {
  margin-top: 12px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
