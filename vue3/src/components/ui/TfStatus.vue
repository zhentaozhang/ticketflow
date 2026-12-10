<template>
  <span class="tf-status" :class="`tf-status--${tone}`">
    <span class="tf-status__dot" aria-hidden="true" />
    <span class="tf-status__text">
      <slot>{{ label }}</slot>
    </span>
  </span>
</template>

<script setup lang="ts">
withDefaults(
  defineProps<{
    label?: string;
    tone?: 'neutral' | 'stamp' | 'success' | 'warning' | 'muted';
  }>(),
  {
    label: '',
    tone: 'neutral',
  },
);
</script>

<style scoped lang="scss">
.tf-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--tf-text-micro);
  font-weight: 500;
  line-height: 1.2;
  color: var(--tf-ink-2);
  white-space: nowrap;
}

.tf-status__dot {
  width: 6px;
  height: 6px;
  border-radius: var(--tf-radius-pill);
  background: var(--tf-ink-3);
  flex-shrink: 0;
}

.tf-status--stamp {
  color: var(--tf-stamp-text);

  .tf-status__dot {
    background: var(--tf-stamp);
  }
}

.tf-status--success {
  color: var(--tf-ink-2);

  .tf-status__dot {
    background: var(--tf-success);
  }
}

.tf-status--warning {
  color: var(--tf-ink-2);

  .tf-status__dot {
    background: var(--tf-warning);
  }
}

.tf-status--muted {
  color: var(--tf-ink-3);

  .tf-status__dot {
    background: var(--tf-line-strong);
  }
}
</style>
