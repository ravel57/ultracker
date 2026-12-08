import { reactive, watch } from 'vue';
import { apiRequest } from './api';
import { t } from './i18n';
import { extractRegexValue, getEffectiveFieldValue } from './utils/computedFields';
import type {
  ApiActionResult,
  AppStateSnapshot,
  Board,
  BoardColumn,
  Issue,
  Project,
  ToastItem,
  User,
} from './types';

export const store = reactive({
  initialized: false,
  authenticated: false,
  needsSetup: false,
  oidcEnabled: false,
  state: null as AppStateSnapshot | null,
  toasts: [] as ToastItem[],
  notificationsOpen: false,
});

let eventsSocket: WebSocket | null = null;
let reconnectTimer: number | undefined;
let refreshTimer: number | undefined;
let refreshPending = false;
let refreshing = false;
let pendingMutations = 0;
let mutationVersion = 0;
let reconnectDelay = 1000;

watch(() => store.authenticated, (authenticated) => {
  if (authenticated) {
    connectEvents();
  } else {
    window.clearTimeout(reconnectTimer);
    window.clearTimeout(refreshTimer);
    reconnectTimer = refreshTimer = undefined;
    refreshPending = false;
    mutationVersion++;
    const socket = eventsSocket;
    eventsSocket = null;
    socket?.close();
  }
});

function connectEvents() {
  if (!store.authenticated || eventsSocket) return;
  const url = new URL('/api/ui/events', window.location.href);
  url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:';
  const socket = new WebSocket(url);
  eventsSocket = socket;
  socket.addEventListener('open', () => {
    reconnectDelay = 1000;
    requestStateRefresh();
  });
  socket.addEventListener('message', (event) => {
    if (event.data === '{"type":"state_changed"}') requestStateRefresh();
  });
  socket.addEventListener('close', () => {
    if (eventsSocket !== socket) return;
    eventsSocket = null;
    if (store.authenticated) {
      reconnectTimer = window.setTimeout(connectEvents, reconnectDelay);
      reconnectDelay = Math.min(reconnectDelay * 2, 15_000);
    }
  });
}

function requestStateRefresh() {
  refreshPending = true;
  scheduleStateRefresh();
}

function scheduleStateRefresh() {
  if (!store.authenticated || !refreshPending || pendingMutations || refreshing || refreshTimer !== undefined) return;
  refreshTimer = window.setTimeout(async () => {
    refreshTimer = undefined;
    if (!store.authenticated || pendingMutations) return;
    refreshing = true;
    refreshPending = false;
    const version = mutationVersion;
    try {
      await fetchState(() => store.authenticated && mutationVersion === version);
    } catch {
      // Reconnecting or the next state notification will request a fresh snapshot.
    } finally {
      refreshing = false;
      scheduleStateRefresh();
    }
  }, 100);
}

export function pushToast(kind: ToastItem['kind'], title: string, detail?: string) {
  const id = `t-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`;
  store.toasts.unshift({ id, kind, title, detail });
  setTimeout(() => dismissToast(id), 4200);
}

export function dismissToast(id: string) {
  const idx = store.toasts.findIndex((t) => t.id === id);
  if (idx >= 0) store.toasts.splice(idx, 1);
}

export async function bootstrapAuth(): Promise<boolean> {
  try {
    const res = await fetch('/api/auth/me', { credentials: 'include' });
    const data = await res.json();
    store.needsSetup = Boolean(data.needsSetup);
    store.oidcEnabled = data.oidcEnabled === true;
    store.authenticated = Boolean(data.authenticated);
    if (store.authenticated) {
      await fetchState();
    } else {
      store.state = null;
    }
  } catch {
    store.authenticated = false;
    store.needsSetup = false;
    store.state = null;
  } finally {
    store.initialized = true;
  }
  return store.authenticated;
}

export async function setupInitialAdmin(payload: {
  name: string;
  handle: string;
  email: string;
  password: string;
  workspaceName: string;
}): Promise<{ ok: boolean; error?: string }> {
  const res = await apiRequest('/api/auth/setup', {
    method: 'POST',
    body: payload,
  });
  if (!res.ok) {
    return { ok: false, error: res.error || 'Ошибка создания администратора.' };
  }
  store.needsSetup = false;
  store.authenticated = true;
  await fetchState();
  return { ok: true };
}

