<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import {
  Archive,
  CheckSquare,
  GripVertical,
  Kanban,
  ListFilter,
  Palette,
  Plus,
  Settings,
  SlidersHorizontal,
  Tag,
  Trash2,
  X,
} from 'lucide-vue-next';
import ComboBox from '../components/ComboBox.vue';
import CreateIssueModal from '../components/CreateIssueModal.vue';
import ErrorStateCard from '../components/ErrorStateCard.vue';
import RequiredIssueFields from '../components/RequiredIssueFields.vue';
import { confirmDialog } from '../confirm';
import { locale, t } from '../i18n';
import { getEffectiveFieldValue } from '../utils/computedFields';
import { CARD_COLOR_PRESETS } from '../utils/slug';
import {
  canAdminProject,
  canEditProject,
  getColumnIssues,
  getProjectByRoute,
  getProjectRole,
  projectPath,
  getUser,
  issuePath,
  matchesBoardFilters,
  mutate,
  pushToast,
  store,
} from '../store';
import type { Board, BoardColumn, MissingField } from '../types';

const route = useRoute();

const state = computed(() => store.state!);
const project = computed(() => getProjectByRoute(String(route.params.projectSlug || '')));
const projectId = computed(() => project.value?.id || '');
const projectBoards = computed(() =>
  state.value.boards
    .filter((b) => b.projectId === projectId.value)
    .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
);

const board = computed<Board | undefined>(() => {
  const bid = route.params.boardId ? String(route.params.boardId) : '';
  return projectBoards.value.find((b) => b.id === bid) || projectBoards.value[0];
});

const canEdit = computed(() => (project.value ? canEditProject(project.value.id) : false));
const canAdmin = computed(() => (project.value ? canAdminProject(project.value.id) : false));

const emptyFilters = { q: '', priority: '', type: '', hideClosed: false };
const filters = reactive({ ...emptyFilters });
const filterKey = computed(() => {
  const user = store.state?.currentUser.id;
  return user && board.value ? `ultasker.board-filters.${user}.${board.value.id}` : null;
});
watch(filterKey, (key) => {
  let saved: Partial<typeof emptyFilters> = {};
  try { saved = key ? JSON.parse(localStorage.getItem(key) || '{}') || {} : {}; } catch { /* defaults */ }
  for (const field of ['q', 'priority', 'type'] as const) {
    filters[field] = typeof saved[field] === 'string' ? saved[field] : '';
  }
  filters.hideClosed = saved.hideClosed === true;
}, { immediate: true, flush: 'sync' });
watch(filters, () => {
  if (!filterKey.value) return;
  try { localStorage.setItem(filterKey.value, JSON.stringify(filters)); } catch { /* session filters still work */ }
});
const createIssueOpen = ref(false);
const fieldsPopoverOpen = ref(false);
const fieldsPopover = ref<HTMLElement | null>(null);
const fieldsTrigger = ref<HTMLButtonElement | null>(null);
const filtersPopoverOpen = ref(false);
const filtersPopover = ref<HTMLElement | null>(null);
const filtersTrigger = ref<HTMLButtonElement | null>(null);
const sortPending = ref(false);
const activeFilterCount = computed(
  () => Number(Boolean(filters.priority)) + Number(Boolean(filters.type)) + Number(filters.hideClosed)
);
const selected = reactive(new Map<string, string>());
const bulkTargetId = ref('');
const bulkPriorityDraft = ref('');
const bulkAssigneeDraft = ref('');
const bulkPopover = ref<null | 'tags' | 'color'>(null);
const bulkTagInput = ref('');
const bulkDockEl = ref<HTMLElement | null>(null);
const bulkBusy = ref(false);
type MoveOutcome = { issueId: string; moved: boolean; error?: string | null; missingFields: MissingField[] };
type MoveFailure = { issueId: string; fromColId: string; toColId: string; moved: boolean; error?: string | null; missingFields: MissingField[] };
const bulkFailures = ref<MoveFailure[]>([]);

const bulkPriorityOptions = computed(() =>
  (project.value?.priorities || [])
    .filter((p) => !p.archived)
    .map((p) => ({ value: p.id, label: p.name }))
);

const bulkAssigneeOptions = computed(() => [
  { value: '__unassigned', label: t('common.unassigned') },
  ...(state.value.users || [])
    .filter((user) => user.enabled && getProjectRole(user.id, projectId.value) !== null)
    .map((user) => ({ value: user.id, label: user.name })),
]);
const columnIssues = computed(() => {
  const currentBoard = board.value;
  const currentProject = project.value;
  return new Map(currentBoard && currentProject
    ? currentBoard.columns.map((col) => [col.id, getColumnIssues(currentBoard, col, currentProject, filters)] as const)
    : []);
});
function allowsDrop(column: BoardColumn): boolean {
  const grouping = board.value?.groupBy;
  if (grouping === 'regex') return false;
  if (grouping === 'custom_field' && project.value?.customFields.find((field) => field.id === board.value?.groupFieldId)?.type === 'computed') return false;
  return grouping !== 'custom_rules' || (column.dropActions.length > 0 &&
    new Set(column.dropActions.map((action) => action.field)).size === column.dropActions.length);
}

const targetOptions = computed(() => (board.value?.columns || [])
  .filter(allowsDrop)
  .map(({ id: value, title: label }) => ({ value, label }))
);

const draggedIssue = computed(() =>
  dragCard.value && !dragCard.value.bulk
    ? state.value.issues.find((i) => i.id === dragCard.value!.issueId) || null
    : null
);

function formatDropFieldLabel(field: string): string {
  const systemLabels: Record<string, string> = {
    statusId: t('common.status'),
    priorityId: t('common.priority'),
    typeId: t('common.type'),
    assigneeId: t('common.assignee'),
    tags: t('common.tags'),
  };
  return project.value?.customFields.find((f) => f.id === field)?.name || systemLabels[field] || field;
}

function formatDropValueLabel(field: string, value: unknown): string {
  const proj = project.value;
  if (value === null || value === undefined || value === '' || value === '__unassigned') {
    return locale.value === 'en' ? 'Empty' : 'Пусто';
  }
  const cf = proj?.customFields.find((f) => f.id === field);
  if (Array.isArray(value)) {
    return value.map((v) => cf?.options.find((o) => o.id === String(v))?.label || String(v)).join(', ');
  }
  const str = String(value);
  if (field === 'statusId') return proj?.statuses.find((s) => s.id === str)?.name || str;
  if (field === 'priorityId') return proj?.priorities.find((p) => p.id === str)?.name || str;
  if (field === 'typeId') return proj?.issueTypes.find((tp) => tp.id === str)?.name || str;
  if (field === 'assigneeId') return getUser(str)?.name || str;
  if (cf) {
    if (cf.type === 'single_select' || cf.type === 'multi_select') {
      return cf.options.find((o) => o.id === str)?.label || str;
    }
    if (cf.type === 'user') return getUser(str)?.name || str;
    if (cf.type === 'boolean') return str === 'true' ? (locale.value === 'en' ? 'Yes' : 'Да') : (locale.value === 'en' ? 'No' : 'Нет');
  }
  return str;
}

