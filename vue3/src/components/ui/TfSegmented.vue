<template>
  <div ref="trackRef" class="tf-segmented" :class="[`tf-segmented--${size}`]" role="tablist">
    <div
      v-if="indicatorReady"
      class="tf-segmented__indicator"
      :style="indicatorStyle"
      aria-hidden="true"
    />
    <button
      v-for="(opt, idx) in options"
      :key="String(opt.value)"
      :ref="(el) => setBtnRef(el, idx)"
      type="button"
      role="tab"
      :aria-selected="opt.value === modelValue"
      class="tf-segmented__item"
      :class="{ 'is-active': opt.value === modelValue }"
      @click="select(opt.value)"
    >
      {{ opt.label }}
    </button>
  </div>
</template>

<script setup lang="ts">
/**
 * 滑动指示器分段控件（借鉴 Bencho Segmented Tabs 设计）
 *
 * 相比 Element Plus 的 el-radio-button：
 * - 无冗余隐藏 radio DOM 与 :deep() 样式覆盖
 * - 激活滑块随当前项位置与宽度平滑过渡（cubic-bezier 弹性曲线）
 * - 支持亮/暗双主题自动适配
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'

export interface SegmentedOption {
  label: string
  value: string | number
}

interface Props {
  modelValue: string | number
  options: readonly SegmentedOption[]
  size?: 'sm' | 'md'
}

const props = withDefaults(defineProps<Props>(), {
  size: 'md',
})

const emit = defineEmits<{
  (e: 'update:modelValue', value: string | number): void
  (e: 'change', value: string | number): void
}>()

const trackRef = ref<HTMLElement | null>(null)
const btnEls = ref<(HTMLElement | null)[]>([])
const indicatorLeft = ref(0)
const indicatorWidth = ref(0)
const indicatorReady = ref(false)

function setBtnRef(el: unknown, index: number): void {
  btnEls.value[index] = (el as HTMLElement | null) ?? null
}

function updateIndicator(): void {
  const activeIndex = props.options.findIndex((opt) => opt.value === props.modelValue)
  const target = btnEls.value[activeIndex]
  const track = trackRef.value
  if (!target || !track) {
    indicatorReady.value = false
    return
  }
  indicatorLeft.value = target.offsetLeft
  indicatorWidth.value = target.offsetWidth
  indicatorReady.value = true
}

const indicatorStyle = computed(() => ({
  width: `${indicatorWidth.value}px`,
  transform: `translateX(${indicatorLeft.value}px)`,
}))

function select(val: string | number): void {
  if (val === props.modelValue) return
  emit('update:modelValue', val)
  emit('change', val)
}

watch(
  () => [props.modelValue, props.options],
  () => {
    void nextTick(updateIndicator)
  },
  { deep: true },
)

let ro: ResizeObserver | null = null

onMounted(() => {
  void nextTick(updateIndicator)
  if (typeof ResizeObserver !== 'undefined' && trackRef.value) {
    ro = new ResizeObserver(() => updateIndicator())
    ro.observe(trackRef.value)
  }
})

onBeforeUnmount(() => {
  ro?.disconnect()
  ro = null
})
</script>

<style scoped lang="scss">
.tf-segmented {
  position: relative;
  display: inline-flex;
  align-items: center;
  padding: 2px;
  background: var(--tf-paper-sunken);
  border: 1px solid var(--tf-line);
  border-radius: var(--tf-radius-sm);
  max-width: 100%;
  overflow-x: auto;
  scrollbar-width: none;

  &::-webkit-scrollbar {
    display: none;
  }

  &__indicator {
    position: absolute;
    top: 2px;
    left: 0;
    height: calc(100% - 4px);
    background: var(--tf-paper-raised);
    border-radius: var(--tf-radius-xs);
    border: 1px solid var(--tf-line-strong);
    transition: transform var(--tf-dur-base) var(--tf-ease),
      width var(--tf-dur-base) var(--tf-ease);
    pointer-events: none;
    z-index: 0;
  }

  &__item {
    position: relative;
    z-index: 1;
    flex-shrink: 0;
    border: 0;
    background: transparent;
    font-family: inherit;
    font-size: var(--tf-text-caption);
    font-weight: 500;
    color: var(--tf-ink-2);
    padding: 5px 14px;
    border-radius: var(--tf-radius-xs);
    cursor: pointer;
    white-space: nowrap;
    user-select: none;
    transition: color var(--tf-dur-fast) var(--tf-ease);

    &:hover:not(.is-active) {
      color: var(--tf-ink);
    }

    &.is-active {
      color: var(--tf-ink);
      font-weight: 600;
    }
  }

  &--sm {
    .tf-segmented__item {
      font-size: var(--tf-text-micro);
      padding: 4px 10px;
    }
  }
}
</style>