export async function fetchState(canApply = () => true): Promise<AppStateSnapshot | null> {
  const res = await fetch('/api/ui/state', { credentials: 'include' });
  if (res.status === 401) {
    if (!canApply()) return null;
    store.authenticated = false;
    store.state = null;
    return null;
  }
  if (!res.ok) return null;
  const data = (await res.json()) as AppStateSnapshot;
  if (!canApply()) return null;
  store.state = data;
  store.authenticated = true;
  return data;
}

export async function login(username: string, password: string): Promise<{ ok: boolean; error?: string }> {
  const res = await apiRequest('/api/auth/login', {
    method: 'POST',
    body: { username, password },
  });
  if (!res.ok) {
    return { ok: false, error: res.error || 'Неверный логин или пароль.' };
  }
  store.authenticated = true;
  await fetchState();
  return { ok: true };
}

export async function logout(): Promise<void> {
  await apiRequest('/api/auth/logout', { method: 'POST' });
  store.authenticated = false;
  store.state = null;
  store.notificationsOpen = false;
}

export async function mutate<T = unknown>(
  url: string,
  method: 'POST' | 'PUT' | 'PATCH' | 'DELETE',
  body?: unknown,
  successToast?: string
): Promise<ApiActionResult<T>> {
  pendingMutations++;
  mutationVersion++;
  if (refreshing) refreshPending = true;
  try {
    const res = await apiRequest<T>(url, { method, body });
    if (res.status === 401) {
      store.authenticated = false;
      store.state = null;
      return res;
    }
    if (res.state) {
      store.state = res.state;
    }
    if (res.ok && successToast) {
      pushToast('success', successToast);
    } else if (!res.ok && !res.missingFields?.length && res.error) {
      pushToast('error', res.error);
    }
    return res;
  } finally {
    pendingMutations--;
    scheduleStateRefresh();
  }
}

// --- Derived helpers ---
export function currentWorkspace() {
  const s = store.state;
  if (!s) return null;
  return s.workspaces.find((w) => w.id === s.currentWorkspaceId) || s.workspaces[0] || null;
}

export function workspaceProjects(): Project[] {
  const s = store.state;
  if (!s) return [];
  return s.projects
    .filter((p) => p.workspaceId === s.currentWorkspaceId)
    .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0));
}

export function getUser(userId?: string | null): User | undefined {
  return store.state?.users.find((u) => u.id === userId);
}

export function getProject(projectId?: string | null): Project | undefined {
  return store.state?.projects.find((p) => p.id === projectId);
}

export function getProjectByRoute(slugOrId: string): Project | undefined {
  return store.state?.projects.find((project) => project.slug === slugOrId || project.id === slugOrId);
}

export function projectPath(projectId: string, suffix: string): string {
  const project = getProject(projectId) || store.state?.allProjects.find((item) => item.id === projectId);
  return `/projects/${encodeURIComponent(project?.slug || projectId)}/${suffix}`;
}

export function issuePath(issueId: string): string {
  return `/issues/${encodeURIComponent(issueId)}`;
}

export function getWorkspaceRole(userId: string, workspaceId: string): string | null {
  const ws = store.state?.allWorkspaces.find((w) => w.id === workspaceId);
  return ws?.members.find((m) => m.userId === userId)?.role ?? null;
}

export function getExplicitProjectRole(userId: string, projectId: string): string {
  const proj = store.state?.allProjects.find((p) => p.id === projectId);
  return proj?.members.find((m) => m.userId === userId)?.role ?? '';
}

export function getProjectRole(userId: string, projectId: string): string | null {
  const proj = store.state?.allProjects.find((p) => p.id === projectId);
  if (!proj) return null;
  const wsRole = getWorkspaceRole(userId, proj.workspaceId);
  if (!wsRole) return null;
  const explicit = proj.members.find((m) => m.userId === userId)?.role ?? null;
  if (proj.isPrivate) {
    return wsRole === 'workspace_owner' ? 'project_admin' : explicit;
  }
  if (explicit) return explicit;
  if (wsRole === 'workspace_owner' || wsRole === 'workspace_admin') return 'project_admin';
  if (wsRole === 'member') return 'member';
  return 'viewer';
}

export function canEditProject(projectId: string): boolean {
  const uid = store.state?.currentUser.id;
  if (!uid) return false;
  const role = getProjectRole(uid, projectId);
  return role === 'project_admin' || role === 'member';
}