function evaluateDrop(column: BoardColumn): { allowed: boolean; text: string } {
  const grouping = board.value?.groupBy;
  if (!allowsDrop(column)) {
    const reason =
      grouping === 'regex'
        ? (locale.value === 'en' ? 'Regex columns are read-only' : 'Колонки по regex не принимают перенос')
        : grouping === 'custom_rules'
          ? (locale.value === 'en' ? 'No unambiguous move action' : 'Перенос недоступен без однозначного действия')
          : (locale.value === 'en' ? 'Computed field cannot be edited' : 'Вычисляемое поле нельзя изменить');
    return { allowed: false, text: reason };
  }
  if (grouping === 'status') {
    const targetName = project.value?.statuses.find((s) => s.id === column.value)?.name || column.title;
    const iss = draggedIssue.value;
    if (iss && project.value) {
      const issueType = project.value.issueTypes.find((tp) => tp.id === iss.typeId);
      const transition = issueType?.transitions.find(
        (tr) => tr.fromStatusId === iss.statusId && tr.toStatusId === column.value
      );
      if (issueType && !transition) {
        return {
          allowed: false,
          text: locale.value === 'en' ? 'Transition forbidden by workflow' : 'Переход запрещён workflow',
        };
      }
      const extra = transition && transition.requiredFieldIds.length > 0
        ? (locale.value === 'en' ? ' (+ required fields)' : ' (+ обязательные поля)')
        : '';
      return { allowed: true, text: `${formatDropFieldLabel('statusId')} → ${targetName}${extra}` };
    }
    return { allowed: true, text: `${formatDropFieldLabel('statusId')} → ${targetName}` };
  }
  if (grouping === 'priority') {
    return { allowed: true, text: `${formatDropFieldLabel('priorityId')} → ${formatDropValueLabel('priorityId', column.value)}` };
  }
  if (grouping === 'assignee') {
    return { allowed: true, text: `${formatDropFieldLabel('assigneeId')} → ${formatDropValueLabel('assigneeId', column.value)}` };
  }
  if (grouping === 'type') {
    return { allowed: true, text: `${formatDropFieldLabel('typeId')} → ${formatDropValueLabel('typeId', column.value)}` };
  }
  if (grouping === 'tag') {
    return {
      allowed: true,
      text: column.value
        ? `${formatDropFieldLabel('tags')} → #${column.value}`
        : (locale.value === 'en' ? 'Clear tag' : 'Снять тег'),
    };
  }
  if (grouping === 'custom_field' && board.value?.groupFieldId) {
    const fid = board.value.groupFieldId;
    return { allowed: true, text: `${formatDropFieldLabel(fid)} → ${formatDropValueLabel(fid, column.value)}` };
  }
  if (grouping === 'custom_rules') {
    return {
      allowed: true,
      text: column.dropActions.map((a) => `${formatDropFieldLabel(a.field)} → ${formatDropValueLabel(a.field, a.value)}`).join(' · '),
    };
  }
  return { allowed: true, text: `${locale.value === 'en' ? 'Move to' : 'Перенести в'} «${column.title}»` };
}

function dropPreview(column: BoardColumn): string {
  return evaluateDrop(column).text;
}

function canDropCardInto(column: BoardColumn): boolean {
  return evaluateDrop(column).allowed;
}

// Drag state
const dragCard = ref<{ issueId: string; fromColId: string; bulk: boolean } | null>(null);
const dragColId = ref<string | null>(null);
const overColId = ref<string | null>(null);
type CardPlacement = { targetIssueId: string; placement: 'before' | 'after' };
const cardPlacement = ref<CardPlacement | null>(null);
const canReorderCards = computed(() => canEdit.value && board.value?.sortBy === 'manual');

// Workflow missing fields modal
const wfModal = reactive<{
  open: boolean;
  issueId: string;
  fromColId: string;
  toColId: string;
  error: string;
  fields: MissingField[];
  values: Record<string, unknown>;
  placement: CardPlacement | null;
}>({
  open: false,
  issueId: '',
  fromColId: '',
  toColId: '',
  error: '',
  fields: [],
  values: {},
  placement: null,
});

const priorityOptions = computed(() => [
  { value: '', label: locale.value === 'en' ? 'All priorities' : 'Все приоритеты' },
  ...(project.value?.priorities || []).filter((p) => !p.archived).map((p) => ({ value: p.id, label: p.name })),
]);

const typeOptions = computed(() => [
  { value: '', label: locale.value === 'en' ? 'All types' : 'Все типы' },
  ...(project.value?.issueTypes || []).filter((tp) => !tp.archived).map((tp) => ({ value: tp.id, label: tp.name })),
]);

const sortOptions = computed(() => [
  { value: 'manual', label: t('board.sortManual') },
  { value: 'priority', label: t('board.sortPriority') },
  { value: 'dueDate', label: t('board.sortDueDate') },
  { value: 'updatedAt', label: t('board.sortUpdated') },
  { value: 'key', label: t('board.sortKey') },
]);

const availableCardFields = computed(() => {
  const base = [
    { id: 'status', label: t('common.status') },
    { id: 'priority', label: t('common.priority') },
    { id: 'type', label: t('common.type') },
    { id: 'assignee', label: t('common.assignee') },
    { id: 'dueDate', label: t('common.dueDate') },
    { id: 'tags', label: t('common.tags') },
  ];
  const cfs = (project.value?.customFields || [])
    .filter((f) => !f.archived)
    .map((f) => ({ id: f.id, label: f.name }));
  return [...base, ...cfs];
});

watch(
  [projectId, () => board.value?.id],
  () => {
    fieldsPopoverOpen.value = false;
    filtersPopoverOpen.value = false;
    createIssueOpen.value = false;
    clearSelection();
    onDragEnd();
  }
);

function toggleFiltersPopover() {
  filtersPopoverOpen.value = !filtersPopoverOpen.value;
  if (filtersPopoverOpen.value) fieldsPopoverOpen.value = false;
}

function toggleFieldsPopover() {
  fieldsPopoverOpen.value = !fieldsPopoverOpen.value;
  if (fieldsPopoverOpen.value) filtersPopoverOpen.value = false;
}

