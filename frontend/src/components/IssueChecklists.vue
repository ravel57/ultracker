<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { Plus, Trash2 } from 'lucide-vue-next';
import { sendKeepaliveJson } from '../api';
import type { ChecklistItem, Issue } from '../types';
import { locale } from '../i18n';
import { mutate } from '../store';
import { registerActiveFieldFlusher } from '../utils/flushEdits';

type Draft = { id?: string; title: string; items: (Omit<ChecklistItem, 'id'> & { id?: string })[] };
const props = defineProps<{ issue: Issue; editable: boolean }>();
const draft = ref<Draft[] | null>(null);
const version = ref('');
const busy = ref(false);
const en = computed(() => locale.value === 'en');
const lists = computed(() => props.issue.checklists || []);
const progress = computed(() => {
  const items = lists.value.flatMap((list) => list.items);
  return { done: items.filter((item) => item.done).length, total: items.length };
});

watch(() => [props.issue.id, props.editable], () => { draft.value = null; });

function copyLists(): Draft[] {
  return lists.value.map((list) => ({ ...list, items: list.items.map((item) => ({ ...item })) }));
}

function edit() {
  version.value = props.issue.updatedAt;
  draft.value = copyLists();
  if (!draft.value.length) draft.value.push({ title: '', items: [] });
}

async function save(checklists: Draft[], expectedUpdatedAt: string, closeAfter = true) {
  if (busy.value) return;
  busy.value = true;
  try {
    const reply = await mutate(`/api/ui/issues/${props.issue.id}/checklists`, 'PUT', { checklists, expectedUpdatedAt });
    if (reply.ok) {
      version.value = props.issue.updatedAt;
      if (closeAfter) draft.value = null;
    }
  } finally {
    busy.value = false;
  }
}

async function autoSaveDraft(closeAfter = false) {
  const cleaned = normalizedDraftToSave();
  if (!cleaned) {
    if (closeAfter) draft.value = null;
    return;
  }
  await save(cleaned, version.value || props.issue.updatedAt, closeAfter);
}

async function toggle(listId: string, itemId: string) {
  const next = copyLists();
  const item = next.find((list) => list.id === listId)?.items.find((entry) => entry.id === itemId);
  if (!item) return;
  item.done = !item.done;
  await save(next, props.issue.updatedAt);
}

function normalizedDraftToSave(): Draft[] | null {
  if (!draft.value || !props.editable || busy.value) return null;
  const cleaned: Draft[] = draft.value
    .map((list) => ({
      ...list,
      title: list.title.trim(),
      items: list.items
        .map((item) => ({ ...item, text: item.text.trim() }))
        .filter((item) => item.text.length > 0),
    }))
    .filter((list) => list.title.length > 0);
  const currentNorm = lists.value.map((list) => ({
    id: list.id,
    title: list.title.trim(),
    items: list.items.map((item) => ({ id: item.id, text: item.text.trim(), done: item.done })),
  }));
  if (JSON.stringify(cleaned) === JSON.stringify(currentNorm)) return null;
  return cleaned;
}

const unregisterFlusher = registerActiveFieldFlusher(({ keepalive }) => {
  const cleaned = normalizedDraftToSave();
  if (!cleaned) return;
  const payload = { checklists: cleaned, expectedUpdatedAt: version.value || props.issue.updatedAt };
  if (keepalive) {
    draft.value = null;
    sendKeepaliveJson(`/api/ui/issues/${props.issue.id}/checklists`, 'PUT', payload);
    return;
  }
  return save(cleaned, payload.expectedUpdatedAt);
});

onUnmounted(unregisterFlusher);
</script>

<template>
  <div v-if="editable || lists.length">
    <div class="sec-head-line">
      <span class="sec-label">{{ en ? 'Checklists' : 'Чек-листы' }}</span>
      <span v-if="progress.total" class="badge mono">{{ progress.done }} / {{ progress.total }}</span>
      <button v-if="editable && !draft" type="button" class="btn btn-sm" @click="edit">
        {{ lists.length ? (en ? 'Edit' : 'Редактировать') : (en ? 'Add checklist' : 'Добавить чек-лист') }}
      </button>
    </div>

    <form v-if="draft" class="checklists" @submit.prevent="autoSaveDraft(true)">
      <fieldset :disabled="busy">
        <div v-for="(list, listIndex) in draft" :key="list.id || listIndex" class="checklist">
          <div class="checklist-row">
            <input v-model="list.title" class="input" required maxlength="200" :placeholder="en ? 'Checklist name' : 'Название чек-листа'" :aria-label="en ? 'Checklist name' : 'Название чек-листа'" @blur="autoSaveDraft(false)">
            <button type="button" class="btn btn-ghost btn-sm" :aria-label="en ? 'Delete checklist' : 'Удалить чек-лист'" @click="draft.splice(listIndex, 1); void autoSaveDraft(false)"><Trash2 :size="13" /></button>
          </div>
          <div v-for="(item, itemIndex) in list.items" :key="item.id || itemIndex" class="checklist-row">
            <input v-model="item.done" type="checkbox" :aria-label="en ? 'Done' : 'Выполнено'" @change="autoSaveDraft(false)">
            <input v-model="item.text" class="input" required maxlength="1000" :placeholder="en ? 'Item' : 'Пункт'" :aria-label="en ? 'Item' : 'Пункт'" @blur="autoSaveDraft(false)">
            <button type="button" class="btn btn-ghost btn-sm" :aria-label="en ? 'Delete item' : 'Удалить пункт'" @click="list.items.splice(itemIndex, 1); void autoSaveDraft(false)"><Trash2 :size="13" /></button>
          </div>
          <button type="button" class="btn btn-sm" @click="list.items.push({ text: '', done: false })"><Plus :size="12" />{{ en ? 'Add item' : 'Добавить пункт' }}</button>
        </div>
        <div class="checklist-row">
          <button type="button" class="btn btn-sm" @click="draft.push({ title: '', items: [] })"><Plus :size="12" />{{ en ? 'Add checklist' : 'Добавить чек-лист' }}</button>
          <button type="submit" class="btn btn-sm">{{ en ? 'Done' : 'Готово' }}</button>
        </div>
      </fieldset>
    </form>

    <div v-else class="checklists">
      <div v-for="list in lists" :key="list.id" class="checklist">
        <div class="checklist-row">
          <strong>{{ list.title }}</strong>
          <span class="badge mono">{{ list.items.filter((item) => item.done).length }} / {{ list.items.length }}</span>
        </div>
        <progress v-if="list.items.length" :value="list.items.filter((item) => item.done).length" :max="list.items.length" :aria-label="list.title" />
        <label v-for="item in list.items" :key="item.id" class="checklist-row">
          <input type="checkbox" :checked="item.done" :disabled="busy || !editable" @click.prevent="toggle(list.id, item.id)">
          <span>{{ item.text }}</span>
        </label>
      </div>
    </div>
  </div>
</template>

<style scoped>
.checklists, .checklists fieldset, .checklist { display: grid; gap: 8px; }
.checklists fieldset { border: 0; padding: 0; min-width: 0; }
.checklist { padding: 10px 0; }
.checklist-row { display: flex; align-items: center; gap: 8px; }
.checklist-row .input { flex: 1; min-width: 0; }
.checklist-row span { overflow-wrap: anywhere; }
progress { width: 100%; accent-color: var(--accent-text); }
</style>