export function canAdminProject(projectId: string): boolean {
  const uid = store.state?.currentUser.id;
  if (!uid) return false;
  const proj = store.state?.allProjects.find((p) => p.id === projectId);
  if (!proj) return false;
  const wsRole = getWorkspaceRole(uid, proj.workspaceId);
  if (wsRole === 'workspace_owner') return true;
  const pRole = getProjectRole(uid, projectId);
  return pRole === 'project_admin' || wsRole === 'workspace_admin';
}

export function canAdminWorkspace(workspaceId: string): boolean {
  const uid = store.state?.currentUser.id;
  if (!uid) return false;
  const role = getWorkspaceRole(uid, workspaceId);
  return role === 'workspace_owner' || role === 'workspace_admin';
}

export function roleLabel(role?: string | null): string {
  switch (role) {
    case 'workspace_owner':
      return t('role.workspace_owner');
    case 'workspace_admin':
      return t('role.workspace_admin');
    case 'project_admin':
      return t('role.project_admin');
    case 'member':
      return t('role.member');
    case 'viewer':
      return t('role.viewer');
    default:
      return t('role.none');
  }
}

function parseConditionValues(raw: unknown): string[] {
  if (raw == null) return [];
  if (Array.isArray(raw)) return raw.map((v) => String(v).trim()).filter(Boolean);
  return String(raw)
    .split(',')
    .map((v) => v.trim())
    .filter(Boolean);
}

export function matchesBoardCondition(
  iss: Issue,
  project: Project,
  c: { field: string; operator: string; value: unknown }
): boolean {
  let actual: unknown;
  if (c.field === 'title') actual = iss.title;
  else if (c.field === 'key') actual = iss.key;
  else if (c.field === 'description') actual = iss.description;
  else if (c.field === 'tags') actual = iss.tags;
  else if (c.field === 'typeId') actual = iss.typeId;
  else if (c.field === 'statusId') actual = iss.statusId;
  else if (c.field === 'statusCategory') actual = project.statuses.find((s) => s.id === iss.statusId)?.category ?? null;
  else if (c.field === 'priorityId') actual = iss.priorityId;
  else if (c.field === 'assigneeId') actual = iss.assigneeId;
  else if (c.field === 'dueDate') actual = iss.dueDate;
  else actual = getEffectiveFieldValue(iss, project, c.field);

  const actualList: string[] =
    actual == null
      ? []
      : Array.isArray(actual)
        ? actual.map((v) => String(v).trim()).filter(Boolean)
        : [String(actual).trim()].filter(Boolean);

  if (c.operator === 'eq') {
    if (actual == null && c.value == null) return true;
    return actual != null && String(actual) === String(c.value ?? '');
  }
  if (c.operator === 'neq') {
    return String(actual ?? '') !== String(c.value ?? '');
  }
  if (c.operator === 'in') {
    const allowed = parseConditionValues(c.value).map((v) => v.toLowerCase());
    return allowed.length > 0 && actualList.some((a) => allowed.includes(a.toLowerCase()));
  }
  if (c.operator === 'not_in') {
    const forbidden = parseConditionValues(c.value).map((v) => v.toLowerCase());
    return forbidden.length === 0 || !actualList.some((a) => forbidden.includes(a.toLowerCase()));
  }
  if (['gt', 'gte', 'lt', 'lte'].includes(c.operator)) {
    if (actual == null || c.value == null || String(actual).trim() === '' || String(c.value).trim() === '') return false;
    const type = c.field === 'dueDate' ? 'date' : project.customFields.find((field) => field.id === c.field)?.type;
    const left = type === 'date' ? Date.parse(String(actual)) : type === 'number' ? Number(actual) : NaN;
    const right = type === 'date' ? Date.parse(String(c.value)) : type === 'number' ? Number(c.value) : NaN;
    if (!Number.isFinite(left) || !Number.isFinite(right)) return false;
    if (c.operator === 'gt') return left > right;
    if (c.operator === 'gte') return left >= right;
    if (c.operator === 'lt') return left < right;
    return left <= right;
  }
  if (c.operator === 'is_empty') {
    return actualList.length === 0;
  }
  if (c.operator === 'is_not_empty') {
    return actualList.length > 0;
  }
  if (c.operator === 'contains') {
    const needle = String(c.value ?? '').trim().toLowerCase();
    if (!needle) return true;
    if (Array.isArray(actual)) return actual.some((v) => String(v).toLowerCase().includes(needle));
    return String(actual ?? '').toLowerCase().includes(needle);
  }
  if (c.operator === 'regex') {
    const pat = String(c.value ?? '').trim();
    if (!pat) return false;
    try {
      const text = Array.isArray(actual) ? actual.join(' ') : String(actual ?? '');
      return new RegExp(pat).test(text);
    } catch {
      return false;
    }
  }
  return false;
}

