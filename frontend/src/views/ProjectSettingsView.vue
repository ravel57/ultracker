<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ArrowLeftRight, GitBranch, Layers, Link2, Lock, Pencil, Plus, Settings, Sparkles, Tag, Trash2, X } from 'lucide-vue-next';
import BoardConditionsEditor, { type EditableCondition } from '../components/BoardConditionsEditor.vue';
import ComboBox from '../components/ComboBox.vue';
import ErrorStateCard from '../components/ErrorStateCard.vue';
import BoardDropActionsEditor from '../components/BoardDropActionsEditor.vue';
import FieldDefinitionOptions from '../components/FieldDefinitionOptions.vue';
import IssueTypeSettings from '../components/IssueTypeSettings.vue';
import OrderHandle from '../components/OrderHandle.vue';
import ProjectCanvasesSettings from '../components/ProjectCanvasesSettings.vue';
import ProjectIssueTemplatesSettings from '../components/ProjectIssueTemplatesSettings.vue';
import { confirmDialog } from '../confirm';
import { locale, t } from '../i18n';
import {
  COMPUTED_REGEX_PRESETS,
  escapeRegexLiteral,
  evaluateComputedField,
  extractRegexValue,
  validateRegexPattern,
} from '../utils/computedFields';
import {
  canAdminProject,
  getExplicitProjectRole,
  getProjectByRoute,
  getProjectRole,
  matchesConditionGroup,
  mutate,
  projectPath,
  roleLabel,
  store,
} from '../store';
import type { Board, BoardColumn, BoardCondition, CustomFieldDef } from '../types';

const route = useRoute();
const router = useRouter();
const activeTab = ref<'general' | 'fields' | 'workflow' | 'boards' | 'canvases' | 'templates' | 'access'>('general');
const workflowSubTab = ref<'types' | 'statuses' | 'priorities' | 'link_types'>('types');
watch(() => route.query.tab, (tab) => {
  if (tab === 'boards' || tab === 'canvases' || tab === 'templates' || tab === 'fields' || tab === 'workflow' || tab === 'access') {
    activeTab.value = tab;
  }
}, { immediate: true });

const state = computed(() => store.state!);
const project = computed(() => getProjectByRoute(String(route.params.projectSlug || '')));
const canAdmin = computed(() => (project.value ? canAdminProject(project.value.id) : false));
const projectIssues = computed(() =>
  project.value ? state.value.issues.filter((i) => i.projectId === project.value!.id && !i.archived) : []
);

interface EditableDropAction {
  field: string;
  value: unknown;
}

interface EditableBoardColumn {
  id: string;
  title: string;
  matchMode: 'all' | 'any';
  conditions: EditableCondition[];
  dropActions: EditableDropAction[];
}

function defaultRuleColumns(): EditableBoardColumn[] {
  return [
    {
      id: '',
      title: locale.value === 'en' ? 'Column 1' : 'Колонка 1',
      matchMode: 'all',
      conditions: [{ field: 'title', operator: 'regex', value: '^LIC-', values: [] }],
      dropActions: [],
    },
    {
      id: '',
      title: locale.value === 'en' ? 'Other' : 'Прочие',
      matchMode: 'all',
      conditions: [],
      dropActions: [],
    },
  ];
}

const projectBoards = computed(() =>
  state.value.boards
    .filter((board) => board.projectId === project.value?.id)
    .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
);
const createBoardOpen = ref(false);
const boardForm = reactive<{
  name: string;
  groupBy: string;
  groupFieldId: string;
  groupRegexSource: string;
  groupRegexPattern: string;
  groupRegexIndex: number;
  filterMatchMode: 'all' | 'any';
  filterConditions: EditableCondition[];
  columns: EditableBoardColumn[];
}>({
  name: '',
  groupBy: 'status',
  groupFieldId: '',
  groupRegexSource: 'title',
  groupRegexPattern: '^([A-Z0-9]+)-',
  groupRegexIndex: 1,
  filterMatchMode: 'all',
  filterConditions: [],
  columns: defaultRuleColumns(),
});

// --- Edit Board Grouping & Multi-Conditions ---
const editingBoardId = ref<string | null>(null);
const editingBoard = computed(() =>
  editingBoardId.value ? projectBoards.value.find((b) => b.id === editingBoardId.value) || null : null
);
const boardColDragId = ref<string | null>(null);
const boardColHoverId = ref<string | null>(null);
const boardColBusy = ref(false);

async function reorderEditingBoardColumn(fromColId: string, toColId: string) {
  if (!editingBoard.value || !canAdmin.value || boardColBusy.value || fromColId === toColId) return;
  boardColBusy.value = true;
  try {
    await mutate(
      `/api/ui/boards/${editingBoard.value.id}/columns/reorder`,
      'POST',
      { fromColId, toColId },
      locale.value === 'en' ? 'Column order updated' : 'Порядок колонок сохранён'
    );
  } finally {
    boardColBusy.value = false;
  }
}

function moveEditingBoardColumn(colId: string, direction: -1 | 1) {
  const cols = editingBoard.value?.columns || [];
  const idx = cols.findIndex((c) => c.id === colId);
  const target = cols[idx + direction];
  if (idx < 0 || !target) return;
  void reorderEditingBoardColumn(colId, target.id);
}

function startBoardColDrag(colId: string, event: DragEvent) {
  if (!canAdmin.value || boardColBusy.value) {
    event.preventDefault();
    return;
  }
  boardColDragId.value = colId;
  boardColHoverId.value = null;
  event.dataTransfer?.setData('text/plain', colId);
  if (event.dataTransfer) event.dataTransfer.effectAllowed = 'move';
}

function clearBoardColDrag() {
  boardColDragId.value = null;
  boardColHoverId.value = null;
}

function onBoardColDragOver(colId: string, event: DragEvent) {
  if (!boardColDragId.value || boardColDragId.value === colId) return;
  event.preventDefault();
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move';
  boardColHoverId.value = colId;
}

function onBoardColDrop(colId: string, event: DragEvent) {
  if (!boardColDragId.value) return;
  event.preventDefault();
  const fromId = boardColDragId.value;
  clearBoardColDrag();
  if (fromId !== colId) void reorderEditingBoardColumn(fromId, colId);
}
const boardEditForm = reactive<{
  name: string;
  groupBy: string;
  groupFieldId: string;
  groupRegexSource: string;
  groupRegexPattern: string;
  groupRegexIndex: number;
  filterMatchMode: 'all' | 'any';
  filterConditions: EditableCondition[];
  columns: EditableBoardColumn[];
}>({
  name: '',
  groupBy: 'status',
  groupFieldId: '',
  groupRegexSource: 'title',
  groupRegexPattern: '^([A-Z0-9]+)-',
  groupRegexIndex: 1,
  filterMatchMode: 'all',
  filterConditions: [],
  columns: [],
});

function toEditableCondition(c: BoardCondition): EditableCondition {
  const isList = c.operator === 'in' || c.operator === 'not_in';
  const values = Array.isArray(c.value)
    ? c.value.map((v) => String(v))
    : isList && c.value != null
      ? String(c.value).split(',').map((s) => s.trim()).filter(Boolean)
      : [];
  return {
    field: c.field,
    operator: c.operator,
    value: Array.isArray(c.value) ? values.join(', ') : String(c.value ?? ''),
    values,
  };
}

function serializeEditableConditions(list: EditableCondition[]): BoardCondition[] {
  return list
    .filter((c) => Boolean(c.field))
    .map((c): BoardCondition => {
      if (c.operator === 'is_empty' || c.operator === 'is_not_empty') {
        return { field: c.field, operator: c.operator, value: null };
      }
      if (c.operator === 'in' || c.operator === 'not_in') {
        const vals = c.values.length
          ? c.values
          : c.value.split(',').map((s) => s.trim()).filter(Boolean);
        return { field: c.field, operator: c.operator, value: vals };
      }
      return { field: c.field, operator: c.operator, value: c.value };
    });
}

function toEditableColumns(columns: BoardColumn[]): EditableBoardColumn[] {
  return columns.map((col) => ({
    id: col.id,
    title: col.title,
    matchMode: col.matchMode === 'any' ? 'any' : 'all',
    conditions: (col.conditions || []).map(toEditableCondition),
    dropActions: (col.dropActions || []).map((a) => ({ field: a.field, value: a.value })),
  }));
}

function hasOnlyOpenCondition(list: EditableCondition[]): boolean {
  return list.some((c) => c.field === 'statusCategory' && c.operator === 'neq' && c.value === 'done');
}

function toggleOnlyOpenCondition(list: EditableCondition[]) {
  const idx = list.findIndex((c) => c.field === 'statusCategory' && c.operator === 'neq' && c.value === 'done');
  if (idx >= 0) {
    list.splice(idx, 1);
  } else {
    list.unshift({ field: 'statusCategory', operator: 'neq', value: 'done', values: [] });
  }
}

function countFilterMatches(conditions: EditableCondition[], matchMode: 'all' | 'any'): number {
  if (!project.value) return 0;
  const serialized = serializeEditableConditions(conditions);
  return projectIssues.value.filter((iss) => matchesConditionGroup(iss, project.value!, serialized, matchMode)).length;
}

function previewRuleColumnCounts(
  filterConditions: EditableCondition[],
  filterMatchMode: 'all' | 'any',
  columns: EditableBoardColumn[]
): number[] {
  if (!project.value) return columns.map(() => 0);
  const serializedFilters = serializeEditableConditions(filterConditions);
  const serializedCols = columns.map((col) => ({
    matchMode: col.matchMode,
    conditions: serializeEditableConditions(col.conditions),
  }));
  const counts = columns.map(() => 0);
  for (const iss of projectIssues.value) {
    if (!matchesConditionGroup(iss, project.value, serializedFilters, filterMatchMode)) continue;
    const matchedIdx = serializedCols.findIndex((c) =>
      matchesConditionGroup(iss, project.value!, c.conditions, c.matchMode)
    );
    if (matchedIdx >= 0) counts[matchedIdx]++;
  }
  return counts;
}

const createBoardFilterCount = computed(() =>
  countFilterMatches(boardForm.filterConditions, boardForm.filterMatchMode)
);
const editBoardFilterCount = computed(() =>
  countFilterMatches(boardEditForm.filterConditions, boardEditForm.filterMatchMode)
);
const createRuleCounts = computed(() =>
  boardForm.groupBy === 'custom_rules'
    ? previewRuleColumnCounts(boardForm.filterConditions, boardForm.filterMatchMode, boardForm.columns)
    : []
);
const editRuleCounts = computed(() =>
  boardEditForm.groupBy === 'custom_rules'
    ? previewRuleColumnCounts(boardEditForm.filterConditions, boardEditForm.filterMatchMode, boardEditForm.columns)
    : []
);

function previewBoardRegexColumns(
  sourceField: string,
  pattern: string,
  groupIndex: number,
  filterConditions: EditableCondition[],
  filterMatchMode: 'all' | 'any'
) {
  const error = validateRegexPattern(pattern);
  if (error || !project.value) {
    return { error, buckets: [] as Array<{ value: string; count: number }>, unmatched: 0 };
  }
  const serialized = serializeEditableConditions(filterConditions);
  const eligible = projectIssues.value.filter((iss) =>
    matchesConditionGroup(iss, project.value!, serialized, filterMatchMode)
  );
  const counts = new Map<string, number>();
  let unmatched = 0;
  for (const iss of eligible) {
    const v = extractRegexValue(iss, sourceField, pattern, groupIndex);
    if (v) counts.set(v, (counts.get(v) || 0) + 1);
    else unmatched++;
  }
  const buckets = Array.from(counts.entries())
    .map(([value, count]) => ({ value, count }))
    .sort((a, b) => a.value.localeCompare(b.value));
  return { error: null as string | null, buckets, unmatched };
}

const createBoardRegexPreview = computed(() =>
  boardForm.groupBy === 'regex'
    ? previewBoardRegexColumns(
        boardForm.groupRegexSource,
        boardForm.groupRegexPattern,
        boardForm.groupRegexIndex,
        boardForm.filterConditions,
        boardForm.filterMatchMode
      )
    : null
);

const editBoardRegexPreview = computed(() =>
  boardEditForm.groupBy === 'regex'
    ? previewBoardRegexColumns(
        boardEditForm.groupRegexSource,
        boardEditForm.groupRegexPattern,
        boardEditForm.groupRegexIndex,
        boardEditForm.filterConditions,
        boardEditForm.filterMatchMode
      )
    : null
);

function applyBoardRegexPreset(
  target: { groupRegexSource: string; groupRegexPattern: string; groupRegexIndex: number },
  preset: (typeof COMPUTED_REGEX_PRESETS)[number]
) {
  target.groupRegexSource = preset.sourceField;
  target.groupRegexPattern = preset.pattern;
  target.groupRegexIndex = preset.groupIndex;
}

function generateRuleColumnsFromRegex(form: typeof boardForm) {
  if (!project.value) return;
  const regexCond = form.filterConditions.find((c) => c.operator === 'regex' && c.value.trim());
  const sourceField = regexCond && ['title', 'description', 'key', 'tags'].includes(regexCond.field)
    ? regexCond.field
    : form.groupRegexSource || 'title';
  const pattern = regexCond?.value.trim() || form.groupRegexPattern.trim() || '^([A-Z0-9]+)-';
  const groupIndex = form.groupRegexIndex ?? 1;
  if (validateRegexPattern(pattern)) return;

  const serialized = serializeEditableConditions(form.filterConditions);
  const eligible = projectIssues.value.filter((iss) =>
    matchesConditionGroup(iss, project.value!, serialized, form.filterMatchMode)
  );

  // Map extracted group value -> sample matched prefix/token to build exact column regex
  const valuesMap = new Map<string, { fullPrefix: string }>();
  let hasUnmatched = false;
  const re = new RegExp(pattern);
  const startsWithAnchor = pattern.startsWith('^');

  for (const iss of eligible) {
    let text = iss.title || '';
    if (sourceField === 'description') text = iss.description || '';
    else if (sourceField === 'key') text = iss.key || '';
    else if (sourceField === 'tags') text = (iss.tags || []).join(' ');

    const match = re.exec(text);
    if (!match) {
      hasUnmatched = true;
      continue;
    }
    const idx = Math.max(0, groupIndex);
    const val = (idx < match.length && match[idx] ? match[idx] : match[0])?.trim();
    if (!val) {
      hasUnmatched = true;
      continue;
    }
    if (!valuesMap.has(val)) {
      const full = match[0] || val;
      const escapedVal = escapeRegexLiteral(val);
      // Preserve trailing delimiter (e.g. '-' in '^([A-Z0-9]+)-') if matched directly after val
      const suffix = full.startsWith(val) ? escapeRegexLiteral(full.slice(val.length)) : '';
      valuesMap.set(val, { fullPrefix: `${startsWithAnchor ? '^' : ''}${escapedVal}${suffix}` });
    }
  }

  const sortedValues = Array.from(valuesMap.entries()).sort((a, b) => a[0].localeCompare(b[0]));
  if (sortedValues.length === 0) return;

  const generated: EditableBoardColumn[] = sortedValues.map(([val, meta]) => ({
    id: '',
    title: val,
    matchMode: 'all',
    conditions: [
      {
        field: sourceField,
        operator: 'regex',
        value: meta.fullPrefix,
        values: [],
      },
    ],
    dropActions: [],
  }));

  if (hasUnmatched) {
    generated.push({
      id: '',
      title: locale.value === 'en' ? 'Other' : 'Прочие',
      matchMode: 'all',
      conditions: [],
      dropActions: [],
    });
  }

  form.columns.splice(0, form.columns.length, ...generated);
}

