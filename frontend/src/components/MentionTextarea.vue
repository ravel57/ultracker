<script setup lang="ts">
import { computed, nextTick, ref, useId, watch } from 'vue';
import { locale } from '../i18n';
import type { User } from '../types';

const props = defineProps<{ modelValue: string; users: User[]; placeholder: string }>();
const emit = defineEmits<{
  'update:modelValue': [value: string];
  'files': [files: File[]];
}>();
const input = ref<HTMLTextAreaElement>();
const listId = useId();
const match = ref<{ start: number; end: number; query: string } | null>(null);
const active = ref(0);
let composing = false;

const suggestions = computed(() => {
  if (!match.value) return [];
  const query = match.value.query.toLowerCase();
  return props.users
    .filter((user) => user.handle.toLowerCase().includes(query) || user.name.toLowerCase().includes(query))
    .sort((a, b) => Number(b.handle.toLowerCase().startsWith(query)) - Number(a.handle.toLowerCase().startsWith(query)) ||
      a.name.localeCompare(b.name) || a.handle.localeCompare(b.handle))
    .slice(0, 8);
});

function updateMatch() {
  const box = input.value;
  if (!box || composing || box.selectionStart !== box.selectionEnd) {
    match.value = null;
    return;
  }
  const before = box.value.slice(0, box.selectionStart);
  const fragment = before.match(/(?:^|[^\p{L}\p{N}_.+@-])@([\p{L}\p{N}_.-]*)$/u);
  if (!fragment) {
    match.value = null;
    return;
  }
  const query = fragment[1];
  const start = before.length - query.length - 1;
  const suffix = box.value.slice(box.selectionEnd).match(/^[\p{L}\p{N}_.-]+/u)?.[0] || '';
  if (match.value?.query !== query || match.value?.start !== start) active.value = 0;
  match.value = { start, end: box.selectionEnd + suffix.length, query };
}

function updateText() {
  if (!input.value) return;
  emit('update:modelValue', input.value.value);
  updateMatch();
}

function startComposition() {
  composing = true;
  match.value = null;
}

function finishComposition() {
  composing = false;
  updateText();
}

function choose(user: User) {
  const box = input.value;
  if (!match.value || !box) return;
  const { start, end } = match.value;
  const suffix = box.value.slice(end);
  const mention = `@${user.handle}`;
  const separator = !suffix || /^[\p{L}\p{N}@]/u.test(suffix) ? ' ' : '';
  const position = start + mention.length + (separator || suffix.startsWith(' ') ? 1 : 0);
  emit('update:modelValue', box.value.slice(0, start) + mention + separator + suffix);
  match.value = null;
  nextTick(() => {
    box.focus();
    box.setSelectionRange(position, position);
  });
}

function onKeydown(event: KeyboardEvent) {
  if (event.isComposing || event.altKey || event.ctrlKey || event.metaKey || !suggestions.value.length) return;
  const length = suggestions.value.length;
  const index = Math.min(active.value, length - 1);
  switch (event.key) {
    case 'ArrowDown':
    case 'ArrowUp':
      event.preventDefault();
      active.value = (index + (event.key === 'ArrowDown' ? 1 : length - 1)) % length;
      break;
    case 'Enter':
      if (event.shiftKey) break;
      event.preventDefault();
      choose(suggestions.value[index]);
      break;
    case 'Tab':
      if (event.shiftKey) break;
      event.preventDefault();
      choose(suggestions.value[index]);
      break;
    case 'Escape':
      event.preventDefault();
      event.stopPropagation();
      match.value = null;
      break;
  }
}

function onKeyup(event: KeyboardEvent) {
  if (['ArrowLeft', 'ArrowRight', 'Home', 'End', 'PageUp', 'PageDown'].includes(event.key)) updateMatch();
}

function onPaste(event: ClipboardEvent) {
  const items = event.clipboardData?.items;
  if (!items) return;
  const images: File[] = [];
  for (const item of Array.from(items)) {
    if (item.kind === 'file' && item.type.startsWith('image/')) {
      const f = item.getAsFile();
      if (f) images.push(f);
    }
  }
  if (images.length) {
    event.preventDefault();
    emit('files', images);
  }
}

function onDrop(event: DragEvent) {
  const files = event.dataTransfer?.files;
  if (!files?.length) return;
  const images = Array.from(files).filter((f) => f.type.startsWith('image/'));
  if (images.length) {
    event.preventDefault();
    emit('files', images);
  }
}

function insertAtCursor(snippet: string) {
  const box = input.value;
  if (!box) {
    emit('update:modelValue', props.modelValue ? `${props.modelValue}\n${snippet}` : snippet);
    return;
  }
  const start = box.selectionStart ?? props.modelValue.length;
  const end = box.selectionEnd ?? start;
  const next = props.modelValue.slice(0, start) + snippet + props.modelValue.slice(end);
  emit('update:modelValue', next);
  const pos = start + snippet.length;
  nextTick(() => {
    box.focus();
    box.setSelectionRange(pos, pos);
  });
}

watch(() => props.modelValue, (value) => { if (!value) match.value = null; });
defineExpose({ focus: () => input.value?.focus(), insertAtCursor });
</script>

<template>
  <div class="mention-composer">
    <textarea
      ref="input" class="textarea" rows="3" :placeholder="placeholder" :aria-label="locale === 'en' ? 'Comment' : 'Комментарий'"
      :value="modelValue" aria-autocomplete="list" :aria-controls="suggestions.length ? listId : undefined"
      :aria-activedescendant="suggestions.length ? `${listId}-${Math.min(active, suggestions.length - 1)}` : undefined"
      @input="updateText" @click="updateMatch" @keyup="onKeyup" @keydown="onKeydown"
      @compositionstart="startComposition" @compositionend="finishComposition"
      @paste="onPaste" @dragover.prevent @drop="onDrop"
      @blur="match = null"
    />
    <ul v-if="suggestions.length" :id="listId" class="mention-list" role="listbox" :aria-label="locale === 'en' ? 'Mention a user' : 'Упомянуть пользователя'">
      <li v-for="(user, index) in suggestions" :id="`${listId}-${index}`" :key="user.id" role="option"
        :aria-selected="Math.min(active, suggestions.length - 1) === index"
        @pointerenter="active = index" @mousedown.prevent @click="choose(user)">
        <span>{{ user.name }}</span><span class="mono">@{{ user.handle }}</span>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.mention-composer { position: relative; }
.mention-list { position: absolute; z-index: 8; bottom: calc(100% + 4px); inset-inline: 0; max-height: 210px; overflow-y: auto;
  list-style: none; margin: 0; padding: 4px; background: var(--bg-panel); border: 1px solid var(--border-strong);
  border-radius: var(--radius-sm); box-shadow: var(--shadow-popover); }
.mention-list li { display: flex; gap: 8px; padding: 6px 8px; border-radius: var(--radius-sm); cursor: pointer; }
.mention-list li[aria-selected="true"] { background: var(--bg-selected); }
.mention-list .mono { color: var(--text-muted); overflow-wrap: anywhere; }
</style>
