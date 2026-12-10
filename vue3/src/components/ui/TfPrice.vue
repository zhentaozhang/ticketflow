<template>
  <span class="tf-price tf-tabular" :class="[`tf-price--${size}`, { 'is-ink': tone === 'ink' }]">
    <span class="tf-price__currency" aria-hidden="true">¥</span>
    <span class="tf-price__amount">{{ formatted }}</span>
    <span v-if="suffix" class="tf-price__suffix">{{ suffix }}</span>
  </span>
</template>

<script setup lang="ts">
import { computed } from 'vue';

const props = withDefaults(
  defineProps<{
    value: number | string | null | undefined;
    suffix?: string;
    size?: 'sm' | 'md' | 'lg' | 'xl';
    tone?: 'stamp' | 'ink';
  }>(),
  {
    suffix: '',
    size: 'md',
    tone: 'stamp',
  },
);

const formatted = computed(() => {
  if (props.value === null || props.value === undefined || props.value === '') {
    return '--';
  }
  return String(props.value);
});
</script>

<style scoped lang="scss">
.tf-price {
  display: inline-flex;
  align-items: baseline;
  gap: 1px;
  color: var(--tf-stamp-text);
  font-weight: 600;
  line-height: 1.1;
  white-space: nowrap;

  &.is-ink {
    color: var(--tf-ink);
  }
}

.tf-price__currency {
  font-size: 0.7em;
  font-weight: 500;
  margin-right: 1px;
}

.tf-price__suffix {
  font-size: 0.65em;
  font-weight: 400;
  color: var(--tf-ink-3);
  margin-left: 3px;
}

.tf-price--sm {
  font-size: 15px;
}

.tf-price--md {
  font-size: 18px;
}

.tf-price--lg {
  font-size: 22px;
}

.tf-price--xl {
  font-family: var(--tf-font-mono);
  font-size: 32px;
  letter-spacing: -0.02em;
}
</style>