function startEditBoard(board: Board) {
  editingBoardId.value = board.id;
  boardEditForm.name = board.name;
  boardEditForm.groupBy = board.groupBy;
  boardEditForm.groupFieldId = board.groupFieldId || '';
  boardEditForm.filterMatchMode = board.filterMatchMode === 'any' ? 'any' : 'all';
  boardEditForm.filterConditions = (board.filterConditions || []).map(toEditableCondition);
  const filterRegex = boardEditForm.filterConditions.find((c) => c.operator === 'regex' && c.value.trim());
  boardEditForm.groupRegexSource =
    board.groupRegexSource ||
    (filterRegex && ['title', 'description', 'key', 'tags'].includes(filterRegex.field) ? filterRegex.field : 'title');
  boardEditForm.groupRegexPattern = board.groupRegexPattern || filterRegex?.value.trim() || '^([A-Z0-9]+)-';
  boardEditForm.groupRegexIndex = board.groupRegexIndex ?? 1;
  boardEditForm.columns =
    board.groupBy === 'custom_rules' && board.columns.length
      ? toEditableColumns(board.columns)
      : defaultRuleColumns();
}

function cancelEditBoard() {
  editingBoardId.value = null;
}

watch(
  [() => route.query.editBoard, projectBoards],
  ([editId, list]) => {
    if (typeof editId === 'string' && editId && editingBoardId.value !== editId) {
      const target = list.find((b) => b.id === editId);
      if (target) startEditBoard(target);
    }
  },
  { immediate: true }
);

watch(() => project.value?.id, () => {
  createBoardOpen.value = false;
  editingBoardId.value = null;
  boardForm.name = '';
  boardForm.groupBy = 'status';
  boardForm.groupFieldId = '';
  boardForm.filterMatchMode = 'all';
  boardForm.filterConditions = [];
  boardForm.columns = defaultRuleColumns();
});

const groupByOptions = computed(() => [
  { value: 'status', label: locale.value === 'en' ? 'By status' : 'По статусам' },
  { value: 'regex', label: locale.value === 'en' ? 'By RegExp (auto columns)' : 'По регулярному выражению (автоколонки)' },
  { value: 'custom_field', label: locale.value === 'en' ? 'By custom / auto field' : 'По пользовательскому / автополю' },
  { value: 'assignee', label: locale.value === 'en' ? 'By assignee' : 'По исполнителям' },
  { value: 'priority', label: locale.value === 'en' ? 'By priority' : 'По приоритету' },
  { value: 'type', label: locale.value === 'en' ? 'By type' : 'По типу' },
  { value: 'tags', label: locale.value === 'en' ? 'By tags' : 'По тегам' },
  { value: 'custom_rules', label: locale.value === 'en' ? 'Custom rules (multi-conditions)' : 'Произвольные правила (мульти-условия)' },
]);

const boardFieldOptions = computed(() =>
  (project.value?.customFields || [])
    .filter((f) => !f.archived && (f.type === 'single_select' || f.type === 'multi_select' || f.type === 'boolean' || f.type === 'computed' || f.type === 'string'))
    .map((f) => ({
      value: f.id,
      label: f.type === 'computed' ? `${f.name} (RegExp)` : f.name,
    }))
);

function addRuleColumnTo(target: EditableBoardColumn[]) {
  target.push({
    id: '',
    title: locale.value === 'en' ? `Column ${target.length + 1}` : `Колонка ${target.length + 1}`,
    matchMode: 'all',
    conditions: [{ field: 'title', operator: 'regex', value: '', values: [] }],
    dropActions: [],
  });
}

function removeRuleColumnFrom(target: EditableBoardColumn[], index: number) {
  target.splice(index, 1);
}

function moveRuleColumn(columns: EditableBoardColumn[], index: number, offset: -1 | 1) {
  const destination = index + offset;
  if (destination < 0 || destination >= columns.length) return;
  const [column] = columns.splice(index, 1);
  columns.splice(destination, 0, column);
}

function serializeEditableColumns(columns: EditableBoardColumn[]) {
  return columns.map((col) => ({
    id: col.id,
    title: col.title.trim() || (locale.value === 'en' ? 'Column' : 'Колонка'),
    value: null,
    isEmptyColumn: false,
    matchMode: col.matchMode,
    conditions: serializeEditableConditions(col.conditions),
    dropActions: col.dropActions.filter((a) => Boolean(a.field)).map((a) => ({ field: a.field, value: a.value })),
  }));
}

function boardGroupingSummary(board: Board): string {
  const opt = groupByOptions.value.find((o) => o.value === board.groupBy);
  const filterNote = board.filterConditions?.length
    ? ` · ${locale.value === 'en' ? 'filters' : 'условий'}: ${board.filterConditions.length}`
    : '';
  if (board.groupBy === 'regex') {
    return `RegExp: ${board.groupRegexPattern || '—'} · ${board.columns.length}${filterNote}`;
  }
  if (board.groupBy === 'custom_field') {
    const cf = project.value?.customFields.find((f) => f.id === board.groupFieldId);
    const cfLabel = cf ? `${cf.name}${cf.type === 'computed' ? ' (RegExp)' : ''}` : '—';
    return `${locale.value === 'en' ? 'Field' : 'По полю'}: ${cfLabel} · ${board.columns.length}${filterNote}`;
  }
  return `${opt?.label || board.groupBy} · ${board.columns.length}${filterNote}`;
}

async function createBoard() {
  const projectId = project.value?.id;
  if (!projectId || !canAdmin.value || !boardForm.name.trim()) return;
  if (boardForm.groupBy === 'custom_field' && !boardForm.groupFieldId) return;
  if (boardForm.groupBy === 'regex' && (!boardForm.groupRegexPattern.trim() || createBoardRegexPreview.value?.error)) return;
  const payload: Record<string, unknown> = {
    projectId,
    name: boardForm.name.trim(),
    groupBy: boardForm.groupBy,
    groupFieldId: boardForm.groupBy === 'custom_field' ? boardForm.groupFieldId : null,
    filterMatchMode: boardForm.filterMatchMode,
    filterConditions: serializeEditableConditions(boardForm.filterConditions),
    groupRegexSource: boardForm.groupBy === 'regex' ? boardForm.groupRegexSource : null,
    groupRegexPattern: boardForm.groupBy === 'regex' ? boardForm.groupRegexPattern.trim() : null,
    groupRegexIndex: boardForm.groupBy === 'regex' ? boardForm.groupRegexIndex : null,
  };
  if (boardForm.groupBy === 'custom_rules') {
    payload.columns = serializeEditableColumns(boardForm.columns);
  }
  const result = await mutate<{ id: string }>(
    '/api/ui/boards',
    'POST',
    payload,
    locale.value === 'en' ? 'Board created' : 'Доска создана'
  );
  if (result.ok && result.data?.id) {
    createBoardOpen.value = false;
    boardForm.name = '';
    boardForm.filterConditions = [];
    boardForm.columns = defaultRuleColumns();
    router.push(projectPath(projectId, `boards/${result.data.id}`));
  }
}

async function saveEditBoard() {
  if (!editingBoardId.value || !boardEditForm.name.trim()) return;
  if (boardEditForm.groupBy === 'custom_field' && !boardEditForm.groupFieldId) return;
  if (boardEditForm.groupBy === 'regex' && (!boardEditForm.groupRegexPattern.trim() || editBoardRegexPreview.value?.error)) return;

  const payload: Record<string, unknown> = {
    name: boardEditForm.name.trim(),
    groupBy: boardEditForm.groupBy,
    groupFieldId: boardEditForm.groupBy === 'custom_field' ? boardEditForm.groupFieldId : null,
    filterMatchMode: boardEditForm.filterMatchMode,
    filterConditions: serializeEditableConditions(boardEditForm.filterConditions),
    groupRegexSource: boardEditForm.groupBy === 'regex' ? boardEditForm.groupRegexSource : null,
    groupRegexPattern: boardEditForm.groupBy === 'regex' ? boardEditForm.groupRegexPattern.trim() : null,
    groupRegexIndex: boardEditForm.groupBy === 'regex' ? boardEditForm.groupRegexIndex : null,
  };

  if (boardEditForm.groupBy === 'custom_rules') {
    payload.columns = serializeEditableColumns(boardEditForm.columns);
  }

  const res = await mutate(
    `/api/ui/boards/${editingBoardId.value}`,
    'PATCH',
    payload,
    locale.value === 'en' ? 'Board grouping updated' : 'Условия группировки доски сохранены'
  );
  if (res.ok) {
    editingBoardId.value = null;
  }
}

async function deleteBoard(id: string, name: string) {
  const msg = locale.value === 'en' ? `Delete board "${name}"?` : `Удалить доску «${name}»?`;
  if (!canAdmin.value || !(await confirmDialog(msg))) return;
  const res = await mutate(`/api/ui/boards/${id}`, 'DELETE', undefined, locale.value === 'en' ? 'Board deleted' : 'Доска удалена');
  if (res.ok && editingBoardId.value === id) editingBoardId.value = null;
}

const projectForm = reactive({
  name: '',
  slug: '',
  description: '',
  isPrivate: false,
});

const defaultsForm = reactive({ typeId: '', priorityId: '' });
const orderBusy = ref(false);
type ProjectOrder = 'FIELDS' | 'STATUSES' | 'PRIORITIES' | 'TYPES' | 'TRANSITIONS' | 'BOARDS' | 'LINK_TYPES';

watch(
  [
    () => project.value?.id,
    () => project.value?.name,
    () => project.value?.slug,
    () => project.value?.description,
    () => project.value?.isPrivate,
    () => project.value?.defaultTypeId,
    () => project.value?.defaultPriorityId,
  ],
  ([id, name, slug, description, isPrivate, defaultTypeId, defaultPriorityId], previous) => {
    const changedProject = id !== previous?.[0];
    if (changedProject || projectForm.name === previous?.[1]) projectForm.name = name || '';
    if (changedProject || projectForm.slug === (previous?.[2] || '')) projectForm.slug = slug || '';
    if (changedProject || projectForm.description === previous?.[3]) projectForm.description = description || '';
    if (changedProject || projectForm.isPrivate === previous?.[4]) projectForm.isPrivate = isPrivate ?? false;
    if (changedProject || defaultsForm.typeId === (previous?.[5] || '')) defaultsForm.typeId = defaultTypeId || '';
    if (changedProject || defaultsForm.priorityId === (previous?.[6] || '')) defaultsForm.priorityId = defaultPriorityId || '';
  },
  { immediate: true }
);

const defaultTypeOptions = computed(() => [
  { value: '', label: 'Автоматически' },
  ...(project.value?.issueTypes || []).filter((t) => !t.archived).map((t) => ({ value: t.id, label: t.name })),
]);
const defaultPriorityOptions = computed(() => [
  { value: '', label: 'Автоматически' },
  ...(project.value?.priorities || []).filter((p) => !p.archived).map((p) => ({ value: p.id, label: p.name })),
]);

const saveAsTplForm = reactive({ name: '', description: '' });
const saveAsTplBusy = ref(false);

async function saveAsProjectTemplate() {
  if (!project.value || !saveAsTplForm.name.trim() || saveAsTplBusy.value) return;
  saveAsTplBusy.value = true;
  try {
    const res = await mutate(
      `/api/ui/projects/${project.value.id}/save-as-template`,
      'POST',
      { name: saveAsTplForm.name.trim(), description: saveAsTplForm.description.trim() },
      locale.value === 'en' ? 'Project template saved' : 'Шаблон проекта сохранён'
    );
    if (res.ok) {
      saveAsTplForm.name = '';
      saveAsTplForm.description = '';
    }
  } finally {
    saveAsTplBusy.value = false;
  }
}

async function saveIssueDefaults() {
  if (!project.value) return;
  await mutate(
    `/api/ui/projects/${project.value.id}/defaults`,
    'PATCH',
    { typeId: defaultsForm.typeId || null, priorityId: defaultsForm.priorityId || null },
    'Значения по умолчанию сохранены'
  );
}

type OrderItem = { kind: ProjectOrder; id: string; typeId?: string };
type OrderTarget = OrderItem & { after: boolean };
const draggedItem = ref<OrderItem | null>(null);
const hoveredItem = ref<OrderTarget | null>(null);

watch([activeTab, () => project.value?.id], clearOrderDrag);

function orderIds({ kind, typeId }: OrderItem): string[] {
  const current = project.value;
  if (!current) return [];
  switch (kind) {
    case 'FIELDS': return current.customFields.map((item) => item.id);
    case 'STATUSES': return current.statuses.map((item) => item.id);
    case 'PRIORITIES': return current.priorities.map((item) => item.id);
    case 'TYPES': return current.issueTypes.map((item) => item.id);
    case 'TRANSITIONS': return current.issueTypes.find((item) => item.id === typeId)?.transitions.map(transitionKey) || [];
    case 'BOARDS': return projectBoards.value.map((item) => item.id);
    case 'LINK_TYPES': return current.linkTypes.map((item) => item.id);
  }
}

async function saveOrder(item: OrderItem, ids: string[]) {
  const projectId = project.value?.id;
  if (!projectId || !canAdmin.value || orderBusy.value) return;
  orderBusy.value = true;
  try {
    await mutate(`/api/ui/projects/${projectId}/order`, 'PATCH', { kind: item.kind, itemIds: ids, typeId: item.typeId });
  } finally {
    orderBusy.value = false;
  }
}

function moveItem(item: OrderItem, direction: -1 | 1) {
  const ids = orderIds(item);
  const index = ids.indexOf(item.id);
  const target = index + direction;
  if (index < 0 || target < 0 || target >= ids.length) return;
  ids.splice(index, 1);
  ids.splice(target, 0, item.id);
  return saveOrder(item, ids);
}

function startOrderDrag(item: OrderItem, event: DragEvent) {
  if (!canAdmin.value || orderBusy.value) {
    event.preventDefault();
    return;
  }
  clearOrderDrag();
  draggedItem.value = item;
  event.dataTransfer?.setData('text/plain', item.id);
  if (event.dataTransfer) event.dataTransfer.effectAllowed = 'move';
}

function clearOrderDrag() {
  draggedItem.value = null;
  hoveredItem.value = null;
}

function sameOrderList(item: OrderItem, other: OrderItem) {
  return item.kind === other.kind && item.typeId === other.typeId;
}

function orderTarget(target: OrderItem) {
  const dragging = draggedItem.value;
  const hover = hoveredItem.value;
  const isHovered = hover && sameOrderList(hover, target) && hover.id === target.id;
  return {
    class: {
      'order-dragging': dragging && sameOrderList(dragging, target) && dragging.id === target.id,
      'order-before': isHovered && !hover.after,
      'order-after': isHovered && hover.after,
    },
    onDragover: (event: DragEvent) => {
      if (!dragging || !sameOrderList(dragging, target)) return;
      event.stopPropagation();
      if (dragging.id === target.id) {
        hoveredItem.value = null;
        return;
      }
      event.preventDefault();
      if (event.dataTransfer) event.dataTransfer.dropEffect = 'move';
      hoveredItem.value = { ...target, after: dropAfter(event) };
    },
    onDragleave: (event: DragEvent) => {
      if (!isHovered || (event.relatedTarget instanceof Node && (event.currentTarget as HTMLElement).contains(event.relatedTarget))) return;
      hoveredItem.value = null;
    },
    onDrop: (event: DragEvent) => {
      if (!dragging || !sameOrderList(dragging, target)) return;
      event.stopPropagation();
      event.preventDefault();
      clearOrderDrag();
      if (dragging.id === target.id) return;
      const ids = orderIds(dragging);
      const oldIndex = ids.indexOf(dragging.id);
      if (oldIndex < 0) return;
      ids.splice(oldIndex, 1);
      const anchor = ids.indexOf(target.id);
      if (anchor < 0) return;
      const insertionIndex = anchor + (dropAfter(event) ? 1 : 0);
      if (insertionIndex === oldIndex) return;
      ids.splice(insertionIndex, 0, dragging.id);
      void saveOrder(dragging, ids);
    },
  };
}

