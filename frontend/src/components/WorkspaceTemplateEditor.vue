<script setup lang="ts">
import { computed, onUnmounted, reactive, ref, watch } from 'vue';
import { ArrowRight, Plus, Trash2, X } from 'lucide-vue-next';
import { sendKeepaliveJson } from '../api';
import ComboBox from './ComboBox.vue';
import { locale, t } from '../i18n';
import { mutate } from '../store';
import { registerActiveFieldFlusher } from '../utils/flushEdits';
import type {
  CustomFieldDef,
  IssueTypeDef,
  LinkTypeDef,
  PriorityDef,
  ProjectTemplate,
  StatusDef,
} from '../types';

const props = defineProps<{
  workspaceId: string;
  template: ProjectTemplate;
}>();

const emit = defineEmits<{ close: [] }>();

const en = computed(() => locale.value === 'en');
const subTab = ref<'general' | 'statuses' | 'priorities' | 'types' | 'fields' | 'links'>('general');
const saving = ref(false);
const savedIndicator = ref(false);
let syncing = false;
let autoSaveTimer: number | null = null;
let saveQueued = false;

const COLOR_PRESETS = ['#64748b', '#3b82f6', '#8b5cf6', '#22c55e', '#10b981', '#f59e0b', '#ef4444', '#06b6d4', '#ec4899'];

const draft = reactive({
  name: '',
  description: '',
  statuses: [] as StatusDef[],
  priorities: [] as PriorityDef[],
  issueTypes: [] as IssueTypeDef[],
  customFields: [] as CustomFieldDef[],
  linkTypes: [] as LinkTypeDef[],
});

const selectedTypeIdx = ref(0);
const newTransitionFrom = ref('');
const newTransitionTo = ref('');

function genId(prefix: string) {
  return `${prefix}-${Math.random().toString(36).slice(2, 10)}`;
}

function syncFromProp() {
  syncing = true;
  try {
    draft.name = props.template.name;
    draft.description = props.template.description || '';
    draft.statuses = (props.template.statuses || []).map((s) => ({ ...s }));
    draft.priorities = (props.template.priorities || []).map((p) => ({ ...p }));
    draft.issueTypes = (props.template.issueTypes || []).map((tp) => ({
      ...tp,
      allowedChildTypeIds: [...(tp.allowedChildTypeIds || [])],
      requiredOnCreate: [...(tp.requiredOnCreate || [])],
      transitions: (tp.transitions || []).map((tr) => ({
        ...tr,
        requiredFieldIds: [...(tr.requiredFieldIds || [])],
      })),
    }));
    draft.customFields = (props.template.customFields || []).map((f) => ({
      ...f,
      options: (f.options || []).map((o) => ({ ...o })),
      applicableTypeIds: [...(f.applicableTypeIds || [])],
    }));
    draft.linkTypes = (props.template.linkTypes || []).map((lt) => ({ ...lt }));
    if (selectedTypeIdx.value >= draft.issueTypes.length) selectedTypeIdx.value = 0;
    newTransitionFrom.value = draft.statuses[0]?.id || '';
    newTransitionTo.value = draft.statuses[1]?.id || draft.statuses[0]?.id || '';
  } finally {
    syncing = false;
  }
}

watch(() => props.template.id, () => {
  if (autoSaveTimer !== null) {
    window.clearTimeout(autoSaveTimer);
    autoSaveTimer = null;
  }
  savedIndicator.value = false;
  selectedTypeIdx.value = 0;
  syncFromProp();
}, { immediate: true });

const categoryOptions = computed(() => [
  { value: 'todo', label: en.value ? 'To Do' : 'К выполнению' },
  { value: 'in_progress', label: en.value ? 'In Progress' : 'В работе' },
  { value: 'done', label: en.value ? 'Done' : 'Готово' },
]);

