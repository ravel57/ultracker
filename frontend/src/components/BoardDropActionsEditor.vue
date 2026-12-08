<script setup lang="ts">
import { computed } from 'vue';
import { Plus, X } from 'lucide-vue-next';
import ComboBox from './ComboBox.vue';
import CustomFieldInput from './CustomFieldInput.vue';
import { locale } from '../i18n';
import { getProjectRole, store } from '../store';
import type { BoardDropAction, Project } from '../types';

const props = defineProps<{ project: Project; actions: BoardDropAction[] }>();
const en = computed(() => locale.value === 'en');
const users = computed(() => (store.state?.users || []).filter((user) => getProjectRole(user.id, props.project.id) != null)
  .map((user) => ({ value: user.id, label: user.name })));
const custom = computed(() => props.project.customFields.filter((field) => !field.archived && field.type !== 'computed'));
const findField = (id: string) => custom.value.find((field) => field.id === id);
const choices = computed(() => ({
  statusId: props.project.statuses.filter((item) => !item.archived).map((item) => ({ value: item.id, label: item.name })),
  priorityId: props.project.priorities.filter((item) => !item.archived).map((item) => ({ value: item.id, label: item.name })),
  typeId: props.project.issueTypes.filter((item) => !item.archived).map((item) => ({ value: item.id, label: item.name })),
  assigneeId: [{ value: '', label: en.value ? 'Unassigned' : 'Без исполнителя' }, ...users.value],
}));
const fields = computed(() => [
  { value: 'statusId', label: en.value ? 'Status' : 'Статус' },
  { value: 'priorityId', label: en.value ? 'Priority' : 'Приоритет' },
  { value: 'typeId', label: en.value ? 'Type' : 'Тип' },
  { value: 'assigneeId', label: en.value ? 'Assignee' : 'Исполнитель' },
  { value: 'tags', label: en.value ? 'Tags' : 'Теги' },
  ...custom.value.map((field) => ({ value: field.id, label: field.name })),
]);
function systemOptions(id: string) {
  return choices.value[id as keyof typeof choices.value];
}
function setField(action: BoardDropAction, field: string) {
  action.field = field;
  action.value = systemOptions(field)?.[0]?.value || (field === 'tags' ? [] : null);
}
function available(action?: BoardDropAction) {
  return fields.value.filter((field) => !props.actions.some((other) => other !== action && other.field === field.value));
}
function add() {
  const field = available()[0]?.value;
  if (!field) return;
  const action: BoardDropAction = { field, value: null };
  setField(action, field);
  props.actions.push(action);
}
</script>

<template>
  <div class="rule-drop-row">
    <span>{{ en ? 'On drop' : 'При переносе' }}</span>
    <button type="button" class="btn btn-ghost btn-sm" :disabled="!available().length" @click="add">
      <Plus :size="12" />{{ en ? 'Add action' : 'Добавить действие' }}
    </button>
  </div>
  <div v-for="(action, index) in actions" :key="index" class="rule-cond-row">
    <ComboBox :model-value="action.field" :options="available(action)" size="sm" @change="(field) => setField(action, field)" />
    <ComboBox v-if="systemOptions(action.field)" :model-value="String(action.value ?? '')" :options="systemOptions(action.field)!"
      size="sm" @change="(value) => action.value = value || null" />
    <input v-else-if="action.field === 'tags'" class="input input-sm" :value="Array.isArray(action.value) ? action.value.join(', ') : String(action.value ?? '')"
      :placeholder="en ? 'Tags, comma-separated' : 'Теги через запятую'"
      @change="(event) => action.value = (event.target as HTMLInputElement).value.split(',').map((tag) => tag.trim().replace(/^#/, '').trim().toLowerCase()).filter(Boolean)">
    <CustomFieldInput v-else-if="findField(action.field)" :field="findField(action.field)!" :model-value="action.value"
      :users="users" @change="(value) => action.value = value" />
    <button type="button" class="btn btn-ghost btn-sm" :aria-label="en ? 'Remove action' : 'Удалить действие'" @click="actions.splice(index, 1)"><X :size="12" /></button>
  </div>
</template>