function closeFieldsOnEscape(event: KeyboardEvent) {
  if (!fieldsPopoverOpen.value) return;
  event.stopPropagation();
  fieldsPopoverOpen.value = false;
  fieldsTrigger.value?.focus();
}

function closeFiltersOnEscape(event: KeyboardEvent) {
  if (!filtersPopoverOpen.value) return;
  event.stopPropagation();
  filtersPopoverOpen.value = false;
  filtersTrigger.value?.focus();
}

function closePopoversOnOutsideClick(event: PointerEvent) {
  if (!(event.target instanceof Node)) return;
  if (event.target instanceof Element && event.target.closest('.cb-menu')) return;
  if (!filtersPopover.value?.contains(event.target)) filtersPopoverOpen.value = false;
  if (!fieldsPopover.value?.contains(event.target)) fieldsPopoverOpen.value = false;
  if (!bulkDockEl.value?.contains(event.target)) bulkPopover.value = null;
}

function onBoardKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape') return;
  if (createIssueOpen.value || wfModal.open) return;
  if (bulkPopover.value) {
    bulkPopover.value = null;
    return;
  }
  const active = document.activeElement;
  if (active && ['INPUT', 'TEXTAREA', 'SELECT'].includes(active.tagName)) return;
  if (selected.size > 0) {
    clearSelection();
  }
}

onMounted(() => {
  document.addEventListener('pointerdown', closePopoversOnOutsideClick);
  document.addEventListener('keydown', onBoardKeydown);
});
onUnmounted(() => {
  document.removeEventListener('pointerdown', closePopoversOnOutsideClick);
  document.removeEventListener('keydown', onBoardKeydown);
});

function clearSelection() {
  selected.clear();
  bulkTargetId.value = '';
  bulkPriorityDraft.value = '';
  bulkAssigneeDraft.value = '';
  bulkTagInput.value = '';
  bulkPopover.value = null;
  bulkFailures.value = [];
}

function toggleCard(issueId: string, fromColId: string) {
  if (selected.get(issueId) === fromColId) selected.delete(issueId);
  else selected.set(issueId, fromColId);
  bulkFailures.value = bulkFailures.value.filter((failure) => failure.issueId !== issueId);
}

const columnSelection = computed(() => {
  const counts = new Map<string, { visible: number; selected: number }>();
  for (const [columnId, issues] of columnIssues.value) {
    counts.set(columnId, {
      visible: issues.length,
      selected: issues.filter((issue) => selected.get(issue.id) === columnId).length,
    });
  }
  return counts;
});

function toggleColumn(columnId: string, checked: boolean) {
  const cards = columnIssues.value.get(columnId) || [];
  const updated = new Set(cards.map((issue) => issue.id));
  for (const issueId of updated) {
    if (checked) selected.set(issueId, columnId);
    else if (selected.get(issueId) === columnId) selected.delete(issueId);
  }
  bulkFailures.value = bulkFailures.value.filter((failure) => !updated.has(failure.issueId));
}

function notifyFilteredIssues(issueIds: string[]) {
  const currentBoard = board.value;
  const currentProject = project.value;
  if (!currentBoard || !currentProject) return;
  const ids = new Set(issueIds);
  const hidden = state.value.issues.filter((issue) => ids.has(issue.id) &&
    !matchesBoardFilters(issue, currentBoard, currentProject, filters));
  if (!hidden.length) return;
  pushToast('info', locale.value === 'en' ? 'Hidden by board filters' : 'Задачи скрыты фильтрами доски',
    hidden.map((issue) => issue.key).join(', '));
}

function issueCreated(key: string) {
  const issue = state.value.issues.find((item) => item.projectId === projectId.value && item.key === key);
  if (issue) notifyFilteredIssues([issue.id]);
}

async function moveSelected(toColId: string) {
  const boardId = board.value?.id;
  if (!boardId || !canEdit.value || !selected.size || bulkBusy.value || !toColId) return;
  const sourceColumns = new Map(selected);
  const cards = [...sourceColumns].map(([issueId, fromColId]) => ({ issueId, fromColId }));
  bulkBusy.value = true;
  try {
    const result = await mutate<{ outcomes: MoveOutcome[] }>(
      `/api/ui/boards/${boardId}/cards/move`, 'POST', { cards, toColId }
    );
    if (!result.ok || !result.data || board.value?.id !== boardId) return;
    const failures: MoveFailure[] = [];
    let moved = 0;
    for (const outcome of result.data.outcomes) {
      if (outcome.error) {
        const fromColId = sourceColumns.get(outcome.issueId);
        if (fromColId) failures.push({ ...outcome, fromColId, toColId });
      } else {
        selected.delete(outcome.issueId);
        if (outcome.moved) moved++;
      }
    }
    bulkFailures.value = failures;
    if (moved) {
      pushToast('success', `Перенесено задач: ${moved}`);
      notifyFilteredIssues(result.data.outcomes.filter((outcome) => outcome.moved && !outcome.error).map((outcome) => outcome.issueId));
    }
    else if (!failures.length) pushToast('info', 'Выбранные задачи уже в этой колонке');
  } finally {
    bulkBusy.value = false;
  }
}

type BulkActionPayload = {
  action: 'set_priority' | 'set_assignee' | 'add_tags' | 'remove_tags' | 'set_card_color' | 'archive' | 'delete';
  priorityId?: string | null;
  assigneeId?: string | null;
  tags?: string[];
  cardColor?: string | null;
};

async function runBulkAction(payload: BulkActionPayload, successLabel: (count: number) => string, clearAfter = false) {
  const pid = projectId.value;
  if (!pid || !canEdit.value || !selected.size || bulkBusy.value) return;
  const sourceColumns = new Map(selected);
  const issueIds = [...sourceColumns.keys()];
  bulkBusy.value = true;
  bulkPopover.value = null;
  try {
    const result = await mutate<{
      action: string;
      updatedCount: number;
      outcomes: Array<{ issueId: string; applied: boolean; error?: string | null; missingFields: MissingField[] }>;
    }>(`/api/ui/projects/${pid}/issues/bulk`, 'POST', { issueIds, ...payload });
    if (!result.ok || !result.data || projectId.value !== pid) return;
    const failures: MoveFailure[] = [];
    const appliedIds: string[] = [];
    for (const outcome of result.data.outcomes) {
      if (outcome.error) {
        const fromColId = sourceColumns.get(outcome.issueId) || '';
        failures.push({ issueId: outcome.issueId, fromColId, toColId: '', moved: false, error: outcome.error, missingFields: outcome.missingFields || [] });
      } else {
        if (outcome.applied) appliedIds.push(outcome.issueId);
        if (clearAfter) selected.delete(outcome.issueId);
      }
    }
    bulkFailures.value = failures;
    if (result.data.updatedCount > 0) {
      pushToast('success', successLabel(result.data.updatedCount));
      if (payload.action !== 'delete' && payload.action !== 'archive') {
        notifyFilteredIssues(appliedIds);
      }
    } else if (!failures.length) {
      pushToast('info', locale.value === 'en' ? 'No changes needed for selected tasks' : 'Для выбранных задач изменений не потребовалось');
    }
  } finally {
    bulkBusy.value = false;
    bulkPriorityDraft.value = '';
    bulkAssigneeDraft.value = '';
  }
}