const fieldTypeOptions = computed(() => [
  { value: 'string', label: en.value ? 'Text line' : 'Строка' },
  { value: 'text', label: en.value ? 'Multiline text' : 'Текст' },
  { value: 'number', label: en.value ? 'Number' : 'Число' },
  { value: 'date', label: en.value ? 'Date' : 'Дата' },
  { value: 'boolean', label: en.value ? 'Checkbox' : 'Флаг' },
  { value: 'url', label: 'URL' },
  { value: 'user', label: en.value ? 'User' : 'Пользователь' },
  { value: 'single_select', label: en.value ? 'Single select' : 'Список (1 вариант)' },
  { value: 'multi_select', label: en.value ? 'Multi select' : 'Мультисписок' },
]);

const statusOptions = computed(() =>
  draft.statuses.map((s) => ({ value: s.id, label: s.name || s.id }))
);

const selectedType = computed(() => draft.issueTypes[selectedTypeIdx.value] || null);

function buildPayload() {
  return {
    name: draft.name.trim(),
    description: draft.description.trim(),
    statuses: draft.statuses.map((s, i) => ({ ...s, order: i })),
    priorities: draft.priorities.map((p, i) => ({ ...p, order: i })),
    issueTypes: draft.issueTypes,
    customFields: draft.customFields,
    linkTypes: draft.linkTypes,
  };
}

function canSave() {
  return draft.name.trim().length > 0 && draft.statuses.length > 0 && draft.priorities.length > 0 && draft.issueTypes.length > 0;
}

async function save() {
  if (!canSave()) return;
  if (saving.value) {
    saveQueued = true;
    return;
  }
  if (autoSaveTimer !== null) {
    window.clearTimeout(autoSaveTimer);
    autoSaveTimer = null;
  }
  saving.value = true;
  savedIndicator.value = false;
  try {
    const res = await mutate(
      `/api/ui/workspaces/${encodeURIComponent(props.workspaceId)}/templates/${encodeURIComponent(props.template.id)}`,
      'PATCH',
      buildPayload()
    );
    if (res.ok) savedIndicator.value = true;
  } finally {
    saving.value = false;
    if (saveQueued) {
      saveQueued = false;
      if (canSave()) void save();
    }
  }
}

function scheduleSave() {
  if (syncing || !canSave()) return;
  savedIndicator.value = false;
  if (autoSaveTimer !== null) window.clearTimeout(autoSaveTimer);
  autoSaveTimer = window.setTimeout(() => {
    autoSaveTimer = null;
    void save();
  }, 450);
}

watch(draft, scheduleSave, { deep: true });

const unregisterFlusher = registerActiveFieldFlusher(({ keepalive }) => {
  if (autoSaveTimer === null || !canSave()) return;
  window.clearTimeout(autoSaveTimer);
  autoSaveTimer = null;
  const url = `/api/ui/workspaces/${encodeURIComponent(props.workspaceId)}/templates/${encodeURIComponent(props.template.id)}`;
  if (keepalive) {
    sendKeepaliveJson(url, 'PATCH', buildPayload());
    return;
  }
  return save();
});

onUnmounted(() => {
  if (autoSaveTimer !== null) {
    window.clearTimeout(autoSaveTimer);
    autoSaveTimer = null;
  }
  unregisterFlusher();
});

// Statuses
function addStatus() {
  draft.statuses.push({
    id: genId('st'),
    name: en.value ? 'New status' : 'Новый статус',
    color: '#3b82f6',
    category: 'in_progress',
    order: draft.statuses.length,
    archived: false,
  });
}

function removeStatus(idx: number) {
  if (draft.statuses.length <= 1) return;
  const removed = draft.statuses.splice(idx, 1)[0];
  const fallbackId = draft.statuses[0].id;
  for (const tp of draft.issueTypes) {
    if (tp.initialStatusId === removed.id) tp.initialStatusId = fallbackId;
    tp.transitions = tp.transitions.filter((tr) => tr.fromStatusId !== removed.id && tr.toStatusId !== removed.id);
  }
}

// Priorities
function addPriority() {
  draft.priorities.push({
    id: genId('pr'),
    name: en.value ? 'New priority' : 'Новый приоритет',
    order: draft.priorities.length,
    archived: false,
  });
}