export function matchesConditionGroup(
  iss: Issue,
  project: Project,
  conditions: Array<{ field: string; operator: string; value: unknown }> | undefined,
  matchMode: 'all' | 'any' = 'all'
): boolean {
  if (!conditions || conditions.length === 0) return true;
  return matchMode === 'any'
    ? conditions.some((c) => matchesBoardCondition(iss, project, c))
    : conditions.every((c) => matchesBoardCondition(iss, project, c));
}

export interface BoardFilters {
  q?: string;
  priority?: string;
  type?: string;
  hideClosed?: boolean;
}

export function matchesBoardFilters(issue: Issue, board: Board, project: Project, filters: BoardFilters = {}): boolean {
  const q = filters.q?.trim().toLowerCase();
  return (!filters.hideClosed || project.statuses.find((status) => status.id === issue.statusId)?.category !== 'done') &&
    matchesConditionGroup(issue, project, board.filterConditions, board.filterMatchMode || 'all') &&
    (!q || `${issue.key} ${issue.title} ${issue.description}`.toLowerCase().includes(q)) &&
    (!filters.priority || issue.priorityId === filters.priority) &&
    (!filters.type || issue.typeId === filters.type);
}

export function getColumnIssues(board: Board, column: BoardColumn, project: Project, filters: BoardFilters = {}): Issue[] {
  const s = store.state;
  if (!s) return [];
  const base = s.issues.filter((issue) =>
    issue.projectId === board.projectId && !issue.archived && matchesBoardFilters(issue, board, project, filters)
  );

  let matched: Issue[] = [];
  if (board.groupBy === 'status') {
    matched = base.filter((i) => i.statusId === column.value);
  } else if (board.groupBy === 'assignee') {
    matched = base.filter((i) => (column.isEmptyColumn ? !i.assigneeId : i.assigneeId === column.value));
  } else if (board.groupBy === 'priority') {
    matched = base.filter((i) => i.priorityId === column.value);
  } else if (board.groupBy === 'type') {
    matched = base.filter((i) => i.typeId === column.value);
  } else if (board.groupBy === 'tags') {
    matched = base.filter((i) => (column.isEmptyColumn ? i.tags.length === 0 : i.tags.includes(String(column.value))));
  } else if (board.groupBy === 'custom_field') {
    const fid = board.groupFieldId || '';
    matched = base.filter((i) => {
      const v = getEffectiveFieldValue(i, project, fid);
      if (Array.isArray(v)) return column.isEmptyColumn ? v.length === 0 : v.includes(column.value);
      return column.isEmptyColumn ? v == null || String(v).trim() === '' : v === column.value;
    });
  } else if (board.groupBy === 'regex') {
    matched = base.filter((i) => {
      const v = extractRegexValue(i, board.groupRegexSource, board.groupRegexPattern, board.groupRegexIndex ?? 1);
      return column.isEmptyColumn ? !v : v === String(column.value ?? '');
    });
  } else if (board.groupBy === 'custom_rules') {
    matched = base.filter((i) => {
      const first = board.columns.find((col) =>
        matchesConditionGroup(i, project, col.conditions, col.matchMode || 'all')
      );
      return first?.id === column.id;
    });
  }

  if (board.sortBy === 'priority') {
    const ord = new Map(project.priorities.map((p) => [p.id, p.order]));
    matched.sort((a, b) => (ord.get(b.priorityId) ?? 0) - (ord.get(a.priorityId) ?? 0));
  } else if (board.sortBy === 'dueDate') {
    matched.sort((a, b) => (a.dueDate || '9999-12-31').localeCompare(b.dueDate || '9999-12-31'));
  } else if (board.sortBy === 'updatedAt') {
    matched.sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
  } else if (board.sortBy === 'key') {
    matched.sort((a, b) => a.key.localeCompare(b.key));
  } else {
    const order = board.manualOrder[column.id] || [];
    matched.sort((a, b) => {
      const ia = order.indexOf(a.id);
      const ib = order.indexOf(b.id);
      return (ia === -1 ? 999999 : ia) - (ib === -1 ? 999999 : ib);
    });
  }
  return matched;
}