function dropAfter(event: DragEvent) {
  const bounds = (event.currentTarget as HTMLElement).getBoundingClientRect();
  return event.clientY >= bounds.top + bounds.height / 2;
}

function transitionKey(transition: { fromStatusId: string; toStatusId: string }) {
  return `${transition.fromStatusId}:${transition.toStatusId}`;
}

function setDictionaryEditCategory(category: string) {
  if (dictionaryEdit.value) dictionaryEdit.value.category = category;
}

function clearBoardColHover(colId: string) {
  if (boardColHoverId.value === colId) boardColHoverId.value = null;
}

function statusName(id: string) {
  return project.value?.statuses.find((status) => status.id === id)?.name || id;
}

async function saveProjectGeneral() {
  if (!project.value || !canAdmin.value) return;
  const cleanName = projectForm.name.trim();
  const cleanSlug = projectForm.slug.trim();
  if (!cleanName) {
    projectForm.name = project.value.name;
    return;
  }
  if (
    cleanName === project.value.name &&
    (cleanSlug || project.value.slug) === project.value.slug &&
    projectForm.description === project.value.description &&
    projectForm.isPrivate === project.value.isPrivate
  ) {
    return;
  }
  const res = await mutate<{ slug?: string }>(
    `/api/ui/projects/${project.value.id}`,
    'PATCH',
    {
      name: cleanName,
      slug: cleanSlug || undefined,
      description: projectForm.description,
      isPrivate: projectForm.isPrivate,
    },
    locale.value === 'en' ? 'Project updated' : 'Проект обновлён'
  );
  if (res.ok && res.data?.slug && res.data.slug !== route.params.projectSlug) {
    router.replace(projectPath(project.value.id, 'settings'));
  }
}

async function deleteProject() {
  if (!project.value) return;
  const msg =
    locale.value === 'en'
      ? `Delete project ${project.value.key} "${project.value.name}" with all issues, boards, and canvases?`
      : `Удалить проект ${project.value.key} «${project.value.name}» вместе со всеми задачами, досками и холстами?`;
  if (!(await confirmDialog(msg))) return;
  const res = await mutate(
    `/api/ui/projects/${project.value.id}`,
    'DELETE',
    undefined,
    locale.value === 'en' ? 'Project deleted' : 'Проект удалён'
  );
  if (res.ok) router.push('/settings?tab=workspace');
}

async function deleteField(fieldId: string, name: string) {
  if (!project.value) return;
  if (!(await confirmDialog(`Удалить пользовательское поле «${name}»?`))) return;
  await mutate(`/api/ui/projects/${project.value.id}/fields/${fieldId}`, 'DELETE', undefined, 'Поле удалено');
}

async function deleteStatus(statusId: string, name: string) {
  if (!project.value) return;
  if (!(await confirmDialog(`Удалить статус «${name}»?`))) return;
  await mutate(`/api/ui/projects/${project.value.id}/statuses/${statusId}`, 'DELETE', undefined, 'Статус удалён');
}

async function deletePriority(priorityId: string, name: string) {
  if (!project.value) return;
  if (!(await confirmDialog(`Удалить приоритет «${name}»?`))) return;
  await mutate(`/api/ui/projects/${project.value.id}/priorities/${priorityId}`, 'DELETE', undefined, 'Приоритет удалён');
}

async function deleteType(typeId: string, name: string) {
  if (!project.value) return;
  if (!(await confirmDialog(`Удалить тип задач «${name}»?`))) return;
  const res = await mutate(`/api/ui/projects/${project.value.id}/types/${typeId}`, 'DELETE', undefined, 'Тип удалён');
  if (res.ok && selectedTypeId.value === typeId) {
    selectedTypeId.value = project.value.issueTypes.find((item) => item.id !== typeId)?.id || null;
  }
}

const wsMembers = computed(() => {
  if (!project.value) return [];
  const ws = state.value.allWorkspaces.find((w) => w.id === project.value!.workspaceId);
  return (ws?.members || [])
    .map((m) => ({
      user: state.value.users.find((u) => u.id === m.userId),
      wsRole: m.role,
    }))
    .filter((x) => x.user != null);
});

const fieldForm = reactive({
  name: '',
  type: 'string',
  description: '',
  required: false,
  applicableTypeIds: [] as string[],
  defaultValue: null as unknown,
  optionsRaw: '',
  sourceField: 'title',
  pattern: '^([A-Z0-9]+)-',
  groupIndex: 1,
  fallbackValue: '',
});

const editingFieldId = ref<string | null>(null);
const editFieldForm = reactive({
  name: '',
  type: 'string',
  description: '',
  required: false,
  applicableTypeIds: [] as string[],
  defaultValue: null as unknown,
  optionsRaw: '',
  sourceField: 'title',
  pattern: '',
  groupIndex: 1,
  fallbackValue: '',
});

const selectedTypeId = ref<string | null>(null);
const selectedIssueType = computed(() => {
  const list = project.value?.issueTypes || [];
  if (!list.length) return null;
  return list.find((item) => item.id === selectedTypeId.value) || list[0];
});
const STATUS_COLOR_PRESETS = ['#64748b', '#3b82f6', '#06b6d4', '#f59e0b', '#8b5cf6', '#10b981', '#ef4444', '#ec4899'];
const showAddFieldForm = ref(false);
const showAddStatusForm = ref(false);
const showAddPriorityForm = ref(false);
const showAddTypeForm = ref(false);
const projectUserOptions = computed(() => (store.state?.users || [])
  .filter((user) => project.value && getProjectRole(user.id, project.value.id) !== null)
  .map((user) => ({ value: user.id, label: user.name })));
const newFieldDefinition = computed(() => ({
  type: fieldForm.type,
  name: fieldForm.name,
  options: [...new Set(fieldForm.optionsRaw.split(',').map((option) => option.trim()).filter(Boolean))]
    .map((label) => ({ id: label, label, archived: false })),
}));
const editedFieldDefinition = computed(() => ({
  type: editFieldForm.type,
  name: editFieldForm.name,
  options: project.value?.customFields.find((field) => field.id === editingFieldId.value)?.options,
}));
watch(() => fieldForm.type, () => { fieldForm.defaultValue = null; });

const statusForm = reactive({ name: '', color: '#06b6d4', category: 'in_progress' });
const priorityNameDraft = ref('');
const prioritySaving = ref(false);
const dictionaryEdit = ref<{ kind: 'statuses' | 'priorities'; id: string; name: string; color?: string; category?: string } | null>(null);
const archiveDraft = ref<{ kind: 'statuses' | 'priorities' | 'types'; id: string; name: string; replacementId: string } | null>(null);
const workflowCategories = [
  { value: 'todo', label: 'К выполнению' }, { value: 'in_progress', label: 'В работе' }, { value: 'done', label: 'Готово' },
];
const archiveChoices = computed(() => {
  const draft = archiveDraft.value;
  if (!draft || !project.value) return [];
  const values = draft.kind === 'statuses' ? project.value.statuses : draft.kind === 'priorities' ? project.value.priorities : project.value.issueTypes;
  return [{ value: '', label: 'Без замены' }, ...values.filter((item) => item.id !== draft.id && !item.archived)
    .map((item) => ({ value: item.id, label: item.name }))];
});
const typeForm = reactive({ name: '', color: '#f59e0b', initialStatusId: '' });

// --- Link Types Editor (ULT-23) ---
const linkTypeFormOpen = ref(false);
const editingLinkTypeId = ref<string | null>(null);
const linkTypeSaving = ref(false);
const linkTypeForm = reactive({
  name: '',
  forwardLabel: '',
  inverseLabel: '',
  symmetric: false,
});

watch(
  () => project.value?.id,
  () => {
    selectedTypeId.value = project.value?.issueTypes[0]?.id || null;
    dictionaryEdit.value = null;
    archiveDraft.value = null;
    linkTypeFormOpen.value = false;
    editingLinkTypeId.value = null;
    showAddFieldForm.value = false;
    showAddStatusForm.value = false;
    showAddPriorityForm.value = false;
    showAddTypeForm.value = false;
  },
  { immediate: true }
);

function startCreateLinkType() {
  editingLinkTypeId.value = null;
  linkTypeForm.name = '';
  linkTypeForm.forwardLabel = '';
  linkTypeForm.inverseLabel = '';
  linkTypeForm.symmetric = false;
  linkTypeFormOpen.value = true;
}

function startEditLinkType(lt: { id: string; name: string; forwardLabel: string; inverseLabel: string; symmetric: boolean }) {
  editingLinkTypeId.value = lt.id;
  linkTypeForm.name = lt.name;
  linkTypeForm.forwardLabel = lt.forwardLabel;
  linkTypeForm.inverseLabel = lt.inverseLabel;
  linkTypeForm.symmetric = lt.symmetric;
  linkTypeFormOpen.value = true;
}

function cancelLinkTypeForm() {
  linkTypeFormOpen.value = false;
  editingLinkTypeId.value = null;
}

async function saveLinkType() {
  if (!project.value || !linkTypeForm.name.trim() || !linkTypeForm.forwardLabel.trim() || linkTypeSaving.value) return;
  if (!linkTypeForm.symmetric && !linkTypeForm.inverseLabel.trim()) return;
  linkTypeSaving.value = true;
  try {
    const payload = {
      name: linkTypeForm.name.trim(),
      forwardLabel: linkTypeForm.forwardLabel.trim(),
      inverseLabel: linkTypeForm.symmetric ? linkTypeForm.forwardLabel.trim() : linkTypeForm.inverseLabel.trim(),
      symmetric: linkTypeForm.symmetric,
    };
    const isEdit = Boolean(editingLinkTypeId.value);
    const url = isEdit
      ? `/api/ui/projects/${project.value.id}/link-types/${editingLinkTypeId.value}`
      : `/api/ui/projects/${project.value.id}/link-types`;
    const res = await mutate(
      url,
      isEdit ? 'PATCH' : 'POST',
      payload,
      isEdit
        ? (locale.value === 'en' ? 'Link type updated' : 'Тип связи обновлён')
        : (locale.value === 'en' ? 'Link type added' : 'Тип связи добавлен')
    );
    if (res.ok) cancelLinkTypeForm();
  } finally {
    linkTypeSaving.value = false;
  }
}

async function toggleArchiveLinkType(linkTypeId: string) {
  if (!project.value) return;
  await mutate(`/api/ui/projects/${project.value.id}/link-types/${linkTypeId}/archive`, 'POST');
}

async function deleteLinkType(linkTypeId: string, name: string) {
  if (!project.value) return;
  const msg = locale.value === 'en' ? `Delete link type "${name}"?` : `Удалить тип связи «${name}»?`;
  if (!(await confirmDialog(msg))) return;
  await mutate(`/api/ui/projects/${project.value.id}/link-types/${linkTypeId}`, 'DELETE', undefined, locale.value === 'en' ? 'Link type deleted' : 'Тип связи удалён');
}

function statusUsageCount(statusId: string) {
  return projectIssues.value.filter((i) => i.statusId === statusId).length;
}
function priorityUsageCount(priorityId: string) {
  return projectIssues.value.filter((i) => i.priorityId === priorityId).length;
}
function typeUsageCount(typeId: string) {
  return projectIssues.value.filter((i) => i.typeId === typeId).length;
}
function linkTypeUsageCount(linkTypeId: string) {
  return state.value.links.filter((l) => l.linkTypeId === linkTypeId).length;
}
function categoryLabel(category: string) {
  return workflowCategories.find((c) => c.value === category)?.label || category;
}
const activeStatusSelectOptions = computed(() =>
  (project.value?.statuses || []).filter((s) => !s.archived).map((s) => ({ value: s.id, label: s.name }))
);

const fieldTypeOptions = computed(() => [
  { value: 'string', label: locale.value === 'en' ? 'String' : 'Строка' },
  { value: 'text', label: locale.value === 'en' ? 'Multiline text' : 'Многострочный текст' },
  { value: 'number', label: locale.value === 'en' ? 'Number' : 'Число' },
  { value: 'boolean', label: locale.value === 'en' ? 'Boolean (Yes/No)' : 'Логическое (Да/Нет)' },
  { value: 'date', label: locale.value === 'en' ? 'Date' : 'Дата' },
  { value: 'single_select', label: locale.value === 'en' ? 'Single select' : 'Список (одиночный)' },
  { value: 'multi_select', label: locale.value === 'en' ? 'Multi select' : 'Список (множественный)' },
  { value: 'user', label: locale.value === 'en' ? 'User' : 'Пользователь' },
  { value: 'url', label: 'URL' },
  { value: 'computed', label: locale.value === 'en' ? 'Auto / Dynamic (RegExp)' : 'Автовычисляемое (RegExp)' },
]);

const computedSourceOptions = computed(() => [
  { value: 'title', label: locale.value === 'en' ? 'Issue title' : 'Заголовок задачи' },
  { value: 'description', label: locale.value === 'en' ? 'Description' : 'Описание' },
  { value: 'key', label: locale.value === 'en' ? 'Issue key' : 'Ключ задачи' },
  { value: 'tags', label: locale.value === 'en' ? 'Tags' : 'Теги' },
]);

function computeRegexPreview(cfg: { sourceField: string; pattern: string; groupIndex: number; fallbackValue: string }) {
  const error = validateRegexPattern(cfg.pattern);
  if (error) return { error, buckets: [] as Array<{ value: string; count: number }>, unmatched: 0, total: projectIssues.value.length };
  const counts = new Map<string, number>();
  let unmatched = 0;
  const pseudoField = {
    type: 'computed',
    sourceField: cfg.sourceField,
    pattern: cfg.pattern,
    groupIndex: cfg.groupIndex,
    fallbackValue: cfg.fallbackValue,
  };
  for (const iss of projectIssues.value) {
    const val = evaluateComputedField(iss, pseudoField);
    if (val) counts.set(val, (counts.get(val) || 0) + 1);
    else unmatched++;
  }
  const buckets = Array.from(counts.entries())
    .map(([value, count]) => ({ value, count }))
    .sort((a, b) => b.count - a.count || a.value.localeCompare(b.value));
  return { error: null as string | null, buckets, unmatched, total: projectIssues.value.length };
}

const newFieldRegexPreview = computed(() =>
  fieldForm.type === 'computed' ? computeRegexPreview(fieldForm) : null
);

const editFieldRegexPreview = computed(() =>
  editFieldForm.type === 'computed' ? computeRegexPreview(editFieldForm) : null
);

function applyRegexPreset(target: { sourceField: string; pattern: string; groupIndex: number }, preset: (typeof COMPUTED_REGEX_PRESETS)[number]) {
  target.sourceField = preset.sourceField;
  target.pattern = preset.pattern;
  target.groupIndex = preset.groupIndex;
}

function startEditField(cf: CustomFieldDef) {
  optionArchiveDraft.value = null;
  editingFieldId.value = cf.id;
  editFieldForm.name = cf.name;
  editFieldForm.type = cf.type;
  editFieldForm.description = cf.description || '';
  editFieldForm.required = cf.required;
  editFieldForm.applicableTypeIds = [...cf.applicableTypeIds];
  editFieldForm.defaultValue = cf.defaultValue ?? null;
  editFieldForm.optionsRaw = cf.options.filter((o) => !o.archived).map((o) => o.label).join(', ');
  editFieldForm.sourceField = cf.sourceField || 'title';
  editFieldForm.pattern = cf.pattern || '^([A-Z0-9]+)-';
  editFieldForm.groupIndex = cf.groupIndex ?? 1;
  editFieldForm.fallbackValue = cf.fallbackValue || '';
}

const editedField = computed(() =>
  editingFieldId.value ? project.value?.customFields.find((f) => f.id === editingFieldId.value) || null : null
);

const optionArchiveDraft = ref<{ fieldId: string; optionId: string; label: string; replacementId: string } | null>(null);