async function onBulkPriorityChange(priorityId: string) {
  if (!priorityId) return;
  await runBulkAction(
    { action: 'set_priority', priorityId },
    (n) => (locale.value === 'en' ? `Priority updated: ${n}` : `Приоритет обновлён: ${n}`)
  );
}

async function onBulkAssigneeChange(val: string) {
  if (!val) return;
  const assigneeId = val === '__unassigned' ? null : val;
  await runBulkAction(
    { action: 'set_assignee', assigneeId },
    (n) => (locale.value === 'en' ? `Assignee updated: ${n}` : `Исполнитель обновлён: ${n}`)
  );
}

async function submitBulkTags(mode: 'add' | 'remove') {
  const tags = bulkTagInput.value
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);
  if (!tags.length) return;
  const action = mode === 'add' ? 'add_tags' : 'remove_tags';
  await runBulkAction(
    { action, tags },
    (n) =>
      mode === 'add'
        ? locale.value === 'en'
          ? `Tags added: ${n}`
          : `Теги добавлены: ${n}`
        : locale.value === 'en'
          ? `Tags removed: ${n}`
          : `Теги удалены: ${n}`
  );
  bulkTagInput.value = '';
}

async function onBulkColorPick(color: string | null) {
  await runBulkAction(
    { action: 'set_card_color', cardColor: color },
    (n) =>
      color
        ? locale.value === 'en'
          ? `Card color updated: ${n}`
          : `Цвет карточек обновлён: ${n}`
        : locale.value === 'en'
          ? `Card color cleared: ${n}`
          : `Цвет карточек сброшен: ${n}`
  );
}

async function onBulkArchive() {
  const count = selected.size;
  if (!count) return;
  const ok = await confirmDialog({
    title: locale.value === 'en' ? 'Archive selected tasks?' : 'Архивировать выбранные задачи?',
    message:
      locale.value === 'en'
        ? `${count} selected task(s) will be moved to archive and hidden from the board.`
        : `Выбранные задачи (${count} шт.) будут перенесены в архив и скрыты с доски.`,
    confirmLabel: locale.value === 'en' ? 'Archive' : 'Архивировать',
    danger: false,
  });
  if (!ok) return;
  await runBulkAction(
    { action: 'archive' },
    (n) => (locale.value === 'en' ? `Archived tasks: ${n}` : `Архивировано задач: ${n}`),
    true
  );
}

async function onBulkDelete() {
  const count = selected.size;
  if (!count) return;
  const ok = await confirmDialog({
    title: locale.value === 'en' ? 'Delete selected tasks?' : 'Удалить выбранные задачи?',
    message:
      locale.value === 'en'
        ? `Permanently delete ${count} selected task(s)? This action cannot be undone.`
        : `Безвозвратно удалить выбранные задачи (${count} шт.)? Это действие нельзя отменить.`,
    confirmLabel: locale.value === 'en' ? 'Delete' : 'Удалить',
    danger: true,
  });
  if (!ok) return;
  await runBulkAction(
    { action: 'delete' },
    (n) => (locale.value === 'en' ? `Deleted tasks: ${n}` : `Удалено задач: ${n}`),
    true
  );
}

function issueChecklistProgress(iss: { checklists?: Array<{ items: Array<{ done: boolean }> }> }) {
  const items = (iss.checklists || []).flatMap((list) => list.items || []);
  return { done: items.filter((item) => item.done).length, total: items.length };
}

function issueKey(issueId: string) {
  return state.value.issues.find((issue) => issue.id === issueId)?.key || 'Задача';
}

const dragBoardId = ref<string | null>(null);
const overBoardId = ref<string | null>(null);
const overBoardPlacement = ref<'before' | 'after'>('before');
const boardReorderPending = ref(false);

function onBoardTabDragStart(boardId: string, e: DragEvent) {
  if (!canAdmin.value || projectBoards.value.length < 2 || boardReorderPending.value) {
    e.preventDefault();
    return;
  }
  dragCard.value = null;
  dragColId.value = null;
  dragBoardId.value = boardId;
  e.dataTransfer?.setData('text/plain', boardId);
  if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
}

function onBoardTabDragOver(targetId: string, e: DragEvent) {
  if (!dragBoardId.value || dragBoardId.value === targetId) return;
  e.preventDefault();
  if (e.dataTransfer) e.dataTransfer.dropEffect = 'move';
  const el = e.currentTarget as HTMLElement;
  const rect = el.getBoundingClientRect();
  overBoardId.value = targetId;
  overBoardPlacement.value = e.clientX < rect.left + rect.width / 2 ? 'before' : 'after';
}

function onBoardTabDragLeave(targetId: string, e: DragEvent) {
  const el = e.currentTarget as HTMLElement;
  if (e.relatedTarget instanceof Node && el.contains(e.relatedTarget)) return;
  if (overBoardId.value === targetId) overBoardId.value = null;
}

function onBoardTabDragEnd() {
  dragBoardId.value = null;
  overBoardId.value = null;
}

async function onBoardTabDrop(targetId: string, e: DragEvent) {
  e.preventDefault();
  const fromId = dragBoardId.value;
  const placement = overBoardPlacement.value;
  onBoardTabDragEnd();
  if (!fromId || fromId === targetId || !projectId.value || !canAdmin.value || boardReorderPending.value) return;

  const currentIds = projectBoards.value.map((b) => b.id);
  const fromIdx = currentIds.indexOf(fromId);
  if (fromIdx === -1) return;
  const nextIds = currentIds.filter((id) => id !== fromId);
  const targetIdx = nextIds.indexOf(targetId);
  if (targetIdx === -1) return;
  nextIds.splice(placement === 'before' ? targetIdx : targetIdx + 1, 0, fromId);
  if (nextIds.every((id, idx) => id === currentIds[idx])) return;

  boardReorderPending.value = true;
  try {
    await mutate(`/api/ui/projects/${projectId.value}/order`, 'PATCH', {
      kind: 'BOARDS',
      itemIds: nextIds,
    });
  } finally {
    boardReorderPending.value = false;
  }
}