function removePriority(idx: number) {
  if (draft.priorities.length <= 1) return;
  draft.priorities.splice(idx, 1);
}

// Issue types
function addIssueType() {
  const firstSt = draft.statuses[0]?.id || 'st-todo';
  draft.issueTypes.push({
    id: genId('type'),
    name: en.value ? 'New type' : 'Новый тип',
    color: '#3b82f6',
    initialStatusId: firstSt,
    allowedChildTypeIds: [],
    requiredOnCreate: [],
    transitions: [],
    archived: false,
  });
  selectedTypeIdx.value = draft.issueTypes.length - 1;
}

function removeIssueType(idx: number) {
  if (draft.issueTypes.length <= 1) return;
  const removed = draft.issueTypes.splice(idx, 1)[0];
  for (const tp of draft.issueTypes) {
    tp.allowedChildTypeIds = tp.allowedChildTypeIds.filter((id) => id !== removed.id);
  }
  if (selectedTypeIdx.value >= draft.issueTypes.length) {
    selectedTypeIdx.value = Math.max(0, draft.issueTypes.length - 1);
  }
}

function toggleChildType(tp: IssueTypeDef, childId: string) {
  const idx = tp.allowedChildTypeIds.indexOf(childId);
  if (idx >= 0) tp.allowedChildTypeIds.splice(idx, 1);
  else tp.allowedChildTypeIds.push(childId);
}

function addTransition() {
  const tp = selectedType.value;
  if (!tp || !newTransitionFrom.value || !newTransitionTo.value || newTransitionFrom.value === newTransitionTo.value) return;
  if (tp.transitions.some((tr) => tr.fromStatusId === newTransitionFrom.value && tr.toStatusId === newTransitionTo.value)) return;
  tp.transitions.push({ fromStatusId: newTransitionFrom.value, toStatusId: newTransitionTo.value, requiredFieldIds: [] });
}

function allowAllTransitions() {
  const tp = selectedType.value;
  if (!tp) return;
  const existing = new Set(tp.transitions.map((tr) => `${tr.fromStatusId}:${tr.toStatusId}`));
  for (const a of draft.statuses) {
    for (const b of draft.statuses) {
      if (a.id === b.id) continue;
      const key = `${a.id}:${b.id}`;
      if (!existing.has(key)) {
        tp.transitions.push({ fromStatusId: a.id, toStatusId: b.id, requiredFieldIds: [] });
        existing.add(key);
      }
    }
  }
}

function statusNameById(id: string) {
  return draft.statuses.find((s) => s.id === id)?.name || id;
}

// Custom fields
function addField() {
  draft.customFields.push({
    id: genId('cf'),
    name: en.value ? 'New field' : 'Новое поле',
    description: '',
    type: 'string',
    required: false,
    applicableTypeIds: [],
    defaultValue: null,
    options: [],
    archived: false,
  });
}

function removeField(idx: number) {
  draft.customFields.splice(idx, 1);
}

function fieldOptionsText(field: CustomFieldDef): string {
  return (field.options || []).map((o) => o.label).join(', ');
}

function updateFieldOptions(field: CustomFieldDef, raw: string) {
  const labels = raw.split(',').map((s) => s.trim()).filter(Boolean);
  const byLabel = new Map((field.options || []).map((o) => [o.label.toLowerCase(), o]));
  field.options = labels.map((label) => {
    const existing = byLabel.get(label.toLowerCase());
    return existing ? { ...existing, label } : { id: genId('opt'), label, archived: false };
  });
}

// Link types
function addLinkType() {
  draft.linkTypes.push({
    id: genId('lt'),
    name: en.value ? 'Relates' : 'Связь',
    forwardLabel: en.value ? 'relates to' : 'связана с',
    inverseLabel: en.value ? 'relates to' : 'связана с',
    symmetric: true,
    archived: false,
  });
}

function removeLinkType(idx: number) {
  draft.linkTypes.splice(idx, 1);
}
</script>

