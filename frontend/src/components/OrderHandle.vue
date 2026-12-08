<script setup lang="ts">
import { GripVertical } from 'lucide-vue-next';

defineProps<{ label: string; busy: boolean }>();
const emit = defineEmits<{
  start: [event: DragEvent];
  end: [];
  move: [direction: -1 | 1];
}>();
</script>

<template>
  <span
    class="order-grip"
    role="button"
    :tabindex="busy ? -1 : 0"
    :draggable="!busy"
    :aria-disabled="busy"
    :aria-label="`Изменить порядок: ${label}`"
    aria-keyshortcuts="Alt+ArrowUp Alt+ArrowDown"
    title="Перетащить для изменения порядка"
    @dragstart="emit('start', $event)"
    @dragend="emit('end')"
    @keydown.alt.up.prevent="emit('move', -1)"
    @keydown.alt.down.prevent="emit('move', 1)"
  ><GripVertical :size="16" /></span>
</template>