const optionArchiveChoices = computed(() => {
  const draft = optionArchiveDraft.value;
  if (!draft || !editedField.value) return [];
  return [
    { value: '', label: locale.value === 'en' ? 'No replacement (keep in existing issues)' : 'Без замены (сохранить в существующих задачах)' },
    ...editedField.value.options
      .filter((o) => o.id !== draft.optionId && !o.archived)
      .map((o) => ({ value: o.id, label: o.label })),
  ];
});

function optionUsageCount(fieldId: string, optionId: string): number {
  if (!project.value) return 0;
  return state.value.issues.filter((iss) => {
    if (iss.projectId !== project.value!.id) return false;
    const val = iss.customFields[fieldId];
    return Array.isArray(val) ? val.includes(optionId) : val === optionId;
  }).length;
}

function syncEditFieldFromStore() {
  const f = editedField.value;
  if (!f) return;
  editFieldForm.optionsRaw = f.options.filter((o) => !o.archived).map((o) => o.label).join(', ');
  editFieldForm.defaultValue = f.defaultValue ?? null;
}

async function beginArchiveFieldOption(fieldId: string, opt: { id: string; label: string; archived: boolean }) {
  if (!project.value) return;
  if (opt.archived) {
    const res = await mutate(
      `/api/ui/projects/${project.value.id}/fields/${fieldId}/options/${opt.id}/archive`,
      'POST',
      undefined,
      locale.value === 'en' ? 'Option restored' : 'Вариант восстановлен'
    );
    if (res.ok) syncEditFieldFromStore();
  } else {
    optionArchiveDraft.value = { fieldId, optionId: opt.id, label: opt.label, replacementId: '' };
  }
}

async function confirmArchiveFieldOption() {
  const draft = optionArchiveDraft.value;
  if (!project.value || !draft) return;
  const res = await mutate(
    `/api/ui/projects/${project.value.id}/fields/${draft.fieldId}/options/${draft.optionId}/archive`,
    'POST',
    { replacementId: draft.replacementId || null },
    locale.value === 'en' ? 'Option archived' : 'Вариант перенесён в архив'
  );
  if (res.ok) {
    optionArchiveDraft.value = null;
    syncEditFieldFromStore();
  }
}

function cancelEditField() {
  editingFieldId.value = null;
  optionArchiveDraft.value = null;
}

function projectRoleOptions(isPrivate: boolean) {
  return [
    { value: '', label: isPrivate ? 'Нет доступа (закрыт)' : 'По умолчанию (из пространства)' },
    { value: 'project_admin', label: 'Администратор проекта' },
    { value: 'member', label: 'Участник' },
    { value: 'viewer', label: 'Наблюдатель' },
  ];
}

async function addField() {
  if (!project.value || !fieldForm.name.trim()) return;
  const res = await mutate(
    `/api/ui/projects/${project.value.id}/fields`,
    'POST',
    { ...fieldForm, defaultValue: fieldForm.type === 'computed' ? null : fieldForm.defaultValue },
    locale.value === 'en' ? 'Field added' : 'Поле добавлено'
  );
  if (res.ok) {
    showAddFieldForm.value = false;
    fieldForm.name = '';
    fieldForm.description = '';
    fieldForm.required = false;
    fieldForm.applicableTypeIds = [];
    fieldForm.defaultValue = null;
    fieldForm.optionsRaw = '';
    fieldForm.fallbackValue = '';
  }
}

async function saveEditField() {
  if (!project.value || !editingFieldId.value || !editFieldForm.name.trim()) return;
  const res = await mutate(
    `/api/ui/projects/${project.value.id}/fields/${editingFieldId.value}`,
    'PATCH',
    {
      name: editFieldForm.name.trim(),
      description: editFieldForm.description,
      required: editFieldForm.required,
      applicableTypeIds: editFieldForm.applicableTypeIds,
      defaultValue: editFieldForm.type === 'computed' ? null : editFieldForm.defaultValue,
      optionsRaw: editFieldForm.type === 'single_select' || editFieldForm.type === 'multi_select' ? editFieldForm.optionsRaw : undefined,
      sourceField: editFieldForm.type === 'computed' ? editFieldForm.sourceField : undefined,
      pattern: editFieldForm.type === 'computed' ? editFieldForm.pattern : undefined,
      groupIndex: editFieldForm.type === 'computed' ? editFieldForm.groupIndex : undefined,
      fallbackValue: editFieldForm.type === 'computed' ? editFieldForm.fallbackValue : undefined,
    },
    locale.value === 'en' ? 'Field updated' : 'Поле обновлено'
  );
  if (res.ok) editingFieldId.value = null;
}

async function toggleArchiveField(fieldId: string) {
  if (!project.value) return;
  await mutate(`/api/ui/projects/${project.value.id}/fields/${fieldId}/archive`, 'POST');
}

async function addStatus() {
  if (!project.value || !statusForm.name.trim()) return;
  const res = await mutate(`/api/ui/projects/${project.value.id}/statuses`, 'POST', { ...statusForm }, 'Статус добавлен');
  if (res.ok) {
    statusForm.name = '';
    showAddStatusForm.value = false;
  }
}

async function addPriority() {
  const projectId = project.value?.id;
  const name = priorityNameDraft.value.trim();
  if (!projectId || !name || prioritySaving.value) return;
  prioritySaving.value = true;
  try {
    const result = await mutate(`/api/ui/projects/${projectId}/priorities`, 'POST', { name });
    if (result.ok && project.value?.id === projectId) {
      priorityNameDraft.value = '';
      showAddPriorityForm.value = false;
    }
  } finally {
    prioritySaving.value = false;
  }
}

async function saveDictionary(closeAfter = false) {
  const draft = dictionaryEdit.value;
  if (!project.value || !draft || !draft.name.trim()) return;
  const { kind, id, ...body } = draft;
  const res = await mutate(`/api/ui/projects/${project.value.id}/${kind}/${id}`, 'PATCH', {
    ...body,
    name: draft.name.trim(),
  });
  if (res.ok && closeAfter) dictionaryEdit.value = null;
}

async function beginArchive(kind: 'statuses' | 'priorities' | 'types', item: { id: string; name: string; archived: boolean }) {
  if (!project.value) return;
  if (item.archived) await mutate(`/api/ui/projects/${project.value.id}/${kind}/${item.id}/archive`, 'POST');
  else archiveDraft.value = { kind, id: item.id, name: item.name, replacementId: '' };
}

async function confirmArchive() {
  const draft = archiveDraft.value;
  if (!project.value || !draft) return;
  if ((await mutate(`/api/ui/projects/${project.value.id}/${draft.kind}/${draft.id}/archive`, 'POST', { replacementId: draft.replacementId || null })).ok) archiveDraft.value = null;
}

async function addType() {
  if (!project.value || !typeForm.name.trim()) return;
  const res = await mutate<{ id?: string }>(
    `/api/ui/projects/${project.value.id}/types`,
    'POST',
    {
      name: typeForm.name.trim(),
      color: typeForm.color,
      initialStatusId: typeForm.initialStatusId || undefined,
    },
    'Тип задач добавлен'
  );
  if (res.ok) {
    typeForm.name = '';
    typeForm.initialStatusId = '';
    showAddTypeForm.value = false;
    if (res.data?.id) selectedTypeId.value = res.data.id;
  }
}

async function togglePrivacy(isPrivate: boolean) {
  if (!project.value) return;
  await mutate(`/api/ui/projects/${project.value.id}/privacy`, 'PATCH', { isPrivate }, 'Видимость обновлена');
}

async function setMemberRole(userId: string, role: string) {
  if (!project.value) return;
  await mutate(`/api/ui/projects/${project.value.id}/members/${userId}`, 'PUT', { role }, 'Права обновлены');
}
</script>