<template>
  <div class="settings-inline-card tpl-editor">
    <div class="sec-head-line" style="margin-bottom:10px">
      <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">
        <span class="sec-label">{{ en ? 'Project template editor' : 'Редактор шаблона проекта' }}: {{ draft.name || template.name }}</span>
        <span v-if="saving" class="badge">{{ en ? 'Saving...' : 'Сохранение...' }}</span>
        <span v-else-if="savedIndicator" class="badge">{{ en ? 'Saved' : 'Сохранено' }}</span>
      </div>
      <button type="button" class="btn btn-ghost btn-sm" @click="emit('close')">
        <X :size="12" />
        <span>{{ t('common.close') }}</span>
      </button>
    </div>

    <div class="sub-tabs" style="margin-bottom:12px">
      <button type="button" class="sub-tab" :class="{ active: subTab === 'general' }" @click="subTab = 'general'">
        {{ en ? 'General' : 'Основное' }}
      </button>
      <button type="button" class="sub-tab" :class="{ active: subTab === 'statuses' }" @click="subTab = 'statuses'">
        {{ en ? 'Statuses' : 'Статусы' }} <span class="sub-tab-count">{{ draft.statuses.length }}</span>
      </button>
      <button type="button" class="sub-tab" :class="{ active: subTab === 'priorities' }" @click="subTab = 'priorities'">
        {{ en ? 'Priorities' : 'Приоритеты' }} <span class="sub-tab-count">{{ draft.priorities.length }}</span>
      </button>
      <button type="button" class="sub-tab" :class="{ active: subTab === 'types' }" @click="subTab = 'types'">
        {{ en ? 'Types & Workflow' : 'Типы и переходы' }} <span class="sub-tab-count">{{ draft.issueTypes.length }}</span>
      </button>
      <button type="button" class="sub-tab" :class="{ active: subTab === 'fields' }" @click="subTab = 'fields'">
        {{ en ? 'Fields' : 'Поля' }} <span class="sub-tab-count">{{ draft.customFields.length }}</span>
      </button>
      <button type="button" class="sub-tab" :class="{ active: subTab === 'links' }" @click="subTab = 'links'">
        {{ en ? 'Links' : 'Связи' }} <span class="sub-tab-count">{{ draft.linkTypes.length }}</span>
      </button>
    </div>

    <!-- General -->
    <div v-if="subTab === 'general'" style="display:flex;flex-direction:column;gap:8px;max-width:560px">
      <div class="field-group">
        <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
        <input v-model="draft.name" class="input input-sm" required />
      </div>
      <div class="field-group">
        <label class="field-label">{{ t('common.description') }}</label>
        <textarea v-model="draft.description" class="textarea" rows="3"></textarea>
      </div>
    </div>

    <!-- Statuses -->
    <div v-else-if="subTab === 'statuses'" style="display:flex;flex-direction:column;gap:8px">
      <div v-for="(st, idx) in draft.statuses" :key="st.id" class="tpl-row">
        <input v-model="st.color" type="color" class="wf-color-picker" />
        <input v-model="st.name" class="input input-sm" style="flex:1;min-width:140px" :placeholder="t('common.name')" />
        <div style="width:150px">
          <ComboBox v-model="st.category" :options="categoryOptions" size="sm" />
        </div>
        <button type="button" class="btn btn-ghost btn-sm" :disabled="draft.statuses.length <= 1" @click="removeStatus(idx)">
          <Trash2 :size="12" />
        </button>
      </div>
      <div>
        <button type="button" class="btn btn-sm" @click="addStatus">
          <Plus :size="12" />
          <span>{{ en ? 'Add status' : 'Добавить статус' }}</span>
        </button>
      </div>
    </div>

    <!-- Priorities -->
    <div v-else-if="subTab === 'priorities'" style="display:flex;flex-direction:column;gap:8px;max-width:460px">
      <div v-for="(pr, idx) in draft.priorities" :key="pr.id" class="tpl-row">
        <input v-model="pr.name" class="input input-sm" style="flex:1" :placeholder="t('common.name')" />
        <button type="button" class="btn btn-ghost btn-sm" :disabled="draft.priorities.length <= 1" @click="removePriority(idx)">
          <Trash2 :size="12" />
        </button>
      </div>
      <div>
        <button type="button" class="btn btn-sm" @click="addPriority">
          <Plus :size="12" />
          <span>{{ en ? 'Add priority' : 'Добавить приоритет' }}</span>
        </button>
      </div>
    </div>

    <!-- Types & Workflow -->
    <div v-else-if="subTab === 'types'" style="display:flex;flex-direction:column;gap:12px">
      <div style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
        <button
          v-for="(tp, idx) in draft.issueTypes"
          :key="tp.id"
          type="button"
          class="btn btn-sm"
          :class="{ 'btn-primary': selectedTypeIdx === idx }"
          @click="selectedTypeIdx = idx"
        >
          <span class="status-dot" :style="{ background: tp.color }"></span>
          <span>{{ tp.name || 'Тип' }}</span>
        </button>
        <button type="button" class="btn btn-sm" @click="addIssueType">
          <Plus :size="12" />
          <span>{{ en ? 'Add type' : 'Добавить тип' }}</span>
        </button>
      </div>

      <div v-if="selectedType" class="tpl-subcard">
        <div class="form-grid">
          <div class="field-group">
            <label class="field-label">{{ t('common.name') }}</label>
            <input v-model="selectedType.name" class="input input-sm" />
          </div>
          <div class="field-group">
            <label class="field-label">{{ en ? 'Initial status' : 'Начальный статус' }}</label>
            <ComboBox v-model="selectedType.initialStatusId" :options="statusOptions" size="sm" />
          </div>
          <div class="field-group">
            <label class="field-label">{{ en ? 'Color' : 'Цвет' }}</label>
            <div class="wf-color-row">
              <button
                v-for="preset in COLOR_PRESETS"
                :key="preset"
                type="button"
                class="color-swatch"
                :class="{ active: selectedType.color.toLowerCase() === preset }"
                :style="{ background: preset }"
                @click="selectedType.color = preset"
              ></button>
              <input v-model="selectedType.color" type="color" class="wf-color-picker" />
            </div>
          </div>
        </div>

        <div class="field-group" style="margin-top:10px">
          <label class="field-label">{{ en ? 'Allowed child types' : 'Допустимые дочерние типы' }}</label>
          <div style="display:flex;gap:6px;flex-wrap:wrap">
            <button
              v-for="child in draft.issueTypes"
              :key="child.id"
              type="button"
              class="wf-chip"
              :class="{ active: selectedType.allowedChildTypeIds.includes(child.id) }"
              @click="toggleChildType(selectedType, child.id)"
            >
              <span class="status-dot" :style="{ background: child.color }"></span>
              <span>{{ child.name }}</span>
            </button>
          </div>
        </div>

        <div class="field-group" style="margin-top:10px">
          <div class="sec-head-line" style="margin-bottom:6px">
            <label class="field-label">{{ en ? 'Workflow transitions' : 'Переходы workflow' }} ({{ selectedType.transitions.length }})</label>
            <button type="button" class="btn btn-ghost btn-sm" @click="allowAllTransitions">
              {{ en ? 'Allow all' : 'Разрешить все' }}
            </button>
          </div>
          <div style="display:flex;gap:6px;align-items:center;flex-wrap:wrap;margin-bottom:8px">
            <div style="width:160px"><ComboBox v-model="newTransitionFrom" :options="statusOptions" size="sm" /></div>
            <ArrowRight :size="12" style="color:var(--text-muted)" />
            <div style="width:160px"><ComboBox v-model="newTransitionTo" :options="statusOptions" size="sm" /></div>
            <button type="button" class="btn btn-sm" @click="addTransition">
              <Plus :size="12" />
              <span>{{ en ? 'Add' : 'Добавить' }}</span>
            </button>
          </div>
          <div v-for="(tr, tidx) in selectedType.transitions" :key="`${tr.fromStatusId}:${tr.toStatusId}`" class="tpl-row">
            <span class="badge">{{ statusNameById(tr.fromStatusId) }}</span>
            <ArrowRight :size="12" style="color:var(--text-muted)" />
            <span class="badge">{{ statusNameById(tr.toStatusId) }}</span>
            <button type="button" class="btn btn-ghost btn-sm" style="margin-left:auto" @click="selectedType.transitions.splice(tidx, 1)">
              <Trash2 :size="12" />
            </button>
          </div>
        </div>

        <div v-if="draft.issueTypes.length > 1" style="margin-top:10px">
          <button type="button" class="btn btn-danger btn-sm" @click="removeIssueType(selectedTypeIdx)">
            <Trash2 :size="12" />
            <span>{{ en ? 'Delete type' : 'Удалить тип' }}</span>
          </button>
        </div>
      </div>
    </div>

    <!-- Custom Fields -->
    <div v-else-if="subTab === 'fields'" style="display:flex;flex-direction:column;gap:10px">
      <div v-for="(f, idx) in draft.customFields" :key="f.id" class="tpl-subcard">
        <div class="tpl-row" style="flex-wrap:wrap">
          <input v-model="f.name" class="input input-sm" style="flex:1;min-width:140px" :placeholder="t('common.name')" />
          <div style="width:170px">
            <ComboBox v-model="f.type" :options="fieldTypeOptions" size="sm" />
          </div>
          <label style="display:flex;align-items:center;gap:4px;font-size:12px">
            <input v-model="f.required" type="checkbox" />
            <span>{{ en ? 'Required' : 'Обязательное' }}</span>
          </label>
          <button type="button" class="btn btn-ghost btn-sm" @click="removeField(idx)">
            <Trash2 :size="12" />
          </button>
        </div>
        <div v-if="f.type === 'single_select' || f.type === 'multi_select'" class="field-group" style="margin-top:6px">
          <label class="field-label">{{ en ? 'Options (comma-separated)' : 'Варианты (через запятую)' }}</label>
          <input
            class="input input-sm"
            :value="fieldOptionsText(f)"
            :placeholder="en ? 'Option 1, Option 2' : 'Вариант 1, Вариант 2'"
            @blur="(e) => updateFieldOptions(f, (e.target as HTMLInputElement).value)"
          />
        </div>
      </div>
      <div>
        <button type="button" class="btn btn-sm" @click="addField">
          <Plus :size="12" />
          <span>{{ en ? 'Add field' : 'Добавить поле' }}</span>
        </button>
      </div>
    </div>

    <!-- Link types -->
    <div v-else-if="subTab === 'links'" style="display:flex;flex-direction:column;gap:8px">
      <div v-for="(lt, idx) in draft.linkTypes" :key="lt.id" class="tpl-row" style="flex-wrap:wrap">
        <input v-model="lt.name" class="input input-sm" style="width:140px" :placeholder="t('common.name')" />
        <input v-model="lt.forwardLabel" class="input input-sm" style="flex:1;min-width:120px" :placeholder="en ? 'Forward label' : 'Прямая подпись'" />
        <input v-if="!lt.symmetric" v-model="lt.inverseLabel" class="input input-sm" style="flex:1;min-width:120px" :placeholder="en ? 'Inverse label' : 'Обратная подпись'" />
        <label style="display:flex;align-items:center;gap:4px;font-size:12px">
          <input v-model="lt.symmetric" type="checkbox" />
          <span>{{ en ? 'Symmetric' : 'Симметричная' }}</span>
        </label>
        <button type="button" class="btn btn-ghost btn-sm" @click="removeLinkType(idx)">
          <Trash2 :size="12" />
        </button>
      </div>
      <div>
        <button type="button" class="btn btn-sm" @click="addLinkType">
          <Plus :size="12" />
          <span>{{ en ? 'Add link type' : 'Добавить тип связи' }}</span>
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.tpl-editor {
  margin-top: 8px;
  width: 100%;
}
.tpl-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.tpl-subcard {
  padding: 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--bg-sidebar);
}
</style>