function onCardDragStart(issueId: string, fromColId: string, e: DragEvent) {
  if (!canEdit.value || bulkBusy.value) {
    e.preventDefault();
    return;
  }
  dragColId.value = null;
  dragCard.value = { issueId, fromColId, bulk: selected.get(issueId) === fromColId && selected.size > 1 };
  e.dataTransfer?.setData('text/plain', issueId);
  if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
}

function onColDragStart(colId: string, e: DragEvent) {
  if (!canAdmin.value) return;
  dragCard.value = null;
  dragColId.value = colId;
  e.dataTransfer?.setData('text/plain', colId);
  if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
}

function onDragEnd() {
  dragCard.value = null;
  dragColId.value = null;
  overColId.value = null;
  cardPlacement.value = null;
}

function findCardPlacement(event: DragEvent, movingIssueId: string): CardPlacement | null {
  const column = event.currentTarget as HTMLElement;
  let lastIssueId: string | undefined;
  for (const card of column.querySelectorAll<HTMLElement>('[data-issue-id]')) {
    const targetIssueId = card.dataset.issueId;
    if (!targetIssueId || targetIssueId === movingIssueId) continue;
    const rect = card.getBoundingClientRect();
    if (event.clientY < rect.top + rect.height / 2) return { targetIssueId, placement: 'before' };
    lastIssueId = targetIssueId;
  }
  return lastIssueId ? { targetIssueId: lastIssueId, placement: 'after' } : null;
}

function onDragOverColumn(colId: string, event: DragEvent) {
  if (!dragCard.value && !dragColId.value) return;
  const target = board.value?.columns.find((column) => column.id === colId);
  if (dragCard.value && dragCard.value.fromColId !== colId && target && !canDropCardInto(target)) {
    overColId.value = colId;
    cardPlacement.value = null;
    if (event.dataTransfer) event.dataTransfer.dropEffect = 'none';
    return;
  }
  const sameColumn = dragCard.value?.fromColId === colId;
  if (sameColumn && !dragCard.value?.bulk && !canReorderCards.value) return;

  event.preventDefault();
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move';
  overColId.value = colId;
  cardPlacement.value =
    dragCard.value && !dragCard.value.bulk && canReorderCards.value
      ? findCardPlacement(event, dragCard.value.issueId)
      : null;
}

function onDragLeaveColumn(colId: string, event: DragEvent) {
  const column = event.currentTarget as HTMLElement;
  if (event.relatedTarget instanceof Node && column.contains(event.relatedTarget)) return;
  if (overColId.value === colId) {
    overColId.value = null;
    cardPlacement.value = null;
  }
}

async function onDropColumn(toColId: string, event: DragEvent) {
  const b = board.value;
  if (!b || !canEdit.value) return;

  if (canAdmin.value && dragColId.value && dragColId.value !== toColId) {
    const fromColId = dragColId.value;
    onDragEnd();
    await mutate(`/api/ui/boards/${b.id}/columns/reorder`, 'POST', { fromColId, toColId });
    return;
  }

  if (dragCard.value) {
    const { issueId, fromColId, bulk } = dragCard.value;
    if (bulk) {
      onDragEnd();
      if (targetOptions.value.some((option) => option.value === toColId)) await moveSelected(toColId);
      return;
    }
    const placement = canReorderCards.value ? findCardPlacement(event, issueId) : null;
    onDragEnd();
    if (fromColId !== toColId && targetOptions.value.some((option) => option.value === toColId)) {
      await performMove(issueId, fromColId, toColId, {}, placement);
    } else if (fromColId === toColId && placement) {
      await reorderCard(toColId, issueId, placement);
    }
    return;
  }
  onDragEnd();
}

async function performMove(
  issueId: string,
  fromColId: string,
  toColId: string,
  extraFields: Record<string, unknown>,
  placement: CardPlacement | null = null
) {
  const b = board.value;
  if (!b) return;
  const res = await mutate(`/api/ui/boards/${b.id}/move`, 'POST', {
    issueId,
    fromColId,
    toColId,
    extraFields,
    ...(placement ? { targetIssueId: placement.targetIssueId, placement: placement.placement } : {}),
  });
  if (board.value?.id !== b.id) return;
  if (!res.ok && res.missingFields && res.missingFields.length > 0) {
    openWorkflowFields(
      { issueId, fromColId, toColId, moved: false, error: res.error, missingFields: res.missingFields },
      extraFields,
      placement
    );
  } else if (res.ok) {
    wfModal.open = false;
    selected.delete(issueId);
    notifyFilteredIssues([issueId]);
    bulkFailures.value = bulkFailures.value.filter((failure) => failure.issueId !== issueId);
  }
}

function openWorkflowFields(
  failure: MoveFailure,
  values: Record<string, unknown> = {},
  placement: CardPlacement | null = null
) {
  Object.assign(wfModal, {
    open: true,
    issueId: failure.issueId,
    fromColId: failure.fromColId,
    toColId: failure.toColId,
    error: failure.error || 'Заполните обязательные поля для перехода',
    fields: failure.missingFields,
    values: { ...values },
    placement,
  });
}

async function submitWorkflowModal() {
  await performMove(wfModal.issueId, wfModal.fromColId, wfModal.toColId, { ...wfModal.values }, wfModal.placement);
}

async function reorderCard(colId: string, issueId: string, position: CardPlacement) {
  if (!board.value) return;
  await mutate(`/api/ui/boards/${board.value.id}/cards/reorder`, 'POST', { colId, issueId, ...position });
}

async function reorderCardWithKeyboard(col: BoardColumn, issueId: string, direction: -1 | 1, event: KeyboardEvent) {
  if (!canReorderCards.value || !board.value || !project.value) return;
  event.preventDefault();
  const card = event.currentTarget as HTMLElement;
  const issues = getColumnIssues(board.value, col, project.value, filters);
  const index = issues.findIndex((issue) => issue.id === issueId);
  const target = issues[index + direction];
  if (index < 0 || !target) return;
  await reorderCard(col.id, issueId, { targetIssueId: target.id, placement: direction < 0 ? 'before' : 'after' });
  card.focus({ preventScroll: true });
}

async function onChangeSort(sortBy: string) {
  const currentBoard = board.value;
  if (!currentBoard || sortPending.value || !sortBy || sortBy === currentBoard.sortBy) return;
  sortPending.value = true;
  try {
    await mutate(`/api/ui/boards/${currentBoard.id}`, 'PATCH', { sortBy });
  } catch {
    pushToast('error', locale.value === 'en' ? 'Failed to save sort order' : 'Не удалось сохранить сортировку');
  } finally {
    sortPending.value = false;
  }
}