<template>
  <section v-if="project" class="settings-page">
    <header class="view-topbar">
      <div class="topbar-left">
        <Settings :size="14" style="color:var(--text-secondary)" />
        <span class="mono" style="color:var(--text-muted);font-weight:600">{{ project.key }}</span>
        <span class="view-title">{{ project.name }}</span>
        <Lock v-if="project.isPrivate" :size="12" style="color:var(--warning-text)" />
        <span class="v-sep"></span>
        <div class="tab-strip">
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'general' }" @click="activeTab = 'general'">
            {{ t('projSettings.tabGeneral') }}
          </button>
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'fields' }" @click="activeTab = 'fields'">
            {{ t('projSettings.tabFields') }}
          </button>
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'workflow' }" @click="activeTab = 'workflow'">
            {{ t('projSettings.tabWorkflow') }}
          </button>
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'boards' }" @click="activeTab = 'boards'">
            {{ t('nav.boards') }}
          </button>
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'canvases' }" @click="activeTab = 'canvases'">
            {{ t('nav.canvas') }}
          </button>
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'templates' }" @click="activeTab = 'templates'">
            {{ locale === 'en' ? 'Templates' : 'Шаблоны' }}
          </button>
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'access' }" @click="activeTab = 'access'">
            {{ t('projSettings.tabAccess') }}
          </button>
        </div>
      </div>
    </header>

    <div class="settings-scroll">
      <!-- General -->
      <template v-if="activeTab === 'general'">
        <section class="flat-section">
          <div class="sec-head-line"><span class="sec-label">{{ locale === 'en' ? 'Project settings' : 'Параметры проекта' }}</span></div>
          <form style="max-width:560px;display:flex;flex-direction:column;gap:10px" @submit.prevent="saveProjectGeneral">
            <div class="field-group">
              <label class="field-label">{{ t('common.key') }}</label>
              <input class="input mono" :value="project.key" disabled />
            </div>
            <div class="field-group">
              <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
              <input v-model="projectForm.name" class="input" required :disabled="!canAdmin" @blur="saveProjectGeneral" />
            </div>
            <div class="field-group">
              <label class="field-label">{{ t('common.slug') }}</label>
              <input v-model="projectForm.slug" class="input mono" :disabled="!canAdmin" placeholder="project-slug" @blur="saveProjectGeneral" />
            </div>
            <div class="field-group">
              <label class="field-label">{{ t('common.description') }}</label>
              <textarea v-model="projectForm.description" class="textarea" rows="3" :disabled="!canAdmin" @blur="saveProjectGeneral"></textarea>
            </div>
            <label style="display:flex;align-items:center;gap:6px;font-size:12.5px">
              <input v-model="projectForm.isPrivate" type="checkbox" :disabled="!canAdmin" @change="saveProjectGeneral" />
              <span>{{ t('nav.privateProject') }}</span>
            </label>
            <div v-if="canAdmin" style="display:flex;align-items:center;gap:8px;margin-top:4px">
              <button type="button" class="btn btn-danger btn-sm" @click="deleteProject">
                <Trash2 :size="12" />
                <span>{{ t('projSettings.deleteProject') }}</span>
              </button>
            </div>
          </form>
        </section>
        <section class="flat-section">
          <div class="sec-head-line"><span class="sec-label">{{ locale === 'en' ? 'Default values for new issues' : 'Значения по умолчанию для новых задач' }}</span></div>
          <div class="form-grid">
            <label class="field-group">
              <span class="field-label">{{ t('common.type') }}</span>
              <ComboBox v-model="defaultsForm.typeId" :options="defaultTypeOptions" size="md" :disabled="!canAdmin" @change="saveIssueDefaults" />
            </label>
            <label class="field-group">
              <span class="field-label">{{ t('common.priority') }}</span>
              <ComboBox v-model="defaultsForm.priorityId" :options="defaultPriorityOptions" size="md" :disabled="!canAdmin" @change="saveIssueDefaults" />
            </label>
          </div>
        </section>
        <section v-if="state.canAdminWorkspace" class="flat-section">
          <div class="sec-head-line">
            <span class="sec-label">{{ locale === 'en' ? 'Save project configuration as template' : 'Сохранить настройки проекта как шаблон' }}</span>
          </div>
          <form style="max-width:560px;display:flex;flex-direction:column;gap:8px" @submit.prevent="saveAsProjectTemplate">
            <div class="field-group">
              <label class="field-label">{{ locale === 'en' ? 'Template name' : 'Название шаблона' }} <span class="field-required">*</span></label>
              <input v-model="saveAsTplForm.name" class="input input-sm" required :placeholder="locale === 'en' ? 'e.g. Mobile App Template' : 'Например, Шаблон мобильного проекта'" />
            </div>
            <div class="field-group">
              <label class="field-label">{{ t('common.description') }}</label>
              <input v-model="saveAsTplForm.description" class="input input-sm" :placeholder="locale === 'en' ? 'Short description of included fields and workflow' : 'Краткое описание полей, справочников и workflow'" />
            </div>
            <div>
              <button type="submit" class="btn btn-sm" :disabled="saveAsTplBusy || !saveAsTplForm.name.trim()">
                {{ locale === 'en' ? 'Save as template' : 'Сохранить как шаблон' }}
              </button>
            </div>
          </form>
        </section>
      </template>

      <!-- Fields -->
      <template v-else-if="activeTab === 'fields'">
        <section class="flat-section">
          <div class="sec-head-line">
            <span class="sec-label">{{ locale === 'en' ? 'Custom & automatic fields' : 'Пользовательские и автовычисляемые поля' }} ({{ project.customFields.length }})</span>
            <button
              v-if="canAdmin"
              type="button"
              class="btn btn-sm"
              :class="{ 'btn-primary': !showAddFieldForm }"
              @click="showAddFieldForm = !showAddFieldForm"
            >
              <Plus v-if="!showAddFieldForm" :size="12" />
              <X v-else :size="12" />
              <span>{{ showAddFieldForm ? t('common.close') : (locale === 'en' ? 'Add field' : 'Добавить поле') }}</span>
            </button>
          </div>

          <form
            v-if="canAdmin && showAddFieldForm"
            class="settings-inline-card"
            style="display:flex;flex-direction:column;gap:10px;margin-bottom:14px"
            @submit.prevent="addField"
          >
            <div class="sec-head-line" style="margin-bottom:2px">
              <span class="sec-label">{{ locale === 'en' ? 'New field' : 'Новое поле' }}</span>
            </div>
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input v-model="fieldForm.name" class="input" required :placeholder="fieldForm.type === 'computed' ? (locale === 'en' ? 'e.g. Module / Prefix' : 'Например: Модуль / Префикс') : (locale === 'en' ? 'e.g. Release version' : 'Например: Версия релиза')" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('common.type') }}</label>
                <ComboBox v-model="fieldForm.type" :options="fieldTypeOptions" size="md" />
              </div>
              <div v-if="fieldForm.type === 'single_select' || fieldForm.type === 'multi_select'" class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Options (comma-separated)' : 'Варианты (для списка, через запятую)' }}</label>
                <input v-model="fieldForm.optionsRaw" class="input" placeholder="v1.0, v1.1, v2.0" />
              </div>
              <div v-else class="field-group">
                <label class="field-label">{{ t('common.description') }}</label>
                <input v-model="fieldForm.description" class="input" :placeholder="t('common.description')" />
              </div>
            </div>

            <FieldDefinitionOptions :field="newFieldDefinition" :types="project.issueTypes" :users="projectUserOptions"
              v-model:applicable-types="fieldForm.applicableTypeIds" v-model:required="fieldForm.required" v-model:default-value="fieldForm.defaultValue" />
            <template v-if="fieldForm.type === 'computed'">
              <div class="form-grid">
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Source field' : 'Поле-источник' }}</label>
                  <ComboBox v-model="fieldForm.sourceField" :options="computedSourceOptions" size="md" />
                </div>
                <div class="field-group">
                  <label class="field-label">RegExp <span class="field-required">*</span></label>
                  <input v-model="fieldForm.pattern" class="input mono" required placeholder="^([A-Z0-9]+)-" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Capture group index (0 = whole match)' : 'Группа захвата (0 = всё, 1 = первая (...))' }}</label>
                  <input v-model.number="fieldForm.groupIndex" type="number" min="0" max="9" class="input mono" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Fallback value (optional)' : 'Значение по умолчанию (если не совпало)' }}</label>
                  <input v-model="fieldForm.fallbackValue" class="input" :placeholder="locale === 'en' ? 'Empty = Unset' : 'Пусто = Не задано'" />
                </div>
              </div>

              <div class="regex-presets-row">
                <span style="font-size:11px;color:var(--text-muted)">{{ locale === 'en' ? 'Presets:' : 'Примеры:' }}</span>
                <button
                  v-for="preset in COMPUTED_REGEX_PRESETS"
                  :key="preset.pattern"
                  type="button"
                  class="btn btn-sm"
                  @click="applyRegexPreset(fieldForm, preset)"
                >
                  {{ locale === 'en' ? preset.labelEn : preset.labelRu }}
                </button>
              </div>

              <div v-if="newFieldRegexPreview" class="regex-preview-box">
                <div v-if="newFieldRegexPreview.error" class="badge badge-danger">
                  RegExp: {{ newFieldRegexPreview.error }}
                </div>
                <template v-else>
                  <div style="font-size:11.5px;color:var(--text-secondary);margin-bottom:6px">
                    {{ locale === 'en' ? 'Live preview on project issues' : 'Предпросмотр по задачам проекта' }}
                    ({{ newFieldRegexPreview.buckets.length }} {{ locale === 'en' ? 'values' : 'значений' }},
                    {{ newFieldRegexPreview.unmatched }} {{ locale === 'en' ? 'unmatched' : 'без совпадения' }}):
                  </div>
                  <div class="regex-preview-chips">
                    <span v-for="b in newFieldRegexPreview.buckets.slice(0, 24)" :key="b.value" class="badge badge-accent mono">
                      {{ b.value }} · {{ b.count }}
                    </span>
                    <span v-if="newFieldRegexPreview.buckets.length === 0" style="font-size:12px;color:var(--text-muted)">
                      {{ locale === 'en' ? 'No matches in current issues' : 'Совпадений в текущих задачах нет' }}
                    </span>
                  </div>
                </template>
              </div>
            </template>

            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="showAddFieldForm = false">{{ t('common.cancel') }}</button>
              <button
                type="submit"
                class="btn btn-primary btn-sm"
                :disabled="fieldForm.type === 'computed' && Boolean(newFieldRegexPreview?.error)"
              >
                {{ t('common.create') }}
              </button>
            </div>
          </form>

          <table v-if="project.customFields.length" class="data-table">
            <thead>
              <tr>
                <th v-if="canAdmin" style="width:34px"></th>
                <th>{{ t('common.name') }}</th>
                <th style="width:220px">{{ t('common.type') }}</th>
                <th style="width:110px">{{ t('common.status') }}</th>
                <th v-if="canAdmin" style="width:175px"></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="cf in project.customFields" :key="cf.id" v-bind="orderTarget({ kind: 'FIELDS', id: cf.id })">
                <td v-if="canAdmin" style="width:34px">
                  <OrderHandle :label="cf.name" :busy="orderBusy"
                    @start="(event) => startOrderDrag({ kind: 'FIELDS', id: cf.id }, event)" @end="clearOrderDrag"
                    @move="(direction) => moveItem({ kind: 'FIELDS', id: cf.id }, direction)" />
                </td>
                <td>
                  <div style="font-weight:500">{{ cf.name }}</div>
                  <div v-if="cf.description" style="font-size:11.5px;color:var(--text-muted)">{{ cf.description }}</div>
                  <div v-if="cf.type === 'computed' && cf.pattern" class="mono" style="font-size:11px;color:var(--accent-text);margin-top:2px">
                    {{ cf.sourceField || 'title' }} / {{ cf.pattern }} / #{{ cf.groupIndex ?? 1 }}
                  </div>
                </td>
                <td class="mono">
                  <span v-if="cf.type === 'computed'" class="badge badge-accent">
                    <Sparkles :size="10" />
                    <span>RegExp</span>
                  </span>
                  <span v-else>{{ cf.type }}</span>
                </td>
                <td>
                  <span class="badge" :class="cf.archived ? 'badge-warning' : 'badge-success'">
                    {{ cf.archived ? (locale === 'en' ? 'Archived' : 'В архиве') : (locale === 'en' ? 'Active' : 'Активно') }}
                  </span>
                </td>
                <td v-if="canAdmin">
                  <div style="display:flex;align-items:center;gap:4px;justify-content:flex-end">
                    <button
                      type="button"
                      class="btn btn-sm"
                      style="padding:0 6px"
                      :class="{ 'btn-primary': editingFieldId === cf.id }"
                      :title="t('common.edit')"
                      @click="editingFieldId === cf.id ? cancelEditField() : startEditField(cf)"
                    >
                      <Pencil :size="12" />
                    </button>
                    <button type="button" class="btn btn-sm" @click="toggleArchiveField(cf.id)">
                      {{ cf.archived ? (locale === 'en' ? 'Restore' : 'Вернуть') : (locale === 'en' ? 'Archive' : 'В архив') }}
                    </button>
                    <button type="button" class="btn btn-danger btn-sm" style="padding:0 6px" :title="t('common.delete')" @click="deleteField(cf.id, cf.name)">
                      <Trash2 :size="12" />
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
          <div v-else class="empty-state" style="padding:18px 0">
            {{ locale === 'en' ? 'No custom fields configured yet' : 'Пользовательские поля ещё не добавлены' }}
          </div>
        </section>

        <!-- Edit Custom Field Panel -->
        <section v-if="canAdmin && editingFieldId" class="flat-section" style="background:var(--bg-sidebar)">
          <div class="sec-head-line">
            <span class="sec-label">{{ locale === 'en' ? 'Edit field' : 'Редактирование поля' }}: {{ editFieldForm.name }}</span>
            <button type="button" class="btn btn-ghost btn-sm" @click="cancelEditField"><X :size="12" /></button>
          </div>
          <form style="display:flex;flex-direction:column;gap:10px" @submit.prevent="saveEditField">
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input v-model="editFieldForm.name" class="input" required />
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('common.description') }}</label>
                <input v-model="editFieldForm.description" class="input" />
              </div>
              <div v-if="editFieldForm.type === 'single_select' || editFieldForm.type === 'multi_select'" class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Options (comma-separated)' : 'Варианты (через запятую)' }}</label>
                <input v-model="editFieldForm.optionsRaw" class="input" />
              </div>
            </div>

            <FieldDefinitionOptions :field="editedFieldDefinition" :types="project.issueTypes" :users="projectUserOptions"
              v-model:applicable-types="editFieldForm.applicableTypeIds" v-model:required="editFieldForm.required" v-model:default-value="editFieldForm.defaultValue" />

            <!-- Per-option archiving with replacement (ULT-20) -->
            <div v-if="editedField && (editedField.type === 'single_select' || editedField.type === 'multi_select') && editedField.options.length" class="rule-col-card">
              <div class="sec-head-line" style="margin-bottom:4px">
                <span class="sec-label">{{ locale === 'en' ? 'List options & archiving' : 'Варианты списка и архивирование' }}</span>
              </div>
              <div v-if="optionArchiveDraft && optionArchiveDraft.fieldId === editedField.id" class="field-group" style="padding:8px;border:1px solid var(--border-strong);border-radius:var(--radius-sm);background:var(--bg-sidebar)">
                <label class="field-label">
                  {{ locale === 'en' ? 'Archive option' : 'Архивировать вариант' }} «{{ optionArchiveDraft.label }}»
                </label>
                <ComboBox v-model="optionArchiveDraft.replacementId" :options="optionArchiveChoices" size="sm" />
                <div class="form-actions" style="margin-top:6px">
                  <button type="button" class="btn btn-sm" @click="optionArchiveDraft = null">
                    {{ t('common.cancel') }}
                  </button>
                  <button type="button" class="btn btn-primary btn-sm" @click="confirmArchiveFieldOption">
                    {{ locale === 'en' ? 'Archive' : 'В архив' }}
                  </button>
                </div>
              </div>
              <table class="data-table">
                <tbody>
                  <tr v-for="opt in editedField.options" :key="opt.id">
                    <td style="font-weight:500">{{ opt.label }}</td>
                    <td style="width:130px">
                      <span class="badge mono">{{ locale === 'en' ? `Issues: ${optionUsageCount(editedField.id, opt.id)}` : `Задач: ${optionUsageCount(editedField.id, opt.id)}` }}</span>
                    </td>
                    <td style="width:105px">
                      <span class="badge" :class="opt.archived ? 'badge-warning' : 'badge-success'">
                        {{ opt.archived ? (locale === 'en' ? 'Archived' : 'В архиве') : (locale === 'en' ? 'Active' : 'Активен') }}
                      </span>
                    </td>
                    <td style="width:110px;text-align:right">
                      <button type="button" class="btn btn-sm" @click="beginArchiveFieldOption(editedField.id, opt)">
                        {{ opt.archived ? (locale === 'en' ? 'Restore' : 'Вернуть') : (locale === 'en' ? 'Archive' : 'В архив') }}
                      </button>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <template v-if="editFieldForm.type === 'computed'">
              <div class="form-grid">
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Source field' : 'Поле-источник' }}</label>
                  <ComboBox v-model="editFieldForm.sourceField" :options="computedSourceOptions" size="md" />
                </div>
                <div class="field-group">
                  <label class="field-label">RegExp <span class="field-required">*</span></label>
                  <input v-model="editFieldForm.pattern" class="input mono" required placeholder="^([A-Z0-9]+)-" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Capture group index (0 = whole match)' : 'Группа захвата (0 = всё, 1 = первая (...))' }}</label>
                  <input v-model.number="editFieldForm.groupIndex" type="number" min="0" max="9" class="input mono" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Fallback value (optional)' : 'Значение по умолчанию (если не совпало)' }}</label>
                  <input v-model="editFieldForm.fallbackValue" class="input" :placeholder="locale === 'en' ? 'Empty = Unset' : 'Пусто = Не задано'" />
                </div>
              </div>

              <div class="regex-presets-row">
                <span style="font-size:11px;color:var(--text-muted)">{{ locale === 'en' ? 'Presets:' : 'Примеры:' }}</span>
                <button
                  v-for="preset in COMPUTED_REGEX_PRESETS"
                  :key="preset.pattern"
                  type="button"
                  class="btn btn-sm"
                  @click="applyRegexPreset(editFieldForm, preset)"
                >
                  {{ locale === 'en' ? preset.labelEn : preset.labelRu }}
                </button>
              </div>

              <div v-if="editFieldRegexPreview" class="regex-preview-box">
                <div v-if="editFieldRegexPreview.error" class="badge badge-danger">
                  RegExp: {{ editFieldRegexPreview.error }}
                </div>
                <template v-else>
                  <div style="font-size:11.5px;color:var(--text-secondary);margin-bottom:6px">
                    {{ locale === 'en' ? 'Live preview on project issues' : 'Предпросмотр по задачам проекта' }}
                    ({{ editFieldRegexPreview.buckets.length }} {{ locale === 'en' ? 'values' : 'значений' }},
                    {{ editFieldRegexPreview.unmatched }} {{ locale === 'en' ? 'unmatched' : 'без совпадения' }}):
                  </div>
                  <div class="regex-preview-chips">
                    <span v-for="b in editFieldRegexPreview.buckets.slice(0, 24)" :key="b.value" class="badge badge-accent mono">
                      {{ b.value }} · {{ b.count }}
                    </span>
                    <span v-if="editFieldRegexPreview.buckets.length === 0" style="font-size:12px;color:var(--text-muted)">
                      {{ locale === 'en' ? 'No matches in current issues' : 'Совпадений в текущих задачах нет' }}
                    </span>
                  </div>
                </template>
              </div>
            </template>

            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="cancelEditField">{{ t('common.cancel') }}</button>
              <button
                type="submit"
                class="btn btn-primary btn-sm"
                :disabled="editFieldForm.type === 'computed' && Boolean(editFieldRegexPreview?.error)"
              >
                {{ t('common.save') }}
              </button>
            </div>
          </form>
        </section>
      </template>

      <!-- Workflow & Dictionaries Redesign (ULT-56 + ULT-23) -->
      <template v-else-if="activeTab === 'workflow'">
        <div class="wf-subnav-bar">
          <div class="segmented">
            <button
              type="button"
              class="segmented-btn"
              :class="{ active: workflowSubTab === 'types' }"
              @click="workflowSubTab = 'types'"
            >
              <GitBranch :size="12" />
              <span>{{ locale === 'en' ? 'Issue types & transitions' : 'Типы задач и переходы' }} ({{ project.issueTypes.length }})</span>
            </button>
            <button
              type="button"
              class="segmented-btn"
              :class="{ active: workflowSubTab === 'statuses' }"
              @click="workflowSubTab = 'statuses'"
            >
              <Layers :size="12" />
              <span>{{ locale === 'en' ? 'Statuses' : 'Статусы' }} ({{ project.statuses.length }})</span>
            </button>
            <button
              type="button"
              class="segmented-btn"
              :class="{ active: workflowSubTab === 'priorities' }"
              @click="workflowSubTab = 'priorities'"
            >
              <Tag :size="12" />
              <span>{{ locale === 'en' ? 'Priorities' : 'Приоритеты' }} ({{ project.priorities.length }})</span>
            </button>
            <button
              type="button"
              class="segmented-btn"
              :class="{ active: workflowSubTab === 'link_types' }"
              @click="workflowSubTab = 'link_types'"
            >
              <Link2 :size="12" />
              <span>{{ locale === 'en' ? 'Link types' : 'Типы связей' }} ({{ project.linkTypes.length }})</span>
            </button>
          </div>
        </div>

        <!-- Archive Replacement Confirmation Banner -->
        <section v-if="archiveDraft" class="flat-section" style="background:var(--bg-sidebar)">
          <form class="wf-inline-card" @submit.prevent="confirmArchive">
            <div class="sec-head-line" style="margin-bottom:8px">
              <span class="sec-label">
                {{ locale === 'en' ? 'Archive' : 'Архивирование' }} «{{ archiveDraft.name }}»
              </span>
              <button type="button" class="btn btn-ghost btn-sm" @click="archiveDraft = null"><X :size="12" /></button>
            </div>
            <div style="display:flex;align-items:flex-end;gap:10px;flex-wrap:wrap">
              <div class="field-group" style="flex:1;min-width:240px;max-width:420px">
                <label class="field-label">
                  {{ locale === 'en' ? 'Replacement for defaults / transitions (optional)' : 'Замена для значений по умолчанию и переходов (опционально)' }}
                </label>
                <ComboBox v-model="archiveDraft.replacementId" :options="archiveChoices" size="sm" />
              </div>
              <button type="button" class="btn btn-sm" @click="archiveDraft = null">{{ t('common.cancel') }}</button>
              <button type="submit" class="btn btn-primary btn-sm">{{ locale === 'en' ? 'Archive' : 'Перенести в архив' }}</button>
            </div>
          </form>
        </section>

        <!-- SUB-TAB 1: ISSUE TYPES & GRAPH WORKFLOW EDITOR (ULT-56) -->
        <div v-if="workflowSubTab === 'types'" class="wf-master-detail">
          <aside class="wf-types-sidebar">
            <div class="sec-head-line">
              <span class="sec-label">{{ locale === 'en' ? 'Issue types' : 'Типы задач' }}</span>
              <button
                v-if="canAdmin"
                type="button"
                class="btn btn-sm"
                :class="{ 'btn-primary': !showAddTypeForm }"
                @click="showAddTypeForm = !showAddTypeForm"
              >
                <Plus v-if="!showAddTypeForm" :size="12" />
                <X v-else :size="12" />
                <span>{{ showAddTypeForm ? t('common.close') : (locale === 'en' ? 'Add' : 'Новый тип') }}</span>
              </button>
            </div>

            <form v-if="canAdmin && showAddTypeForm" class="settings-inline-card" style="margin-bottom:10px" @submit.prevent="addType">
              <div class="field-group" style="margin-bottom:8px">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input v-model="typeForm.name" class="input input-sm" :placeholder="locale === 'en' ? 'e.g. Epic, Incident...' : 'Например: Эпик, Инцидент...'" required maxlength="120" />
              </div>
              <div class="field-group" style="margin-bottom:8px">
                <label class="field-label">{{ locale === 'en' ? 'Initial status' : 'Начальный статус' }}</label>
                <ComboBox v-model="typeForm.initialStatusId" :options="activeStatusSelectOptions" :placeholder="locale === 'en' ? 'First active status' : 'Первый активный статус'" size="sm" />
              </div>
              <div class="field-group" style="margin-bottom:10px">
                <label class="field-label">{{ locale === 'en' ? 'Color' : 'Цвет' }}</label>
                <div class="wf-color-row">
                  <button
                    v-for="preset in STATUS_COLOR_PRESETS"
                    :key="preset"
                    type="button"
                    class="color-swatch"
                    :class="{ active: typeForm.color.toLowerCase() === preset }"
                    :style="{ background: preset }"
                    @click="typeForm.color = preset"
                  ></button>
                  <input v-model="typeForm.color" type="color" class="wf-color-picker" aria-label="Цвет типа" />
                </div>
              </div>
              <div class="form-actions">
                <button type="button" class="btn btn-sm" @click="showAddTypeForm = false">{{ t('common.cancel') }}</button>
                <button type="submit" class="btn btn-primary btn-sm">{{ t('common.create') }}</button>
              </div>
            </form>

            <div class="wf-type-list">
              <div
                v-for="it in project.issueTypes"
                :key="it.id"
                v-bind="orderTarget({ kind: 'TYPES', id: it.id })"
                class="wf-type-list-item"
                :class="{ active: selectedIssueType?.id === it.id, archived: it.archived }"
                @click="selectedTypeId = it.id"
              >
                <OrderHandle
                  v-if="canAdmin"
                  :label="it.name"
                  :busy="orderBusy"
                  @click.stop
                  @start="(event) => startOrderDrag({ kind: 'TYPES', id: it.id }, event)"
                  @end="clearOrderDrag"
                  @move="(direction) => moveItem({ kind: 'TYPES', id: it.id }, direction)"
                />
                <span class="status-dot" :style="{ background: it.color }"></span>
                <div class="wf-type-item-meta">
                  <div class="wf-type-item-name">{{ it.name }}</div>
                  <div class="wf-type-item-sub">
                    <span>{{ it.transitions.length }} {{ locale === 'en' ? 'transitions' : 'перех.' }}</span>
                    <span>·</span>
                    <span>{{ typeUsageCount(it.id) }} {{ locale === 'en' ? 'issues' : 'зад.' }}</span>
                    <span v-if="it.archived" class="badge badge-warning" style="padding:0 4px">{{ locale === 'en' ? 'Archived' : 'Архив' }}</span>
                  </div>
                </div>
              </div>
            </div>
          </aside>

          <div class="wf-type-detail">
            <template v-if="selectedIssueType">
              <div class="wf-detail-header">
                <div style="display:flex;align-items:center;gap:8px;min-width:0">
                  <span class="status-dot" style="width:10px;height:10px" :style="{ background: selectedIssueType.color }"></span>
                  <h3 class="wf-detail-title">{{ selectedIssueType.name }}</h3>
                  <span class="badge" :class="selectedIssueType.archived ? 'badge-warning' : 'badge-success'">
                    {{ selectedIssueType.archived ? (locale === 'en' ? 'Archived' : 'В архиве') : (locale === 'en' ? 'Active' : 'Активен') }}
                  </span>
                </div>
                <div v-if="canAdmin" style="display:flex;align-items:center;gap:6px">
                  <button type="button" class="btn btn-sm" @click="beginArchive('types', selectedIssueType)">
                    {{ selectedIssueType.archived ? (locale === 'en' ? 'Restore' : 'Вернуть из архива') : (locale === 'en' ? 'Archive' : 'В архив') }}
                  </button>
                  <button
                    type="button"
                    class="btn btn-danger btn-sm"
                    @click="deleteType(selectedIssueType.id, selectedIssueType.name)"
                  >
                    <Trash2 :size="12" />
                    <span>{{ t('common.delete') }}</span>
                  </button>
                </div>
              </div>

              <IssueTypeSettings
                :key="selectedIssueType.id"
                :project="project"
                :type="selectedIssueType"
                :can-admin="canAdmin"
              />
            </template>
            <div v-else class="empty-state">
              {{ locale === 'en' ? 'Select an issue type on the left' : 'Выберите тип задачи слева' }}
            </div>
          </div>
        </div>

        <!-- SUB-TAB 2: STATUSES (ULT-56) -->
        <section v-else-if="workflowSubTab === 'statuses'" class="flat-section">
          <div class="sec-head-line">
            <span class="sec-label">{{ locale === 'en' ? 'Project statuses' : 'Статусы задач проекта' }} ({{ project.statuses.length }})</span>
            <button
              v-if="canAdmin"
              type="button"
              class="btn btn-sm"
              :class="{ 'btn-primary': !showAddStatusForm }"
              @click="showAddStatusForm = !showAddStatusForm"
            >
              <Plus v-if="!showAddStatusForm" :size="12" />
              <X v-else :size="12" />
              <span>{{ showAddStatusForm ? t('common.close') : (locale === 'en' ? 'Add status' : 'Добавить статус') }}</span>
            </button>
          </div>

          <form v-if="canAdmin && showAddStatusForm" class="settings-inline-card" style="margin-bottom:14px" @submit.prevent="addStatus">
            <div class="sec-head-line" style="margin-bottom:8px">
              <span class="sec-label">{{ locale === 'en' ? 'New status' : 'Новый статус' }}</span>
            </div>
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input v-model="statusForm.name" class="input input-sm" :placeholder="locale === 'en' ? 'e.g. QA Testing' : 'Например: Тестирование'" required maxlength="120" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Category' : 'Категория' }}</label>
                <ComboBox v-model="statusForm.category" :options="workflowCategories" size="sm" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Color' : 'Цвет' }}</label>
                <div class="wf-color-row">
                  <button
                    v-for="preset in STATUS_COLOR_PRESETS"
                    :key="preset"
                    type="button"
                    class="color-swatch"
                    :class="{ active: statusForm.color.toLowerCase() === preset }"
                    :style="{ background: preset }"
                    @click="statusForm.color = preset"
                  ></button>
                  <input v-model="statusForm.color" type="color" class="wf-color-picker" aria-label="Цвет нового статуса" />
                </div>
              </div>
            </div>
            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="showAddStatusForm = false">{{ t('common.cancel') }}</button>
              <button type="submit" class="btn btn-primary btn-sm">{{ t('common.create') }}</button>
            </div>
          </form>

          <form
            v-if="canAdmin && dictionaryEdit && dictionaryEdit.kind === 'statuses'"
            class="settings-inline-card"
            style="margin-bottom:14px"
            @submit.prevent="saveDictionary(true)"
          >
            <div class="sec-head-line" style="margin-bottom:8px">
              <span class="sec-label">{{ locale === 'en' ? 'Edit status' : 'Редактирование статуса' }}</span>
              <button type="button" class="btn btn-ghost btn-sm" @click="saveDictionary(true)"><X :size="12" /></button>
            </div>
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input v-model="dictionaryEdit.name" class="input input-sm" required maxlength="120" @blur="saveDictionary(false)" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Category' : 'Категория' }}</label>
                <ComboBox
                  :model-value="dictionaryEdit.category || 'in_progress'"
                  :options="workflowCategories"
                  size="sm"
                  @change="(val) => { setDictionaryEditCategory(val); void saveDictionary(false); }"
                />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Color' : 'Цвет' }}</label>
                <div class="wf-color-row">
                  <button
                    v-for="preset in STATUS_COLOR_PRESETS"
                    :key="preset"
                    type="button"
                    class="color-swatch"
                    :class="{ active: (dictionaryEdit.color || '').toLowerCase() === preset }"
                    :style="{ background: preset }"
                    @click="dictionaryEdit.color = preset; void saveDictionary(false)"
                  ></button>
                  <input v-model="dictionaryEdit.color" type="color" class="wf-color-picker" aria-label="Цвет статуса" @change="saveDictionary(false)" />
                </div>
              </div>
            </div>
            <div style="display:flex;gap:8px;margin-top:10px">
              <button type="button" class="btn btn-sm" @click="saveDictionary(true)">{{ locale === 'en' ? 'Done' : 'Готово' }}</button>
            </div>
          </form>

          <table class="data-table">
            <thead>
              <tr>
                <th v-if="canAdmin" style="width:34px"></th>
                <th>{{ t('common.name') }}</th>
                <th style="width:150px">{{ locale === 'en' ? 'Category' : 'Категория' }}</th>
                <th style="width:110px">{{ locale === 'en' ? 'Issues' : 'Задачи' }}</th>
                <th style="width:115px">{{ t('common.status') }}</th>
                <th v-if="canAdmin" style="width:185px"></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="st in project.statuses" :key="st.id" v-bind="orderTarget({ kind: 'STATUSES', id: st.id })">
                <td v-if="canAdmin" style="width:34px">
                  <OrderHandle
                    :label="st.name"
                    :busy="orderBusy"
                    @start="(event) => startOrderDrag({ kind: 'STATUSES', id: st.id }, event)"
                    @end="clearOrderDrag"
                    @move="(direction) => moveItem({ kind: 'STATUSES', id: st.id }, direction)"
                  />
                </td>
                <td>
                  <div style="display:flex;align-items:center;gap:8px">
                    <span class="status-dot" style="width:9px;height:9px" :style="{ background: st.color }"></span>
                    <span style="font-weight:500">{{ st.name }}</span>
                  </div>
                </td>
                <td><span class="badge">{{ categoryLabel(st.category) }}</span></td>
                <td class="mono" style="color:var(--text-secondary)">{{ statusUsageCount(st.id) }}</td>
                <td>
                  <span class="badge" :class="st.archived ? 'badge-warning' : 'badge-success'">
                    {{ st.archived ? (locale === 'en' ? 'Archived' : 'В архиве') : (locale === 'en' ? 'Active' : 'Активен') }}
                  </span>
                </td>
                <td v-if="canAdmin">
                  <div style="display:flex;align-items:center;gap:4px;justify-content:flex-end">
                    <button
                      type="button"
                      class="btn btn-sm"
                      style="padding:0 7px"
                      :class="{ 'btn-primary': dictionaryEdit?.kind === 'statuses' && dictionaryEdit.id === st.id }"
                      :title="t('common.edit')"
                      @click="dictionaryEdit = { kind: 'statuses', id: st.id, name: st.name, color: st.color, category: st.category }"
                    >
                      <Pencil :size="12" />
                    </button>
                    <button type="button" class="btn btn-sm" @click="beginArchive('statuses', st)">
                      {{ st.archived ? (locale === 'en' ? 'Restore' : 'Вернуть') : (locale === 'en' ? 'Archive' : 'В архив') }}
                    </button>
                    <button
                      type="button"
                      class="btn btn-danger btn-sm"
                      style="padding:0 6px"
                      :title="t('common.delete')"
                      @click="deleteStatus(st.id, st.name)"
                    >
                      <Trash2 :size="12" />
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </section>

        <!-- SUB-TAB 3: PRIORITIES (ULT-56 + ULT-63) -->
        <section v-else-if="workflowSubTab === 'priorities'" class="flat-section">
          <div class="sec-head-line">
            <span class="sec-label">{{ locale === 'en' ? 'Project priorities' : 'Приоритеты задач проекта' }} ({{ project.priorities.length }})</span>
            <button
              v-if="canAdmin"
              type="button"
              class="btn btn-sm"
              :class="{ 'btn-primary': !showAddPriorityForm }"
              @click="showAddPriorityForm = !showAddPriorityForm"
            >
              <Plus v-if="!showAddPriorityForm" :size="12" />
              <X v-else :size="12" />
              <span>{{ showAddPriorityForm ? t('common.close') : (locale === 'en' ? 'Add priority' : 'Добавить приоритет') }}</span>
            </button>
          </div>

          <form
            v-if="canAdmin && showAddPriorityForm"
            class="settings-inline-card"
            style="margin-bottom:14px"
            @submit.prevent="addPriority"
          >
            <div class="sec-head-line" style="margin-bottom:8px">
              <span class="sec-label">{{ locale === 'en' ? 'New priority' : 'Новый приоритет' }}</span>
            </div>
            <div style="display:flex;gap:8px;align-items:center;max-width:480px;flex-wrap:wrap">
              <input
                v-model="priorityNameDraft"
                class="input input-sm"
                :placeholder="locale === 'en' ? 'New priority name...' : 'Название нового приоритета...'"
                :aria-label="locale === 'en' ? 'New priority name' : 'Название нового приоритета'"
                required
                maxlength="120"
                :disabled="prioritySaving"
                style="flex:1;min-width:200px"
              />
              <button type="button" class="btn btn-sm" @click="showAddPriorityForm = false">{{ t('common.cancel') }}</button>
              <button type="submit" class="btn btn-primary btn-sm" :disabled="prioritySaving || !priorityNameDraft.trim()">
                {{ t('common.create') }}
              </button>
            </div>
          </form>

          <form
            v-if="canAdmin && dictionaryEdit && dictionaryEdit.kind === 'priorities'"
            class="settings-inline-card"
            style="margin-bottom:14px"
            @submit.prevent="saveDictionary(true)"
          >
            <div class="sec-head-line" style="margin-bottom:8px">
              <span class="sec-label">{{ locale === 'en' ? 'Rename priority' : 'Переименовать приоритет' }}</span>
              <button type="button" class="btn btn-ghost btn-sm" @click="saveDictionary(true)"><X :size="12" /></button>
            </div>
            <div style="display:flex;gap:8px;align-items:center;max-width:480px">
              <input v-model="dictionaryEdit.name" class="input input-sm" required maxlength="120" style="flex:1" @blur="saveDictionary(false)" />
              <button type="button" class="btn btn-sm" @click="saveDictionary(true)">{{ locale === 'en' ? 'Done' : 'Готово' }}</button>
            </div>
          </form>

          <table class="data-table">
            <thead>
              <tr>
                <th v-if="canAdmin" style="width:34px"></th>
                <th>{{ t('common.name') }}</th>
                <th style="width:110px">{{ locale === 'en' ? 'Issues' : 'Задачи' }}</th>
                <th style="width:115px">{{ t('common.status') }}</th>
                <th v-if="canAdmin" style="width:185px"></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="priority in project.priorities" :key="priority.id" v-bind="orderTarget({ kind: 'PRIORITIES', id: priority.id })">
                <td v-if="canAdmin" style="width:34px">
                  <OrderHandle
                    :label="priority.name"
                    :busy="orderBusy"
                    @start="(event) => startOrderDrag({ kind: 'PRIORITIES', id: priority.id }, event)"
                    @end="clearOrderDrag"
                    @move="(direction) => moveItem({ kind: 'PRIORITIES', id: priority.id }, direction)"
                  />
                </td>
                <td style="font-weight:500">{{ priority.name }}</td>
                <td class="mono" style="color:var(--text-secondary)">{{ priorityUsageCount(priority.id) }}</td>
                <td>
                  <span class="badge" :class="priority.archived ? 'badge-warning' : 'badge-success'">
                    {{ priority.archived ? (locale === 'en' ? 'Archived' : 'В архиве') : (locale === 'en' ? 'Active' : 'Активен') }}
                  </span>
                </td>
                <td v-if="canAdmin">
                  <div style="display:flex;align-items:center;gap:4px;justify-content:flex-end">
                    <button
                      type="button"
                      class="btn btn-sm"
                      style="padding:0 7px"
                      :class="{ 'btn-primary': dictionaryEdit?.kind === 'priorities' && dictionaryEdit.id === priority.id }"
                      :title="locale === 'en' ? 'Rename priority' : 'Переименовать приоритет'"
                      @click="dictionaryEdit = { kind: 'priorities', id: priority.id, name: priority.name }"
                    >
                      <Pencil :size="12" />
                    </button>
                    <button type="button" class="btn btn-sm" @click="beginArchive('priorities', priority)">
                      {{ priority.archived ? (locale === 'en' ? 'Restore' : 'Вернуть') : (locale === 'en' ? 'Archive' : 'В архив') }}
                    </button>
                    <button
                      type="button"
                      class="btn btn-danger btn-sm"
                      style="padding:0 6px"
                      :title="t('common.delete')"
                      @click="deletePriority(priority.id, priority.name)"
                    >
                      <Trash2 :size="12" />
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </section>

        <!-- SUB-TAB 4: LINK TYPES EDITOR (ULT-23) -->
        <section v-else-if="workflowSubTab === 'link_types'" class="flat-section">
          <div class="sec-head-line">
            <span class="sec-label">{{ locale === 'en' ? 'Issue link types' : 'Типы связей между задачами' }} ({{ project.linkTypes.length }})</span>
            <button
              v-if="canAdmin"
              type="button"
              class="btn btn-sm"
              :class="{ 'btn-primary': !linkTypeFormOpen }"
              @click="linkTypeFormOpen ? cancelLinkTypeForm() : startCreateLinkType()"
            >
              <Plus v-if="!linkTypeFormOpen" :size="12" />
              <X v-else :size="12" />
              <span>{{ linkTypeFormOpen ? t('common.close') : (locale === 'en' ? 'Add link type' : 'Добавить тип связи') }}</span>
            </button>
          </div>

          <form v-if="canAdmin && linkTypeFormOpen" class="settings-inline-card" style="margin-bottom:14px" @submit.prevent="saveLinkType">
            <div class="sec-head-line" style="margin-bottom:8px">
              <span class="sec-label">
                {{ editingLinkTypeId ? (locale === 'en' ? 'Edit link type' : 'Редактирование типа связи') : (locale === 'en' ? 'New link type' : 'Новый тип связи') }}
              </span>
              <button type="button" class="btn btn-ghost btn-sm" @click="cancelLinkTypeForm"><X :size="12" /></button>
            </div>
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input
                  v-model="linkTypeForm.name"
                  class="input input-sm"
                  required
                  maxlength="120"
                  :placeholder="locale === 'en' ? 'e.g. Blocks, Duplicate, Relates' : 'Например: Блокировка, Дубликат'"
                />
              </div>
              <div class="field-group">
                <label class="field-label">
                  {{ linkTypeForm.symmetric ? (locale === 'en' ? 'Link label (both sides)' : 'Подпись связи (для обеих карточек)') : (locale === 'en' ? 'Forward label (A → B)' : 'Прямая подпись (A → B)') }}
                  <span class="field-required">*</span>
                </label>
                <input
                  v-model="linkTypeForm.forwardLabel"
                  class="input input-sm"
                  required
                  maxlength="120"
                  :placeholder="linkTypeForm.symmetric ? (locale === 'en' ? 'relates to' : 'связана с') : (locale === 'en' ? 'blocks' : 'блокирует')"
                />
              </div>
              <div v-if="!linkTypeForm.symmetric" class="field-group">
                <label class="field-label">
                  {{ locale === 'en' ? 'Inverse label (B → A)' : 'Обратная подпись (B → A)' }}
                  <span class="field-required">*</span>
                </label>
                <input
                  v-model="linkTypeForm.inverseLabel"
                  class="input input-sm"
                  required
                  maxlength="120"
                  :placeholder="locale === 'en' ? 'is blocked by' : 'блокируется задачей'"
                />
              </div>
            </div>

            <label style="display:inline-flex;align-items:center;gap:6px;font-size:12.5px;margin-top:10px;cursor:pointer">
              <input v-model="linkTypeForm.symmetric" type="checkbox" />
              <span>{{ locale === 'en' ? 'Symmetric link (same label on both linked issues)' : 'Симметричная связь (одинаковая подпись в обеих карточках)' }}</span>
            </label>

            <div v-if="linkTypeForm.forwardLabel.trim()" class="wf-link-preview">
              <span class="mono">{{ project.key }}-1</span>
              <span class="badge badge-accent">{{ linkTypeForm.forwardLabel.trim() }}</span>
              <span class="mono">{{ project.key }}-2</span>
              <ArrowLeftRight :size="12" style="color:var(--text-muted);margin:0 4px" />
              <span class="mono">{{ project.key }}-2</span>
              <span class="badge">{{ (linkTypeForm.symmetric ? linkTypeForm.forwardLabel : linkTypeForm.inverseLabel || '…').trim() }}</span>
              <span class="mono">{{ project.key }}-1</span>
            </div>

            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="cancelLinkTypeForm">{{ t('common.cancel') }}</button>
              <button type="submit" class="btn btn-primary btn-sm" :disabled="linkTypeSaving">
                {{ editingLinkTypeId ? t('common.save') : t('common.create') }}
              </button>
            </div>
          </form>

          <table v-if="project.linkTypes.length" class="data-table">
            <thead>
              <tr>
                <th v-if="canAdmin" style="width:34px"></th>
                <th>{{ t('common.name') }}</th>
                <th style="width:170px">{{ locale === 'en' ? 'Forward (A → B)' : 'Прямая (A → B)' }}</th>
                <th style="width:170px">{{ locale === 'en' ? 'Inverse (B → A)' : 'Обратная (B → A)' }}</th>
                <th style="width:130px">{{ locale === 'en' ? 'Direction' : 'Симметрия' }}</th>
                <th style="width:85px">{{ locale === 'en' ? 'Links' : 'Связи' }}</th>
                <th style="width:105px">{{ t('common.status') }}</th>
                <th v-if="canAdmin" style="width:185px"></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="lt in project.linkTypes" :key="lt.id" v-bind="orderTarget({ kind: 'LINK_TYPES', id: lt.id })">
                <td v-if="canAdmin" style="width:34px">
                  <OrderHandle
                    :label="lt.name"
                    :busy="orderBusy"
                    @start="(event) => startOrderDrag({ kind: 'LINK_TYPES', id: lt.id }, event)"
                    @end="clearOrderDrag"
                    @move="(direction) => moveItem({ kind: 'LINK_TYPES', id: lt.id }, direction)"
                  />
                </td>
                <td style="font-weight:500">{{ lt.name }}</td>
                <td><span class="badge">{{ lt.forwardLabel }}</span></td>
                <td><span class="badge">{{ lt.symmetric ? lt.forwardLabel : lt.inverseLabel }}</span></td>
                <td>
                  <span class="badge" :class="lt.symmetric ? 'badge-accent' : ''">
                    {{ lt.symmetric ? (locale === 'en' ? 'Symmetric' : 'Симметричная') : (locale === 'en' ? 'Directed' : 'Направленная') }}
                  </span>
                </td>
                <td class="mono" style="color:var(--text-secondary)">{{ linkTypeUsageCount(lt.id) }}</td>
                <td>
                  <span class="badge" :class="lt.archived ? 'badge-warning' : 'badge-success'">
                    {{ lt.archived ? (locale === 'en' ? 'Archived' : 'В архиве') : (locale === 'en' ? 'Active' : 'Активен') }}
                  </span>
                </td>
                <td v-if="canAdmin">
                  <div style="display:flex;align-items:center;gap:4px;justify-content:flex-end">
                    <button
                      type="button"
                      class="btn btn-sm"
                      style="padding:0 7px"
                      :class="{ 'btn-primary': editingLinkTypeId === lt.id }"
                      :title="t('common.edit')"
                      @click="startEditLinkType(lt)"
                    >
                      <Pencil :size="12" />
                    </button>
                    <button type="button" class="btn btn-sm" @click="toggleArchiveLinkType(lt.id)">
                      {{ lt.archived ? (locale === 'en' ? 'Restore' : 'Вернуть') : (locale === 'en' ? 'Archive' : 'В архив') }}
                    </button>
                    <button
                      type="button"
                      class="btn btn-danger btn-sm"
                      style="padding:0 6px"
                      :title="t('common.delete')"
                      @click="deleteLinkType(lt.id, lt.name)"
                    >
                      <Trash2 :size="12" />
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
          <div v-else class="empty-state" style="padding:18px 0">
            {{ locale === 'en' ? 'No link types configured yet' : 'Типы связей ещё не настроены' }}
          </div>
        </section>
      </template>

      <template v-else-if="activeTab === 'boards'">
        <section class="flat-section">
          <div class="sec-head-line">
            <span class="sec-label">{{ locale === 'en' ? 'Project boards' : 'Доски проекта' }} ({{ projectBoards.length }})</span>
            <button
              v-if="canAdmin"
              type="button"
              class="btn btn-sm"
              :class="{ 'btn-primary': !createBoardOpen }"
              @click="createBoardOpen = !createBoardOpen"
            >
              <Plus v-if="!createBoardOpen" :size="12" />
              <X v-else :size="12" />
              <span>{{ createBoardOpen ? t('common.close') : t('board.newBoard') }}</span>
            </button>
          </div>
          <form v-if="canAdmin && createBoardOpen" class="settings-inline-card" style="display:flex;flex-direction:column;gap:12px;margin-bottom:16px" @submit.prevent="createBoard">
            <div class="form-grid">
              <label class="field-group">
                <span class="field-label">{{ locale === 'en' ? 'Board name' : 'Название доски' }} <span class="field-required">*</span></span>
                <input v-model="boardForm.name" class="input" required :placeholder="locale === 'en' ? 'By module (open)' : 'По модулям (открытые)'" />
              </label>
              <div class="field-group">
                <span class="field-label">{{ locale === 'en' ? 'Column grouping' : 'Группировка столбцов' }}</span>
                <ComboBox v-model="boardForm.groupBy" :options="groupByOptions" />
              </div>
              <div v-if="boardForm.groupBy === 'custom_field'" class="field-group">
                <span class="field-label">{{ locale === 'en' ? 'Grouping field' : 'Поле группировки' }}</span>
                <ComboBox v-model="boardForm.groupFieldId" :options="boardFieldOptions" :placeholder="locale === 'en' ? 'Choose field' : 'Выбрать поле'" />
              </div>
            </div>

            <!-- Board-level multi-conditions (Create) -->
            <div class="rule-col-card">
              <div style="display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap">
                <span style="font-size:11.5px;font-weight:600;color:var(--text-secondary)">
                  {{ locale === 'en' ? 'Board filter conditions (applies to all columns)' : 'Общие условия отбора задач на доску' }}
                </span>
                <button
                  type="button"
                  class="chip-toggle-btn"
                  :class="{ active: hasOnlyOpenCondition(boardForm.filterConditions) }"
                  @click="toggleOnlyOpenCondition(boardForm.filterConditions)"
                >
                  {{ locale === 'en' ? 'Only open (unclosed) issues' : 'Только незакрытые задачи' }}
                </button>
              </div>
              <BoardConditionsEditor
                :project="project"
                :conditions="boardForm.filterConditions"
                :match-mode="boardForm.filterMatchMode"
                :matched-count="createBoardFilterCount"
                :empty-hint="locale === 'en' ? 'No board filter — all active project issues are shown.' : 'Без ограничений — на доску попадают все активные задачи проекта.'"
                @update:match-mode="(m) => (boardForm.filterMatchMode = m)"
              />
            </div>

            <!-- RegExp auto-columns configuration (Create) -->
            <div v-if="boardForm.groupBy === 'regex'" class="rule-col-card">
              <div class="form-grid">
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Source field' : 'Поле-источник' }}</label>
                  <ComboBox v-model="boardForm.groupRegexSource" :options="computedSourceOptions" size="md" />
                </div>
                <div class="field-group">
                  <label class="field-label">RegExp <span class="field-required">*</span></label>
                  <input v-model="boardForm.groupRegexPattern" class="input mono" required placeholder="^([A-Z0-9]+)-" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Capture group (0 = whole, 1 = (...))' : 'Группа захвата (0 = всё, 1 = (...))' }}</label>
                  <input v-model.number="boardForm.groupRegexIndex" type="number" min="0" max="9" class="input mono" />
                </div>
              </div>
              <div class="regex-presets-row">
                <span style="font-size:11px;color:var(--text-muted)">{{ locale === 'en' ? 'Presets:' : 'Примеры:' }}</span>
                <button
                  v-for="preset in COMPUTED_REGEX_PRESETS"
                  :key="preset.pattern"
                  type="button"
                  class="btn btn-sm"
                  @click="applyBoardRegexPreset(boardForm, preset)"
                >
                  {{ locale === 'en' ? preset.labelEn : preset.labelRu }}
                </button>
              </div>
              <div v-if="createBoardRegexPreview" class="regex-preview-box">
                <div v-if="createBoardRegexPreview.error" class="badge badge-danger">RegExp: {{ createBoardRegexPreview.error }}</div>
                <template v-else>
                  <div style="font-size:11.5px;color:var(--text-secondary);margin-bottom:6px">
                    {{ locale === 'en' ? 'Columns to be generated automatically' : 'Колонки, которые будут созданы автоматически' }}
                    ({{ createBoardRegexPreview.buckets.length }}):
                  </div>
                  <div class="regex-preview-chips">
                    <span v-for="b in createBoardRegexPreview.buckets" :key="b.value" class="badge badge-accent mono">
                      {{ b.value }} · {{ b.count }}
                    </span>
                    <span v-if="createBoardRegexPreview.unmatched > 0" class="badge mono">
                      {{ locale === 'en' ? 'Unmatched' : 'Без совпадения' }} · {{ createBoardRegexPreview.unmatched }}
                    </span>
                  </div>
                </template>
              </div>
            </div>

            <!-- Custom Rules Columns (Create) -->
            <div v-if="boardForm.groupBy === 'custom_rules'" style="display:flex;flex-direction:column;gap:10px">
              <div class="sec-head-line">
                <span class="sec-label">{{ locale === 'en' ? 'Columns & multi-conditions' : 'Колонки и мульти-условия' }}</span>
                <div style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
                  <button type="button" class="btn btn-sm" @click="generateRuleColumnsFromRegex(boardForm)">
                    <Sparkles :size="12" />
                    <span>{{ locale === 'en' ? 'Generate columns from RegExp' : 'Сгенерировать колонки из RegExp' }}</span>
                  </button>
                  <button type="button" class="btn btn-sm" @click="addRuleColumnTo(boardForm.columns)">
                    <Plus :size="12" />
                    <span>{{ locale === 'en' ? 'Add column' : 'Добавить колонку' }}</span>
                  </button>
                </div>
              </div>
              <div v-for="(col, colIdx) in boardForm.columns" :key="colIdx" class="rule-col-card">
                <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">
                  <span class="badge mono">#{{ colIdx + 1 }}</span>
                  <input v-model="col.title" class="input input-sm" style="flex:1;min-width:160px;font-weight:600" required />
                  <span class="badge badge-accent mono">{{ locale === 'en' ? `Issues: ${createRuleCounts[colIdx] ?? 0}` : `Задач: ${createRuleCounts[colIdx] ?? 0}` }}</span>
                  <button type="button" class="btn btn-sm" :disabled="colIdx === 0" :aria-label="locale === 'en' ? 'Raise priority' : 'Поднять приоритет'"
                    @click="moveRuleColumn(boardForm.columns, colIdx, -1)">↑</button>
                  <button type="button" class="btn btn-sm" :disabled="colIdx === boardForm.columns.length - 1" :aria-label="locale === 'en' ? 'Lower priority' : 'Снизить приоритет'"
                    @click="moveRuleColumn(boardForm.columns, colIdx, 1)">↓</button>
                  <button
                    v-if="boardForm.columns.length > 1"
                    type="button"
                    class="btn btn-danger btn-sm"
                    style="padding:0 6px"
                    @click="removeRuleColumnFrom(boardForm.columns, colIdx)"
                  >
                    <Trash2 :size="12" />
                  </button>
                </div>
                <BoardConditionsEditor
                  :project="project"
                  :conditions="col.conditions"
                  :match-mode="col.matchMode"
                  :empty-hint="locale === 'en' ? 'No conditions — catches all remaining issues.' : 'Нет условий — в эту колонку попадут все оставшиеся задачи.'"
                  @update:match-mode="(m) => (col.matchMode = m)"
                />
                <BoardDropActionsEditor :project="project" :actions="col.dropActions" />
              </div>
            </div>

            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="createBoardOpen = false">{{ t('common.cancel') }}</button>
              <button type="submit" class="btn btn-primary btn-sm" :disabled="boardForm.groupBy === 'custom_field' && !boardForm.groupFieldId">{{ t('common.create') }}</button>
            </div>
          </form>

          <div v-if="projectBoards.length" class="flat-list">
            <div
              v-for="board in projectBoards"
              :key="board.id"
              v-bind="orderTarget({ kind: 'BOARDS', id: board.id })"
              class="flat-list-row"
              style="flex-wrap:wrap;gap:8px"
            >
              <OrderHandle
                v-if="canAdmin"
                :label="board.name"
                :busy="orderBusy"
                @start="(event) => startOrderDrag({ kind: 'BOARDS', id: board.id }, event)"
                @end="clearOrderDrag"
                @move="(direction) => moveItem({ kind: 'BOARDS', id: board.id }, direction)"
              />
              <RouterLink :to="projectPath(project.id, `boards/${board.id}`)" class="flat-list-link">
                <span class="flat-list-title">{{ board.name }}</span>
                <span class="badge" style="margin-left:8px">{{ boardGroupingSummary(board) }}</span>
              </RouterLink>
              <div v-if="canAdmin" style="display:flex;align-items:center;gap:4px">
                <button
                  type="button"
                  class="btn btn-sm"
                  :class="{ 'btn-primary': editingBoardId === board.id }"
                  @click="editingBoardId === board.id ? cancelEditBoard() : startEditBoard(board)"
                >
                  <Settings :size="12" />
                  <span>{{ locale === 'en' ? 'Grouping & conditions' : 'Группировка и условия' }}</span>
                </button>
                <button type="button" class="btn btn-danger btn-sm" style="padding:0 6px" :title="t('board.deleteBoard')" @click="deleteBoard(board.id, board.name)">
                  <Trash2 :size="12" />
                </button>
              </div>
            </div>
          </div>
          <div v-else class="empty-state" style="padding:18px 0">{{ locale === 'en' ? 'No boards in this project yet' : 'В проекте пока нет досок' }}</div>
        </section>

        <!-- Edit Existing Board Grouping & Multi-Conditions -->
        <section v-if="canAdmin && editingBoardId" class="flat-section" style="background:var(--bg-sidebar)">
          <div class="sec-head-line">
            <span class="sec-label">{{ locale === 'en' ? 'Edit board grouping & conditions' : 'Редактирование группировки и условий доски' }}</span>
            <button type="button" class="btn btn-ghost btn-sm" @click="cancelEditBoard"><X :size="12" /></button>
          </div>
          <form style="display:flex;flex-direction:column;gap:12px" @submit.prevent="saveEditBoard">
            <div class="form-grid">
              <label class="field-group">
                <span class="field-label">{{ locale === 'en' ? 'Board name' : 'Название доски' }} <span class="field-required">*</span></span>
                <input v-model="boardEditForm.name" class="input" required />
              </label>
              <div class="field-group">
                <span class="field-label">{{ locale === 'en' ? 'Column grouping' : 'Группировка столбцов' }}</span>
                <ComboBox v-model="boardEditForm.groupBy" :options="groupByOptions" size="md" />
              </div>
              <div v-if="boardEditForm.groupBy === 'custom_field'" class="field-group">
                <span class="field-label">{{ locale === 'en' ? 'Grouping field' : 'Поле группировки' }}</span>
                <ComboBox v-model="boardEditForm.groupFieldId" :options="boardFieldOptions" :placeholder="locale === 'en' ? 'Choose field' : 'Выбрать поле'" size="md" />
              </div>
            </div>

            <!-- Board-level multi-conditions (Edit) -->
            <div class="rule-col-card">
              <div style="display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap">
                <span style="font-size:11.5px;font-weight:600;color:var(--text-secondary)">
                  {{ locale === 'en' ? 'Board filter conditions (applies to all columns)' : 'Общие условия отбора задач на доску' }}
                </span>
                <button
                  type="button"
                  class="chip-toggle-btn"
                  :class="{ active: hasOnlyOpenCondition(boardEditForm.filterConditions) }"
                  @click="toggleOnlyOpenCondition(boardEditForm.filterConditions)"
                >
                  {{ locale === 'en' ? 'Only open (unclosed) issues' : 'Только незакрытые задачи' }}
                </button>
              </div>
              <BoardConditionsEditor
                :project="project"
                :conditions="boardEditForm.filterConditions"
                :match-mode="boardEditForm.filterMatchMode"
                :matched-count="editBoardFilterCount"
                :empty-hint="locale === 'en' ? 'No board filter — all active project issues are shown.' : 'Без ограничений — на доску попадают все активные задачи проекта.'"
                @update:match-mode="(m) => (boardEditForm.filterMatchMode = m)"
              />
            </div>

            <!-- RegExp auto-columns configuration (Edit) -->
            <div v-if="boardEditForm.groupBy === 'regex'" class="rule-col-card">
              <div class="form-grid">
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Source field' : 'Поле-источник' }}</label>
                  <ComboBox v-model="boardEditForm.groupRegexSource" :options="computedSourceOptions" size="md" />
                </div>
                <div class="field-group">
                  <label class="field-label">RegExp <span class="field-required">*</span></label>
                  <input v-model="boardEditForm.groupRegexPattern" class="input mono" required placeholder="^([A-Z0-9]+)-" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Capture group (0 = whole, 1 = (...))' : 'Группа захвата (0 = всё, 1 = (...))' }}</label>
                  <input v-model.number="boardEditForm.groupRegexIndex" type="number" min="0" max="9" class="input mono" />
                </div>
              </div>
              <div class="regex-presets-row">
                <span style="font-size:11px;color:var(--text-muted)">{{ locale === 'en' ? 'Presets:' : 'Примеры:' }}</span>
                <button
                  v-for="preset in COMPUTED_REGEX_PRESETS"
                  :key="preset.pattern"
                  type="button"
                  class="btn btn-sm"
                  @click="applyBoardRegexPreset(boardEditForm, preset)"
                >
                  {{ locale === 'en' ? preset.labelEn : preset.labelRu }}
                </button>
              </div>
              <div v-if="editBoardRegexPreview" class="regex-preview-box">
                <div v-if="editBoardRegexPreview.error" class="badge badge-danger">RegExp: {{ editBoardRegexPreview.error }}</div>
                <template v-else>
                  <div style="font-size:11.5px;color:var(--text-secondary);margin-bottom:6px">
                    {{ locale === 'en' ? 'Columns to be generated automatically' : 'Колонки, которые будут созданы автоматически' }}
                    ({{ editBoardRegexPreview.buckets.length }}):
                  </div>
                  <div class="regex-preview-chips">
                    <span v-for="b in editBoardRegexPreview.buckets" :key="b.value" class="badge badge-accent mono">
                      {{ b.value }} · {{ b.count }}
                    </span>
                    <span v-if="editBoardRegexPreview.unmatched > 0" class="badge mono">
                      {{ locale === 'en' ? 'Unmatched' : 'Без совпадения' }} · {{ editBoardRegexPreview.unmatched }}
                    </span>
                  </div>
                </template>
              </div>
            </div>

            <!-- Custom Rules Column Editor (with AND/OR multi-conditions + multiple drop actions) -->
            <div v-if="boardEditForm.groupBy === 'custom_rules'" style="display:flex;flex-direction:column;gap:10px">
              <div class="sec-head-line">
                <span class="sec-label">{{ locale === 'en' ? 'Columns & multi-conditions (first matching column wins)' : 'Колонки и мульти-условия (задача попадает в первую подходящую колонку)' }}</span>
                <div style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
                  <button type="button" class="btn btn-sm" @click="generateRuleColumnsFromRegex(boardEditForm)">
                    <Sparkles :size="12" />
                    <span>{{ locale === 'en' ? 'Generate columns from RegExp' : 'Сгенерировать колонки из RegExp' }}</span>
                  </button>
                  <button type="button" class="btn btn-sm" @click="addRuleColumnTo(boardEditForm.columns)">
                    <Plus :size="12" />
                    <span>{{ locale === 'en' ? 'Add column' : 'Добавить колонку' }}</span>
                  </button>
                </div>
              </div>

              <div v-for="(col, colIdx) in boardEditForm.columns" :key="colIdx" class="rule-col-card">
                <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">
                  <span class="badge mono">#{{ colIdx + 1 }}</span>
                  <input
                    v-model="col.title"
                    class="input input-sm"
                    style="flex:1;min-width:160px;font-weight:600"
                    required
                    :placeholder="locale === 'en' ? 'Column title' : 'Название колонки'"
                  />
                  <span class="badge badge-accent mono">
                    {{ locale === 'en' ? `Issues: ${editRuleCounts[colIdx] ?? 0}` : `Задач: ${editRuleCounts[colIdx] ?? 0}` }}
                  </span>
                  <button type="button" class="btn btn-sm" :disabled="colIdx === 0" :aria-label="locale === 'en' ? 'Raise priority' : 'Поднять приоритет'"
                    @click="moveRuleColumn(boardEditForm.columns, colIdx, -1)">↑</button>
                  <button type="button" class="btn btn-sm" :disabled="colIdx === boardEditForm.columns.length - 1" :aria-label="locale === 'en' ? 'Lower priority' : 'Снизить приоритет'"
                    @click="moveRuleColumn(boardEditForm.columns, colIdx, 1)">↓</button>
                  <button
                    v-if="boardEditForm.columns.length > 1"
                    type="button"
                    class="btn btn-danger btn-sm"
                    style="padding:0 6px"
                    @click="removeRuleColumnFrom(boardEditForm.columns, colIdx)"
                  >
                    <Trash2 :size="12" />
                  </button>
                </div>

                <BoardConditionsEditor
                  :project="project"
                  :conditions="col.conditions"
                  :match-mode="col.matchMode"
                  :empty-hint="locale === 'en' ? 'No conditions — catches all remaining issues.' : 'Нет условий — в эту колонку попадут все оставшиеся задачи.'"
                  @update:match-mode="(m) => (col.matchMode = m)"
                />

                <BoardDropActionsEditor :project="project" :actions="col.dropActions" />
              </div>
            </div>

            <!-- Board Column Ordering in Settings (ULT-58) -->
            <div
              v-if="editingBoard && boardEditForm.groupBy !== 'custom_rules' && boardEditForm.groupBy === editingBoard.groupBy && editingBoard.columns.length > 0"
              class="rule-col-card"
            >
              <div class="sec-head-line" style="margin-bottom:6px">
                <span class="sec-label">
                  {{ locale === 'en' ? 'Column order on board' : 'Порядок колонок на доске' }} ({{ editingBoard.columns.length }})
                </span>
                <span style="font-size:11px;color:var(--text-muted)">
                  {{ locale === 'en' ? 'Drag handle to reorder — saves immediately' : 'Перетаскивание сохраняет порядок сразу' }}
                </span>
              </div>
              <div class="board-col-order-list">
                <div
                  v-for="(col, colIdx) in editingBoard.columns"
                  :key="col.id"
                  class="board-col-order-row"
                  :class="{
                    'order-dragging': boardColDragId === col.id,
                    'order-before': boardColHoverId === col.id && boardColDragId !== col.id,
                  }"
                  @dragover="onBoardColDragOver(col.id, $event)"
                  @dragleave="clearBoardColHover(col.id)"
                  @drop="onBoardColDrop(col.id, $event)"
                >
                  <OrderHandle
                    :label="col.title"
                    :busy="boardColBusy"
                    @start="(event) => startBoardColDrag(col.id, event)"
                    @end="clearBoardColDrag"
                    @move="(direction) => moveEditingBoardColumn(col.id, direction)"
                  />
                  <span class="badge mono">#{{ colIdx + 1 }}</span>
                  <span style="font-weight:500;flex:1">{{ col.title }}</span>
                  <span v-if="col.isEmptyColumn" class="badge">
                    {{ locale === 'en' ? 'Empty bucket' : 'Пустое значение' }}
                  </span>
                </div>
              </div>
            </div>

            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="cancelEditBoard">{{ t('common.cancel') }}</button>
              <button
                type="submit"
                class="btn btn-primary btn-sm"
                :disabled="(boardEditForm.groupBy === 'custom_field' && !boardEditForm.groupFieldId) || (boardEditForm.groupBy === 'custom_rules' && boardEditForm.columns.length === 0)"
              >
                {{ t('common.save') }}
              </button>
            </div>
          </form>
        </section>
      </template>

      <ProjectCanvasesSettings v-else-if="activeTab === 'canvases'" :key="project.id" :project-id="project.id" />
      <ProjectIssueTemplatesSettings v-else-if="activeTab === 'templates'" :key="project.id" :project="project" :can-admin="canAdmin" />

      <!-- Access -->
      <template v-else>
        <section class="flat-section">
          <div class="sec-head-line"><span class="sec-label">{{ locale === 'en' ? 'Project privacy' : 'Приватность проекта' }}</span></div>
          <label style="display:flex;align-items:center;gap:8px;font-size:12.5px">
            <input
              type="checkbox"
              :checked="project.isPrivate"
              :disabled="!canAdmin"
              @change="(e) => togglePrivacy((e.target as HTMLInputElement).checked)"
            />
            <span>
              {{ locale === 'en' ? 'Private project (only explicitly added members and workspace owner have access)' : 'Закрытый проект (доступ только явно добавленным участникам и владельцу пространства)' }}
            </span>
          </label>
        </section>

        <section class="flat-section">
          <div class="sec-head-line"><span class="sec-label">{{ locale === 'en' ? 'Project members' : 'Участники проекта' }} ({{ wsMembers.length }})</span></div>
          <table class="data-table">
            <thead>
              <tr>
                <th>{{ locale === 'en' ? 'User' : 'Пользователь' }}</th>
                <th style="width:150px">{{ locale === 'en' ? 'Workspace role' : 'Роль в пространстве' }}</th>
                <th style="width:230px">{{ locale === 'en' ? 'Project access' : 'Права в проекте' }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="m in wsMembers" :key="m.user!.id">
                <td style="font-weight:500">{{ m.user!.name }} <span class="mono" style="color:var(--text-muted)">@{{ m.user!.handle }}</span></td>
                <td><span class="badge">{{ roleLabel(m.wsRole) }}</span></td>
                <td>
                  <ComboBox
                    :model-value="getExplicitProjectRole(m.user!.id, project.id)"
                    :options="projectRoleOptions(project.isPrivate)"
                    size="sm"
                    :disabled="!canAdmin"
                    @change="(val) => setMemberRole(m.user!.id, val)"
                  />
                </td>
              </tr>
            </tbody>
          </table>
        </section>
      </template>
    </div>
  </section>

  <ErrorStateCard
    v-else
    :code="404"
    :title="locale === 'en' ? 'Project unavailable or not found' : 'Проект недоступен или не найден'"
    :description="locale === 'en' ? 'The project does not exist or your account does not have access to it.' : 'Проект не существует либо у вашей учётной записи нет доступа к нему.'"
  />
</template>
