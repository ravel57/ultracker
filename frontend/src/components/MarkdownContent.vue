<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { X } from 'lucide-vue-next';
import { renderMarkdown } from '../utils/markdown';

const props = defineProps<{
  source: string;
  placeholder?: string;
}>();

const html = computed(() => renderMarkdown(props.source || ''));
const lightboxSrc = ref<string | null>(null);
const lightboxAlt = ref('');

function onContentClick(e: MouseEvent) {
  const target = e.target as HTMLElement | null;
  if (target && target.tagName === 'IMG') {
    const img = target as HTMLImageElement;
    e.stopPropagation();
    lightboxSrc.value = img.src;
    lightboxAlt.value = img.alt || '';
  }
}

function closeLightbox() {
  lightboxSrc.value = null;
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape' && lightboxSrc.value) {
    closeLightbox();
  }
}

onMounted(() => window.addEventListener('keydown', onKeydown));
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown));
</script>

<template>
  <div v-if="source && source.trim()" class="md-content" @click="onContentClick" v-html="html" />
  <div v-else-if="placeholder" class="md-placeholder">{{ placeholder }}</div>

  <Teleport to="body">
    <div v-if="lightboxSrc" class="md-lightbox" role="dialog" aria-modal="true" @click="closeLightbox">
      <button type="button" class="md-lightbox-close" aria-label="Закрыть" @click.stop="closeLightbox">
        <X :size="20" />
      </button>
      <img :src="lightboxSrc" :alt="lightboxAlt" class="md-lightbox-img" @click.stop />
    </div>
  </Teleport>
</template>
