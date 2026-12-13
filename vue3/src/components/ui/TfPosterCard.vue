<template>
  <article
    class="tf-poster-card"
    :class="`tf-poster-card--${variant}`"
    role="link"
    tabindex="0"
    @click="$emit('select')"
    @keydown.enter.prevent="$emit('select')"
    @keydown.space.prevent="$emit('select')"
  >
    <div class="tf-poster-card__media">
      <img
        :src="image"
        :alt="title"
        loading="lazy"
        decoding="async"
        class="tf-poster-card__img"
      />
    </div>

    <div class="tf-poster-card__info">
      <h3 class="tf-poster-card__title" :title="title">{{ title }}</h3>
      <p v-if="meta" class="tf-poster-card__meta">{{ meta }}</p>
      <div v-if="price !== undefined && price !== null" class="tf-poster-card__foot">
        <TfPrice :value="price" :suffix="priceSuffix" :size="variant === 'lg' ? 'lg' : 'sm'" />
        <span v-if="actionText" class="tf-poster-card__action">{{ actionText }}</span>
      </div>
    </div>
  </article>
</template>

<script setup lang="ts">
import TfPrice from './TfPrice.vue';

withDefaults(
  defineProps<{
    image: string;
    title: string;
    meta?: string;
    price?: number | string | null;
    priceSuffix?: string;
    actionText?: string;
    variant?: 'lg' | 'sm' | 'row';
  }>(),
  {
    meta: '',
    price: undefined,
    priceSuffix: '起',
    actionText: '',
    variant: 'sm',
  },
);

defineEmits<{
  select: [];
}>();
</script>

<style scoped lang="scss">
.tf-poster-card {
  cursor: pointer;
  color: var(--tf-ink);
  transition: transform var(--tf-dur-base) var(--tf-ease);

  &:hover {
    transform: translateY(-2px);

    .tf-poster-card__title {
      color: var(--tf-stamp-text);
    }

    .tf-poster-card__img {
      transform: scale(1.025);
    }
  }
}

.tf-poster-card__media {
  position: relative;
  overflow: hidden;
  border-radius: var(--tf-radius-xs);
  background: var(--tf-paper-sunken);
  aspect-ratio: 3 / 4;
}

.tf-poster-card__img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
  transition: transform var(--tf-dur-slow) var(--tf-ease);
}

.tf-poster-card__info {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.tf-poster-card__title {
  margin: 0;
  font-size: var(--tf-text-body);
  font-weight: 600;
  line-height: 1.45;
  color: var(--tf-ink);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  transition: color var(--tf-dur-fast) var(--tf-ease);
}

.tf-poster-card__meta {
  margin: 6px 0 0;
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
  line-height: 1.5;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.tf-poster-card__foot {
  margin-top: 10px;
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.tf-poster-card__action {
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-2);
  font-weight: 500;
}

.tf-poster-card--lg {
  display: flex;
  flex-direction: column;
  gap: 14px;

  .tf-poster-card__title {
    font-size: var(--tf-text-card);
    line-height: 1.35;
  }
}

.tf-poster-card--sm {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.tf-poster-card--row {
  display: flex;
  align-items: flex-start;
  gap: 16px;

  .tf-poster-card__media {
    width: 96px;
    flex-shrink: 0;
  }

  .tf-poster-card__info {
    flex: 1;
    padding-top: 2px;
  }

  .tf-poster-card__foot {
    margin-top: auto;
    padding-top: 12px;
  }
}
</style>
