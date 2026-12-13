<template>
  <section class="section-block">
    <div class="section-block__header">
      <div class="section-block__title">
        实名观演人
        <span class="sub-tip">
          需为每张票选择一位观演人（共 {{ requiredCount }} 位，已选 {{ selectedIds.length }} 位），入场时需携带对应证件
        </span>
      </div>
      <el-button type="primary" size="small" plain @click="emit('add')">+ 新增观演人</el-button>
    </div>

    <div v-if="list.length" class="ticket-user-grid">
      <button
        v-for="item in list"
        :key="item.id"
        type="button"
        class="user-pill"
        :class="{
          'is-selected': selectedSet.has(item.id),
          'is-disabled': isDisabled(item.id),
        }"
        :disabled="isDisabled(item.id)"
        :aria-pressed="selectedSet.has(item.id)"
        @click="onToggle(item.id, !selectedSet.has(item.id))"
      >
        <div class="user-pill__info">
          <span class="user-pill__name">{{ item.relName }}</span>
          <span class="user-pill__id tf-tabular">
            {{ getIdTypeName(item.idType) }} {{ maskIdNumber(item.idNumber) }}
          </span>
        </div>
        <span class="user-pill__check" aria-hidden="true">
          <el-icon v-if="selectedSet.has(item.id)" :size="13"><Check /></el-icon>
        </span>
      </button>
    </div>

    <TfEmpty
      v-else-if="!loading"
      size="sm"
      icon="user"
      title="还没有实名观演人"
      description="请先添加至少一位实名观演人后再下单"
    >
      <template #action>
        <el-button type="primary" size="small" @click="emit('add')">立即添加</el-button>
      </template>
    </TfEmpty>

    <el-skeleton v-else :rows="1" animated />
  </section>
</template>

<script setup lang="ts">
/**
 * 下单页 - 实名观演人选择。
 *
 * 勾选态不由子组件维护：父级持有 selectedIds，子组件只发事件，
 * model-value 完全由 selectedIds 派生 —— 若用 `:value` + `@change` 手动
 * push/filter，任何重渲染都会让 UI 与数据脱节。
 */
import { computed } from 'vue'
import { Check } from '@element-plus/icons-vue'
import { toast } from '@/utils/toast'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import { getIdTypeName } from '@/utils/idType'
import { maskIdNumber } from '@/utils/mask'
import type { TicketUserVo } from '@/types/api'

interface Props {
  list: TicketUserVo[]
  /** 已勾选的观演人 id */
  selectedIds: Array<string | number>
  /** 需要勾选的数量 = 购票张数 */
  requiredCount: number
  loading?: boolean
}

const props = withDefaults(defineProps<Props>(), { loading: false })

const emit = defineEmits<{
  (e: 'update:selectedIds', ids: Array<string | number>): void
  (e: 'add'): void
}>()

const selectedSet = computed(() => new Set(props.selectedIds))

/** 未选中且已选满时禁用其余项，避免用户点了才被提示 */
function isDisabled(id: string | number): boolean {
  return !selectedSet.value.has(id) && props.selectedIds.length >= props.requiredCount
}

function onToggle(id: string | number, checked: boolean): void {
  if (!checked) {
    emit(
      'update:selectedIds',
      props.selectedIds.filter((item) => item !== id),
    )
    return
  }
  if (props.selectedIds.length >= props.requiredCount) {
    toast.warning(`最多选择 ${props.requiredCount} 位观演人`)
    return
  }
  if (!selectedSet.value.has(id)) {
    emit('update:selectedIds', [...props.selectedIds, id])
  }
}
</script>

<style scoped lang="scss">
.section-block {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding-bottom: 24px;
  border-bottom: 1px solid var(--tf-line);
}

.section-block__header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
}

.section-block__title {
  font-size: var(--tf-text-body);
  font-weight: 600;
  color: var(--tf-ink);
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;

  .sub-tip {
    font-size: var(--tf-text-micro);
    font-weight: 400;
    color: var(--tf-ink-3);
  }
}

.ticket-user-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.user-pill {
  display: flex;
  justify-content: space-between;
  align-items: center;
  text-align: left;
  font-family: inherit;
  cursor: pointer;
  padding: 14px 16px;
  border: 1px solid var(--tf-line);
  border-radius: var(--tf-radius-sm);
  background: transparent;
  transition: border-color var(--tf-dur-fast) var(--tf-ease),
    background-color var(--tf-dur-fast) var(--tf-ease);

  &:hover:not(:disabled) {
    border-color: var(--tf-line-strong);
    background: var(--tf-paper-sunken);
  }

  &.is-selected {
    border-color: var(--tf-ink);
    background: var(--tf-paper-sunken);

    .user-pill__check {
      background: var(--tf-ink);
      border-color: var(--tf-ink);
      color: var(--tf-on-ink);
    }
  }

  &.is-disabled {
    opacity: 0.45;
    cursor: not-allowed;
  }

  &__info {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
  }

  &__name {
    font-size: var(--tf-text-body);
    font-weight: 600;
    color: var(--tf-ink);
  }

  &__id {
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-3);
    font-family: var(--tf-font-mono);
  }

  &__check {
    width: 18px;
    height: 18px;
    border-radius: var(--tf-radius-xs);
    border: 1.5px solid var(--tf-line-strong);
    background: transparent;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
    transition: background-color var(--tf-dur-fast) var(--tf-ease),
      border-color var(--tf-dur-fast) var(--tf-ease);
  }
}

@media (max-width: 767px) {
  .ticket-user-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .section-block__header {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>