async function toggleVisibleField(fieldId: string) {
  if (!board.value) return;
  const current = new Set(board.value.visibleFields);
  if (current.has(fieldId)) current.delete(fieldId);
  else current.add(fieldId);
  await mutate(`/api/ui/boards/${board.value.id}`, 'PATCH', { visibleFields: Array.from(current) });
}

function prioClass(prioId: string) {
  if (prioId === 'pr-critical') return 'card-prio-critical';
  if (prioId === 'pr-high') return 'card-prio-high';
  return '';
}

function formatCustomField(fieldId: string, val: unknown): string {
  if (val == null || val === '') return '';
  const cf = project.value?.customFields.find((f) => f.id === fieldId);
  if (!cf) return String(val);
  if (cf.type === 'single_select') {
    return cf.options.find((o) => o.id === val)?.label || String(val);
  }
  if (cf.type === 'boolean') return val ? 'Да' : 'Нет';
  if (cf.type === 'user') return getUser(String(val))?.name || String(val);
  return String(val);
}
</script>

<template>
  <section v-if="project && board" class="board-page">
    <header class="view-topbar">
      <div class="topbar-left">
        <Kanban :size="14" style="color:var(--text-secondary)" />
        <span class="mono" style="color:var(--text-muted);font-weight:600">{{ project.key }}</span>
        <div class="tab-strip">
          <RouterLink
            v-for="b in projectBoards"
            :key="b.id"
            :to="projectPath(project.id, `boards/${b.id}`)"
            class="strip-tab"
            :class="{
              active: b.id === board.id,
              'is-draggable': canAdmin && projectBoards.length > 1,
              'is-dragging': dragBoardId === b.id,
              'tab-drop-before': overBoardId === b.id && overBoardPlacement === 'before',
              'tab-drop-after': overBoardId === b.id && overBoardPlacement === 'after',
            }"
            :draggable="canAdmin && projectBoards.length > 1"
            :title="canAdmin && projectBoards.length > 1 ? (locale === 'en' ? 'Drag to reorder boards' : 'Перетащите для изменения порядка досок') : undefined"
            @dragstart="onBoardTabDragStart(b.id, $event)"
            @dragover="onBoardTabDragOver(b.id, $event)"
            @dragleave="onBoardTabDragLeave(b.id, $event)"
            @drop="onBoardTabDrop(b.id, $event)"
            @dragend="onBoardTabDragEnd"
          >
            {{ b.name }}
          </RouterLink>
        </div>
      </div>

      <div class="topbar-right">
        <input v-model="filters.q" class="input input-sm" style="width:155px" :placeholder="t('board.filterPlaceholder')" />
        <div ref="filtersPopover" class="board-filter-control" @keydown.esc="closeFiltersOnEscape">
          <button
            ref="filtersTrigger"
            type="button" class="btn btn-sm"
            :aria-expanded="filtersPopoverOpen"
            aria-controls="board-filters"
            @click="toggleFiltersPopover"
          >
            <ListFilter :size="14" />
            <span>{{ locale === 'en' ? 'Filter & Sort' : 'Фильтры и сортировка' }}</span>
            <span v-if="activeFilterCount" class="badge">{{ activeFilterCount }}</span>
          </button>
          <div v-if="filtersPopoverOpen" id="board-filters" class="fields-popover board-filter-panel">
            <div class="field-group">
              <span class="field-label">{{ t('common.priority') }}</span>
              <ComboBox v-model="filters.priority" :options="priorityOptions" size="sm" />
            </div>
            <div class="field-group">
              <span class="field-label">{{ t('common.type') }}</span>
              <ComboBox v-model="filters.type" :options="typeOptions" size="sm" />
            </div>
            <div class="field-group">
              <span class="field-label">{{ locale === 'en' ? 'Sort by' : 'Сортировка' }}</span>
              <ComboBox
                :model-value="board.sortBy"
                :options="sortOptions"
                size="sm"
                :disabled="sortPending"
                @change="onChangeSort"
              />
            </div>
            <label class="field-toggle" style="margin-top:4px">
              <input v-model="filters.hideClosed" type="checkbox" />
              <span>{{ locale === 'en' ? 'Hide closed issues' : 'Только незакрытые задачи' }}</span>
            </label>
          </div>
        </div>
        <div ref="fieldsPopover" style="position:relative" @keydown.esc="closeFieldsOnEscape">
          <button ref="fieldsTrigger" type="button" class="btn btn-sm" :aria-expanded="fieldsPopoverOpen" aria-controls="board-card-fields" @click="toggleFieldsPopover">
            <SlidersHorizontal :size="12" />
            <span>{{ t('projSettings.tabFields') }}</span>
          </button>
          <div v-if="fieldsPopoverOpen" id="board-card-fields" class="fields-popover">
            <label v-for="f in availableCardFields" :key="f.id" class="field-toggle">
              <input
                type="checkbox"
                :checked="board.visibleFields.includes(f.id)"
                @change="toggleVisibleField(f.id)"
              />
              <span>{{ f.label }}</span>
            </label>
          </div>
        </div>
        <RouterLink
          v-if="canAdmin"
          :to="projectPath(project.id, `settings?tab=boards&editBoard=${encodeURIComponent(board.id)}`)"
          class="btn btn-sm"
          :title="locale === 'en' ? 'Configure board grouping & conditions' : 'Настроить группировку и условия доски'"
        >
          <Settings :size="12" />
          <span v-if="board.filterConditions?.length" class="badge badge-accent mono">{{ board.filterConditions.length }}</span>
        </RouterLink>
        <button v-if="canEdit" type="button" class="btn btn-primary btn-sm" @click="createIssueOpen = true">
          <Plus :size="12" />
          <span>{{ t('board.newIssue') }}</span>
        </button>
      </div>
    </header>

    <div class="board-viewport">
      <div class="columns-track">
        <div
          v-for="col in board.columns"
          :key="col.id"
          class="board-col"
          :class="{
            'drop-target': overColId === col.id && dragCard !== null && (dragCard.fromColId === col.id || canDropCardInto(col)),
            'drop-forbidden': dragCard !== null && dragCard.fromColId !== col.id && !canDropCardInto(col),
            'col-drop-target': overColId === col.id && dragColId !== null && dragColId !== col.id,
          }"
          @dragover="onDragOverColumn(col.id, $event)"
          @dragleave="onDragLeaveColumn(col.id, $event)"
          @drop.prevent="onDropColumn(col.id, $event)"
        >
          <div
            class="col-header"
            :draggable="canAdmin"
            @dragstart="onColDragStart(col.id, $event)"
            @dragend="onDragEnd"
          >
            <div style="display:flex;align-items:center;gap:5px;min-width:0">
              <GripVertical v-if="canAdmin" :size="12" style="color:var(--text-muted);flex-shrink:0" />
              <span class="col-title">{{ col.title }}</span>
            </div>
            <div class="col-count-control">
              <span class="col-count mono">{{ columnIssues.get(col.id)?.length || 0 }}</span>
              <input
                v-if="canEdit" type="checkbox" class="card-select column-select"
                :aria-label="locale === 'en' ? `Select visible issues in ${col.title}` : `Выбрать видимые задачи в колонке «${col.title}»`"
                :checked="!!columnSelection.get(col.id)?.visible && columnSelection.get(col.id)?.selected === columnSelection.get(col.id)?.visible"
                :indeterminate="!!columnSelection.get(col.id)?.selected && columnSelection.get(col.id)?.selected !== columnSelection.get(col.id)?.visible"
                :disabled="bulkBusy || !columnSelection.get(col.id)?.visible" draggable="false"
                @change="(event) => toggleColumn(col.id, (event.target as HTMLInputElement).checked)"
              />
            </div>
          </div>

          <div v-if="dragCard && overColId === col.id && dragCard.fromColId !== col.id" class="drop-preview"
            :class="{ blocked: !canDropCardInto(col) }">{{ dropPreview(col) }}</div>
          <div class="col-cards">
            <div
              v-for="iss in columnIssues.get(col.id)"
              :key="iss.id"
              class="issue-card"
              :style="iss.cardColor ? { borderLeft: `3px solid ${iss.cardColor}` } : undefined"
              :class="[
                !iss.cardColor ? prioClass(iss.priorityId) : '',
                {
                  'card-selected': selected.get(iss.id) === col.id,
                  'card-dragging': dragCard?.bulk ? selected.get(iss.id) === col.id : dragCard?.issueId === iss.id && dragCard.fromColId === col.id,
                  'card-drop-before': overColId === col.id && cardPlacement?.targetIssueId === iss.id && cardPlacement.placement === 'before',
                  'card-drop-after': overColId === col.id && cardPlacement?.targetIssueId === iss.id && cardPlacement.placement === 'after',
                },
              ]"
              :data-issue-id="iss.id"
              :draggable="canEdit"
              @dragstart="onCardDragStart(iss.id, col.id, $event)"
              @dragend="onDragEnd"
            >
              <div class="card-top">
                <span class="card-key mono">{{ iss.key }}</span>
                <input
                  v-if="canEdit"
                  type="checkbox" class="card-select"
                  :aria-label="`Выбрать ${iss.key}`"
                  :checked="selected.get(iss.id) === col.id"
                  :disabled="bulkBusy"
                  @change="toggleCard(iss.id, col.id)"
                />
              </div>

              <RouterLink
                :to="issuePath(iss.id)"
                class="card-title card-link"
                :draggable="false"
                :aria-keyshortcuts="canReorderCards ? 'Alt+ArrowUp Alt+ArrowDown' : undefined"
                @keydown.alt.up="reorderCardWithKeyboard(col, iss.id, -1, $event)"
                @keydown.alt.down="reorderCardWithKeyboard(col, iss.id, 1, $event)"
              >{{ iss.title }}</RouterLink>

              <div class="card-meta">
                <span
                  v-if="board.visibleFields.includes('status')"
                  class="badge"
                >
                  <span
                    class="status-dot"
                    :style="{ background: project.statuses.find((s) => s.id === iss.statusId)?.color || '#94a3b8' }"
                  ></span>
                  {{ project.statuses.find((s) => s.id === iss.statusId)?.name }}
                </span>
                <span
                  v-if="board.visibleFields.includes('type')"
                  class="badge"
                >
                  {{ project.issueTypes.find((t) => t.id === iss.typeId)?.name }}
                </span>
                <span
                  v-if="board.visibleFields.includes('priority')"
                  class="badge"
                >
                  {{ project.priorities.find((p) => p.id === iss.priorityId)?.name }}
                </span>
                <span
                  v-if="board.visibleFields.includes('dueDate') && iss.dueDate"
                  class="badge mono"
                >
                  {{ iss.dueDate }}
                </span>
                <template v-for="cf in project.customFields.filter((f) => board!.visibleFields.includes(f.id))" :key="cf.id">
                  <span v-if="getEffectiveFieldValue(iss, project, cf.id)" class="badge">
                    {{ formatCustomField(cf.id, getEffectiveFieldValue(iss, project, cf.id)) }}
                  </span>
                </template>
                <template v-if="board.visibleFields.includes('tags')">
                  <span v-for="tag in iss.tags" :key="tag" class="badge mono">#{{ tag }}</span>
                </template>
                <span
                  v-if="issueChecklistProgress(iss).total > 0"
                  class="badge mono"
                  :class="{ 'badge-success': issueChecklistProgress(iss).done === issueChecklistProgress(iss).total }"
                  :title="locale === 'en' ? 'Checklist progress' : 'Прогресс чек-листов'"
                >
                  <CheckSquare :size="10" />
                  <span>{{ issueChecklistProgress(iss).done }}/{{ issueChecklistProgress(iss).total }}</span>
                </span>
                <span
                  v-if="board.visibleFields.includes('assignee') && iss.assigneeId"
                  class="avatar"
                  style="width:18px;height:18px;font-size:9.5px;margin-left:auto"
                  :title="getUser(iss.assigneeId)?.name"
                >
                  {{ getUser(iss.assigneeId)?.initials }}
                </span>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- Create Issue Modal -->
    <div v-if="canEdit && (selected.size || bulkFailures.length)" ref="bulkDockEl" class="bulk-dock-wrap">
      <div v-if="bulkFailures.length" class="bulk-move-results" role="alert" aria-label="Ошибки массовой операции">
        <ul class="bulk-move-results-list">
          <li v-for="failure in bulkFailures" :key="failure.issueId">
            <span>{{ issueKey(failure.issueId) }} · {{ failure.error }}</span>
            <button
              v-if="failure.missingFields.length && failure.toColId"
              type="button"
              class="btn btn-sm"
              :disabled="bulkBusy"
              @click="openWorkflowFields(failure)"
            >
              Заполнить поля
            </button>
          </li>
        </ul>
        <button
          type="button"
          class="btn btn-ghost btn-sm"
          :title="t('common.close')"
          :aria-label="t('common.close')"
          @click="bulkFailures = []"
        >
          <X :size="12" />
        </button>
      </div>

      <div v-if="selected.size" class="board-bulk-tools" role="toolbar" aria-label="Массовые действия над задачами">
        <span class="bulk-count badge badge-accent mono" role="status">
          {{ locale === 'en' ? `Selected: ${selected.size}` : `Выбрано: ${selected.size}` }}
        </span>

        <template v-if="targetOptions.length">
          <span class="bulk-dock-divider" aria-hidden="true"></span>
          <div class="bulk-target">
            <ComboBox
              v-model="bulkTargetId"
              :options="targetOptions"
              :disabled="bulkBusy"
              :placeholder="locale === 'en' ? 'Target column…' : 'Колонка…'"
              size="sm"
            />
          </div>
          <button
            type="button"
            class="btn btn-primary btn-sm"
            :disabled="bulkBusy || !bulkTargetId"
            @click="moveSelected(bulkTargetId)"
          >
            {{ bulkBusy ? (locale === 'en' ? 'Moving…' : 'Перенос…') : (locale === 'en' ? 'Move' : 'Перенести') }}
          </button>
        </template>

        <span class="bulk-dock-divider" aria-hidden="true"></span>

        <div class="bulk-field-select">
          <ComboBox
            :model-value="bulkPriorityDraft"
            :options="bulkPriorityOptions"
            :disabled="bulkBusy"
            :placeholder="locale === 'en' ? 'Priority…' : 'Приоритет…'"
            size="sm"
            @change="onBulkPriorityChange"
          />
        </div>

        <div class="bulk-field-select">
          <ComboBox
            :model-value="bulkAssigneeDraft"
            :options="bulkAssigneeOptions"
            :disabled="bulkBusy"
            :placeholder="locale === 'en' ? 'Assignee…' : 'Исполнитель…'"
            size="sm"
            @change="onBulkAssigneeChange"
          />
        </div>

        <div class="bulk-popover-anchor">
          <button
            type="button"
            class="btn btn-sm"
            :class="{ 'btn-active': bulkPopover === 'tags' }"
            :disabled="bulkBusy"
            :title="locale === 'en' ? 'Add or remove tags' : 'Добавить или убрать теги'"
            @click="bulkPopover = bulkPopover === 'tags' ? null : 'tags'"
          >
            <Tag :size="12" />
            <span>{{ locale === 'en' ? 'Tags' : 'Теги' }}</span>
          </button>
          <div v-if="bulkPopover === 'tags'" class="bulk-popover bulk-tags-popover">
            <input
              v-model="bulkTagInput"
              class="input input-sm"
              :placeholder="locale === 'en' ? 'tag1, tag2…' : 'тег1, тег2…'"
              @keydown.enter.prevent="submitBulkTags('add')"
            />
            <div class="bulk-popover-actions">
              <button type="button" class="btn btn-primary btn-sm" :disabled="!bulkTagInput.trim() || bulkBusy" @click="submitBulkTags('add')">
                {{ locale === 'en' ? 'Add' : 'Добавить' }}
              </button>
              <button type="button" class="btn btn-sm" :disabled="!bulkTagInput.trim() || bulkBusy" @click="submitBulkTags('remove')">
                {{ locale === 'en' ? 'Remove' : 'Убрать' }}
              </button>
            </div>
          </div>
        </div>

        <div class="bulk-popover-anchor">
          <button
            type="button"
            class="btn btn-sm"
            :class="{ 'btn-active': bulkPopover === 'color' }"
            :disabled="bulkBusy"
            :title="locale === 'en' ? 'Card color' : 'Цвет карточки'"
            @click="bulkPopover = bulkPopover === 'color' ? null : 'color'"
          >
            <Palette :size="12" />
            <span>{{ locale === 'en' ? 'Color' : 'Цвет' }}</span>
          </button>
          <div v-if="bulkPopover === 'color'" class="bulk-popover bulk-color-popover">
            <div class="color-swatches">
              <button
                type="button"
                class="color-swatch color-swatch-none"
                :title="locale === 'en' ? 'Clear color' : 'Сбросить цвет'"
                @click="onBulkColorPick(null)"
              >
                ×
              </button>
              <button
                v-for="preset in CARD_COLOR_PRESETS"
                :key="preset.value"
                type="button"
                class="color-swatch"
                :style="{ background: preset.value }"
                :title="locale === 'en' ? preset.labelEn : preset.labelRu"
                @click="onBulkColorPick(preset.value)"
              ></button>
            </div>
          </div>
        </div>

        <span class="bulk-dock-divider" aria-hidden="true"></span>

        <button
          type="button"
          class="btn btn-sm"
          :disabled="bulkBusy"
          :title="locale === 'en' ? 'Archive selected' : 'Архивировать выбранные'"
          :aria-label="locale === 'en' ? 'Archive selected' : 'Архивировать выбранные'"
          @click="onBulkArchive"
        >
          <Archive :size="13" />
        </button>

        <button
          type="button"
          class="btn btn-danger btn-sm"
          :disabled="bulkBusy"
          :title="locale === 'en' ? 'Delete selected' : 'Удалить выбранные'"
          :aria-label="locale === 'en' ? 'Delete selected' : 'Удалить выбранные'"
          @click="onBulkDelete"
        >
          <Trash2 :size="13" />
        </button>

        <button
          type="button"
          class="btn btn-ghost btn-sm"
          :disabled="bulkBusy"
          :title="locale === 'en' ? 'Clear selection (Esc)' : 'Снять выбор (Esc)'"
          :aria-label="locale === 'en' ? 'Clear selection' : 'Снять выбор'"
          @click="clearSelection"
        >
          <X :size="13" />
        </button>
      </div>
    </div>

    <CreateIssueModal
      :open="createIssueOpen"
      :project-id="project.id"
      @created="issueCreated"
      @close="createIssueOpen = false"
    />

    <RequiredIssueFields v-if="wfModal.open" :project="project" :fields="wfModal.fields" :error="wfModal.error" :values="wfModal.values"
      @change="(id, value) => wfModal.values[id] = value" @close="wfModal.open = false" @submit="submitWorkflowModal" />
  </section>

  <section v-else-if="project" class="empty-state">
    <div style="font-weight:600;color:var(--text-primary)">В проекте {{ project.key }} пока нет досок</div>
    <RouterLink v-if="canAdmin" :to="projectPath(project.id, 'settings?tab=boards')" class="btn btn-sm">
      Настройки досок
    </RouterLink>
  </section>

  <ErrorStateCard
    v-else
    :code="404"
    title="Доска недоступна или не найдена"
    description="Проверьте адрес проекта или доски — возможно, она была удалена или у вас нет прав доступа."
  />

</template>
