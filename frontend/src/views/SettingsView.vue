<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  Building2,
  Check,
  Copy,
  Crown,
  Download,
  ExternalLink,
  Eye,
  EyeOff,
  Globe,
  KeyRound,
  Lock,
  LogOut,
  Mail,
  Monitor,
  Moon,
  Plus,
  Search,
  Settings,
  Shield,
  SlidersHorizontal,
  Sun,
  Trash2,
  Users,
  X,
} from 'lucide-vue-next';
import ComboBox from '../components/ComboBox.vue';
import OrderHandle from '../components/OrderHandle.vue';
import WorkspaceTemplateEditor from '../components/WorkspaceTemplateEditor.vue';
import { confirmDialog } from '../confirm';
import { locale, setLocale, t } from '../i18n';
import { applyTheme, themeMode } from '../theme';
import { transliterateSlug } from '../utils/slug';
import {
  canAdminProject,
  canAdminWorkspace,
  currentWorkspace,
  getExplicitProjectRole,
  getProjectRole,
  getUser,
  getWorkspaceRole,
  logout,
  mutate,
  projectPath,
  pushToast,
  roleLabel,
  store,
  workspaceProjects,
} from '../store';

type SettingsTab = 'general' | 'workspace' | 'users' | 'api';

const route = useRoute();
const router = useRouter();

function resolveTab(raw: unknown): SettingsTab {
  if (raw === 'workspace' || raw === 'templates') return 'workspace';
  if (raw === 'users' || raw === 'members' || raw === 'accounts') return 'users';
  if (raw === 'api' || raw === 'tokens') return 'api';
  return 'general';
}

const activeTab = ref<SettingsTab>(resolveTab(route.query.tab));

watch(
  () => route.query.tab,
  (tab) => {
    if (tab) activeTab.value = resolveTab(tab);
  }
);

function selectTab(tab: SettingsTab) {
  activeTab.value = tab;
  router.replace({ path: '/settings', query: tab === 'general' ? {} : { tab } });
}

const state = computed(() => store.state!);
const ws = computed(() => currentWorkspace());
const wsProjects = computed(() => workspaceProjects());
const allWsProjects = computed(() =>
  ws.value
    ? state.value.allProjects
        .filter((p) => p.workspaceId === ws.value!.id)
        .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
    : []
);
const canAdminWs = computed(() => state.value.canAdminWorkspace);
const isWsOwner = computed(() => state.value.isWorkspaceOwner);

// --- Workspace edit & create ---
const wsEditName = ref('');
const newWsName = ref('');

watch(
  ws,
  (w) => {
    if (w) wsEditName.value = w.name;
  },
  { immediate: true }
);

async function saveWorkspace() {
  if (!ws.value || !canAdminWs.value) return;
  const clean = wsEditName.value.trim();
  if (!clean) {
    wsEditName.value = ws.value.name;
    return;
  }
  if (clean === ws.value.name) return;
  await mutate(
    `/api/ui/workspaces/${ws.value.id}`,
    'PATCH',
    { name: clean },
    locale.value === 'en' ? 'Workspace updated' : 'Пространство обновлено'
  );
}

async function createWorkspace() {
  if (!newWsName.value.trim()) return;
  const res = await mutate(
    '/api/ui/workspaces',
    'POST',
    { name: newWsName.value.trim() },
    locale.value === 'en' ? 'Workspace created' : 'Пространство создано'
  );
  if (res.ok) newWsName.value = '';
}

async function deleteWorkspace() {
  if (!ws.value) return;
  const msg =
    locale.value === 'en'
      ? `Delete workspace "${ws.value.name}" along with all projects and issues?`
      : `Удалить пространство «${ws.value.name}» вместе со всеми его проектами и задачами?`;
  if (!(await confirmDialog(msg))) return;
  const res = await mutate(
    `/api/ui/workspaces/${ws.value.id}`,
    'DELETE',
    undefined,
    locale.value === 'en' ? 'Workspace deleted' : 'Пространство удалено'
  );
  if (res.ok) router.push('/');
}

// --- Unified OrderHandle project ordering (ULT-2 + ULT-67) ---
const projectOrderBusy = ref(false);
const draggedProjectId = ref<string | null>(null);
const hoveredProject = ref<{ id: string; after: boolean } | null>(null);
const showCreateProjectForm = ref(false);
const showInviteForm = ref(false);
const showIssueTokenForm = ref(false);

async function saveProjectOrder(ids: string[]) {
  if (!ws.value || !canAdminWs.value || projectOrderBusy.value) return;
  projectOrderBusy.value = true;
  try {
    await mutate(
      `/api/ui/workspaces/${ws.value.id}/projects/reorder`,
      'POST',
      { projectIds: ids },
      locale.value === 'en' ? 'Project order saved' : 'Порядок проектов сохранён'
    );
  } finally {
    projectOrderBusy.value = false;
  }
}

function moveProjectOrder(projectId: string, direction: -1 | 1) {
  const ids = allWsProjects.value.map((p) => p.id);
  const idx = ids.indexOf(projectId);
  const target = idx + direction;
  if (idx < 0 || target < 0 || target >= ids.length) return;
  ids.splice(idx, 1);
  ids.splice(target, 0, projectId);
  void saveProjectOrder(ids);
}

function clearProjectDrag() {
  draggedProjectId.value = null;
  hoveredProject.value = null;
}

function startProjectDrag(projectId: string, e: DragEvent) {
  if (!canAdminWs.value || projectOrderBusy.value) {
    e.preventDefault();
    return;
  }
  clearProjectDrag();
  draggedProjectId.value = projectId;
  if (e.dataTransfer) {
    e.dataTransfer.effectAllowed = 'move';
    e.dataTransfer.setData('text/plain', projectId);
  }
}

function projectDropAfter(e: DragEvent) {
  const bounds = (e.currentTarget as HTMLElement).getBoundingClientRect();
  return e.clientY >= bounds.top + bounds.height / 2;
}

function onProjectDragOver(targetId: string, e: DragEvent) {
  if (!draggedProjectId.value) return;
  if (draggedProjectId.value === targetId) {
    hoveredProject.value = null;
    return;
  }
  e.preventDefault();
  if (e.dataTransfer) e.dataTransfer.dropEffect = 'move';
  hoveredProject.value = { id: targetId, after: projectDropAfter(e) };
}

function onProjectDragLeave(targetId: string, e: DragEvent) {
  if (
    hoveredProject.value?.id !== targetId ||
    (e.relatedTarget instanceof Node && (e.currentTarget as HTMLElement).contains(e.relatedTarget))
  ) {
    return;
  }
  hoveredProject.value = null;
}

async function onProjectDrop(targetId: string, e: DragEvent) {
  const draggedId = draggedProjectId.value;
  if (!draggedId) return;
  e.preventDefault();
  const after = projectDropAfter(e);
  clearProjectDrag();
  if (draggedId === targetId) return;

  const ids = allWsProjects.value.map((p) => p.id);
  const fromIdx = ids.indexOf(draggedId);
  if (fromIdx < 0) return;
  ids.splice(fromIdx, 1);
  const anchor = ids.indexOf(targetId);
  if (anchor < 0) return;
  const insertionIndex = anchor + (after ? 1 : 0);
  if (insertionIndex === fromIdx) return;
  ids.splice(insertionIndex, 0, draggedId);
  await saveProjectOrder(ids);
}

function toggleTokenProject(projectId: string) {
  const idx = selectedTokenProjects.value.indexOf(projectId);
  if (idx >= 0) selectedTokenProjects.value.splice(idx, 1);
  else selectedTokenProjects.value.push(projectId);
}

// --- Create Project with auto-transliterated Slug (ULT-7) ---
const projectForm = reactive({
  name: '',
  key: '',
  slug: '',
  templateId: '',
  description: '',
  isPrivate: false,
});
const slugManuallyEdited = ref(false);

watch(
  () => ws.value?.id,
  () => {
    projectForm.templateId = ws.value?.templates[0]?.id || '';
  },
  { immediate: true }
);

watch(
  () => projectForm.name,
  (val) => {
    if (!slugManuallyEdited.value) {
      projectForm.slug = transliterateSlug(val);
    }
  }
);

function onProjectSlugInput(e: Event) {
  const val = (e.target as HTMLInputElement).value;
  slugManuallyEdited.value = val.trim().length > 0;
  projectForm.slug = val;
}

const templateOptions = computed(() =>
  (ws.value?.templates || []).map((tpl) => ({ value: tpl.id, label: tpl.name }))
);

const showCreateTplForm = ref(false);
const createTplForm = reactive({ name: '', description: '', baseTemplateId: '__blank' });
const editingTplId = ref<string | null>(null);

const createTplBaseOptions = computed(() => [
  { value: '__blank', label: locale.value === 'en' ? 'Blank template (from scratch)' : 'Пустой шаблон (с нуля)' },
  ...templateOptions.value,
]);

async function createWorkspaceTemplate() {
  if (!ws.value || !createTplForm.name.trim()) return;
  const res = await mutate<{ id?: string }>(
    `/api/ui/workspaces/${ws.value.id}/templates`,
    'POST',
    {
      name: createTplForm.name.trim(),
      description: createTplForm.description.trim(),
      baseTemplateId: createTplForm.baseTemplateId || '__blank',
    },
    locale.value === 'en' ? 'Template created' : 'Шаблон проекта создан'
  );
  if (res.ok) {
    createTplForm.name = '';
    createTplForm.description = '';
    showCreateTplForm.value = false;
    if (res.data?.id) editingTplId.value = res.data.id;
  }
}

async function deleteWorkspaceTemplate(tpl: { id: string; name: string }) {
  if (!ws.value) return;
  const ok = await confirmDialog(
    locale.value === 'en' ? `Delete project template "${tpl.name}"?` : `Удалить шаблон проекта «${tpl.name}»?`
  );
  if (!ok) return;
  if (editingTplId.value === tpl.id) editingTplId.value = null;
  await mutate(
    `/api/ui/workspaces/${ws.value.id}/templates/${encodeURIComponent(tpl.id)}`,
    'DELETE',
    undefined,
    locale.value === 'en' ? 'Template deleted' : 'Шаблон удалён'
  );
}

async function createProject() {
  if (!ws.value || !projectForm.name.trim() || !projectForm.key.trim()) return;
  const tplId = projectForm.templateId || ws.value.templates[0]?.id || '';
  const res = await mutate<{ id: string }>(
    `/api/ui/workspaces/${ws.value.id}/projects`,
    'POST',
    { ...projectForm, slug: projectForm.slug.trim() || undefined, templateId: tplId },
    locale.value === 'en'
      ? `Project ${projectForm.key.toUpperCase()} created`
      : `Создан проект ${projectForm.key.toUpperCase()}`
  );
  if (res.ok && res.data?.id) {
    showCreateProjectForm.value = false;
    projectForm.name = '';
    projectForm.key = '';
    projectForm.slug = '';
    projectForm.description = '';
    projectForm.isPrivate = false;
    slugManuallyEdited.value = false;
    router.push(projectPath(res.data.id, 'boards'));
  }
}

async function deleteProject(projId: string, key: string, name: string) {
  const msg =
    locale.value === 'en'
      ? `Delete project ${key} "${name}" with all issues, boards, and canvases?`
      : `Удалить проект ${key} «${name}» вместе со всеми задачами, досками и холстами?`;
  if (!(await confirmDialog(msg))) return;
  await mutate(
    `/api/ui/projects/${projId}`,
    'DELETE',
    undefined,
    locale.value === 'en' ? 'Project deleted' : 'Проект удалён'
  );
}

// --- Members, Ownership Transfer (ULT-10) & Invitations (ULT-9) ---
const memberWsRoleOptions = computed(() => [
  { value: 'workspace_admin', label: roleLabel('workspace_admin'), disabled: !isWsOwner.value },
  { value: 'member', label: roleLabel('member') },
  { value: 'viewer', label: roleLabel('viewer') },
]);

const usersScopeFilter = ref<'all' | 'members'>('all');
const userSearchQuery = ref('');
const showAddAccountForm = ref(false);

const workspaceMemberCount = computed(() => {
  if (!ws.value) return 0;
  return state.value.users.filter((u) => !!getWorkspaceRole(u.id, ws.value!.id)).length;
});

const filteredUsers = computed(() => {
  const q = userSearchQuery.value.trim().toLowerCase();
  return state.value.users.filter((u) => {
    if (usersScopeFilter.value === 'members' && ws.value && !getWorkspaceRole(u.id, ws.value.id)) {
      return false;
    }
    if (!q) return true;
    return (
      u.name.toLowerCase().includes(q) ||
      u.handle.toLowerCase().includes(q) ||
      u.email.toLowerCase().includes(q) ||
      (u.title || '').toLowerCase().includes(q)
    );
  });
});

const ownershipCandidateId = ref('');
const ownershipCandidates = computed(() => {
  if (!ws.value) return [];
  return ws.value.members
    .filter((m) => m.userId !== ws.value!.ownerId)
    .map((m) => {
      const u = getUser(m.userId);
      return u && u.enabled ? { value: u.id, label: `${u.name} (@${u.handle})` } : null;
    })
    .filter((item): item is { value: string; label: string } => item !== null);
});

async function onTransferOwnership() {
  if (!ws.value || !ownershipCandidateId.value) return;
  const target = getUser(ownershipCandidateId.value);
  const confirmMsg =
    locale.value === 'en'
      ? `Transfer ownership of "${ws.value.name}" to ${target?.name || 'selected user'}? You will become Workspace Admin.`
      : `Передать владение пространством «${ws.value.name}» пользователю ${target?.name || ''}? Вы останетесь администратором.`;
  if (
    !(await confirmDialog({
      title: t('settings.ownershipTitle'),
      message: confirmMsg,
      confirmLabel: t('settings.ownershipBtn'),
      danger: true,
    }))
  ) {
    return;
  }
  const res = await mutate(
    `/api/ui/workspaces/${ws.value.id}/transfer-ownership`,
    'POST',
    { newOwnerUserId: ownershipCandidateId.value },
    locale.value === 'en' ? 'Workspace ownership transferred' : 'Владение пространством передано'
  );
  if (res.ok) ownershipCandidateId.value = '';
}

const inviteForm = reactive({
  email: '',
  role: 'member',
  expiresInDays: 7,
});

const workspaceInvitations = computed(() => state.value.invitations || []);

function inviteLink(token: string) {
  return `${window.location.origin}/invitations/${token}`;
}

function invitationStatusBadge(inv: { status: string; expiresAt: string }) {
  if (inv.status === 'accepted') return { label: t('settings.invStatusAccepted'), cls: 'badge-success' };
  if (inv.status === 'revoked') return { label: t('settings.invStatusRevoked'), cls: 'badge-danger' };
  if (new Date(inv.expiresAt).getTime() < Date.now()) {
    return { label: t('settings.invStatusExpired'), cls: 'badge-warning' };
  }
  return { label: t('settings.invStatusPending'), cls: 'badge-accent' };
}

async function onCreateInvitation() {
  if (!ws.value || !inviteForm.email.trim()) return;
  const res = await mutate<{ token: string }>(
    `/api/ui/workspaces/${ws.value.id}/invitations`,
    'POST',
    { ...inviteForm },
    locale.value === 'en' ? 'Invitation created' : 'Приглашение создано'
  );
  if (res.ok) {
    showInviteForm.value = false;
    inviteForm.email = '';
    inviteForm.role = 'member';
    inviteForm.expiresInDays = 7;
    if (res.data?.token) {
      await copyText(inviteLink(res.data.token), locale.value === 'en' ? 'Invite link copied' : 'Ссылка-приглашение скопирована');
    }
  }
}

async function onRevokeInvitation(invitationId: string) {
  if (!ws.value) return;
  await mutate(
    `/api/ui/workspaces/${ws.value.id}/invitations/${invitationId}/revoke`,
    'POST',
    undefined,
    locale.value === 'en' ? 'Invitation revoked' : 'Приглашение отозвано'
  );
}

// --- Accounts & Permissions Matrix ---
const editingUserId = ref<string | null>(null);
const editingUser = computed(() =>
  editingUserId.value ? state.value.users.find((u) => u.id === editingUserId.value) || null : null
);

const editForm = reactive({
  name: '',
  email: '',
  title: '',
  newPassword: '',
  enabled: true,
});

watch(
  editingUser,
  (u) => {
    if (!u) return;
    editForm.name = u.name;
    editForm.email = u.email;
    editForm.title = u.title;
    editForm.newPassword = '';
    editForm.enabled = u.enabled;
  },
  { immediate: true }
);

const createForm = reactive({
  name: '',
  handle: '',
  email: '',
  title: '',
  password: '',
  workspaceRole: 'member',
});

const wsRoleOptions = computed(() => [
  { value: '', label: t('role.none') },
  { value: 'workspace_admin', label: roleLabel('workspace_admin'), disabled: !isWsOwner.value },
  { value: 'member', label: roleLabel('member') },
  { value: 'viewer', label: roleLabel('viewer') },
]);

const createRoleOptions = computed(() => [
  { value: 'member', label: roleLabel('member') },
  { value: 'viewer', label: roleLabel('viewer') },
  { value: 'workspace_admin', label: roleLabel('workspace_admin'), disabled: !isWsOwner.value },
]);

function wsRoleOptionsFor(workspaceId: string) {
  const owner = getWorkspaceRole(state.value.currentUser.id, workspaceId) === 'workspace_owner';
  return [
    { value: '', label: t('role.none') },
    { value: 'workspace_admin', label: roleLabel('workspace_admin'), disabled: !owner },
    { value: 'member', label: roleLabel('member') },
    { value: 'viewer', label: roleLabel('viewer') },
  ];
}

function projectRoleOptions(isPrivate: boolean) {
  return [
    { value: '', label: isPrivate ? t('role.none') : t('role.inherit') },
    { value: 'project_admin', label: roleLabel('project_admin') },
    { value: 'member', label: roleLabel('member') },
    { value: 'viewer', label: roleLabel('viewer') },
  ];
}

async function onCreateAccount() {
  const res = await mutate<{ id: string }>(
    '/api/ui/accounts',
    'POST',
    { ...createForm },
    locale.value === 'en' ? `Account @${createForm.handle} created` : `Создана УЗ @${createForm.handle}`
  );
  if (res.ok) {
    if (res.data?.id) editingUserId.value = res.data.id;
    showAddAccountForm.value = false;
    createForm.name = '';
    createForm.handle = '';
    createForm.email = '';
    createForm.title = '';
    createForm.password = '';
    createForm.workspaceRole = 'member';
  }
}

async function onUpdateAccount() {
  if (!editingUser.value) return;
  const res = await mutate(
    `/api/ui/accounts/${editingUser.value.id}`,
    'PUT',
    {
      name: editForm.name,
      email: editForm.email,
      title: editForm.title,
      newPassword: editForm.newPassword || null,
      enabled: editForm.enabled,
    },
    locale.value === 'en' ? 'Account updated' : 'Учётная запись обновлена'
  );
  if (res.ok) editForm.newPassword = '';
}

async function onSetWsRole(userId: string, workspaceId: string, role: string) {
  await mutate(
    `/api/ui/accounts/${userId}/workspace-access`,
    'PUT',
    { workspaceId, role },
    locale.value === 'en' ? 'Workspace access updated' : 'Права в пространстве обновлены'
  );
}

async function onSetProjectRole(userId: string, projectId: string, role: string) {
  await mutate(
    `/api/ui/accounts/${userId}/project-access`,
    'PUT',
    { projectId, role },
    locale.value === 'en' ? 'Project access updated' : 'Права в проекте обновлены'
  );
}

function isOwnerAnywhere(userId: string): boolean {
  return state.value.allWorkspaces.some((w) => w.ownerId === userId);
}

async function onDeleteAccount(userId: string, handle: string) {
  const msg = locale.value === 'en' ? `Delete account @${handle}?` : `Удалить учётную запись @${handle}?`;
  if (!(await confirmDialog(msg))) return;
  const res = await mutate(
    `/api/ui/accounts/${userId}`,
    'DELETE',
    undefined,
    locale.value === 'en' ? `Account @${handle} deleted` : `Учётная запись @${handle} удалена`
  );
  if (res.ok && editingUserId.value === userId) {
    editingUserId.value = null;
  }
}

// --- API & MCP Tokens ---
const lastIssuedToken = ref<{ name: string; channel: string; value: string; projectIds?: string[] | null } | null>(null);
const revealedTokens = reactive<Record<string, boolean>>({});
const tokenProjects = computed(() => (state.value?.projects || []).filter((project) => project.workspaceId === ws.value?.id));
const restrictTokenProjects = ref(false);
const selectedTokenProjects = ref<string[]>([]);
watch(() => ws.value?.id, () => { selectedTokenProjects.value = []; restrictTokenProjects.value = false; });
const tokenForm = reactive({
  name: '',
  channel: 'REST API',
  profile: 'scoped_workspace',
  expiresInDays: 30,
});

const channelOptions = [
  { value: 'REST API', label: 'REST API' },
  { value: 'MCP', label: 'MCP' },
];

const profileOptions = computed(() => [
  { value: 'read_only', label: locale.value === 'en' ? 'Read only' : 'Только чтение' },
  { value: 'scoped_workspace', label: locale.value === 'en' ? 'Workspace (read/write)' : 'Рабочий (чтение и запись)' },
  { value: 'admin', label: locale.value === 'en' ? 'Administrative' : 'Административный', disabled: !canAdminWs.value },
]);

const mcpEndpointUrl = computed(() => `${window.location.origin}/mcp`);
const mcpClientConfigJson = computed(() => {
  const tokenVal =
    lastIssuedToken.value?.channel === 'MCP'
      ? lastIssuedToken.value.value
      : '<INSERT_MCP_JWT_TOKEN>';
  return JSON.stringify(
    {
      mcpServers: {
        ultasker: {
          url: mcpEndpointUrl.value,
          headers: {
            Authorization: `Bearer ${tokenVal}`,
          },
        },
      },
    },
    null,
    2
  );
});

async function issueToken() {
  if (!ws.value || !tokenForm.name.trim()) return;
  const projectIds = restrictTokenProjects.value ? [...selectedTokenProjects.value] : undefined;
  const res = await mutate<{ name: string; channel: string; tokenValue: string; projectIds?: string[] | null }>(
    `/api/ui/workspaces/${ws.value.id}/tokens`,
    'POST',
    { ...tokenForm, projectIds },
    locale.value === 'en' ? 'Token issued' : 'Токен выпущен'
  );
  if (res.ok) {
    if (res.data?.tokenValue) {
      lastIssuedToken.value = {
        name: res.data.name,
        channel: res.data.channel,
        value: res.data.tokenValue,
        projectIds: res.data.projectIds ?? projectIds ?? null,
      };
    }
    tokenForm.name = '';
    selectedTokenProjects.value = [];
    restrictTokenProjects.value = false;
    showIssueTokenForm.value = false;
  }
}

function buildEnvContent(token?: {
  name?: string;
  channel?: string;
  tokenValue?: string;
  projectIds?: string[] | null;
}) {
  const origin = window.location.origin;
  const activeWs = ws.value;
  const tokenVal = token?.tokenValue || '';
  const channel = token?.channel || '';
  const scopedProjects = token?.projectIds?.length
    ? tokenProjects.value.filter((p) => token.projectIds!.includes(p.id))
    : tokenProjects.value;
  const lines = [
    '# ULTasker integration configuration',
    ...(token?.name ? [`# Token: ${token.name}${channel ? ` (${channel})` : ''}`] : []),
    `ULTASKER_URL=${origin}`,
    `ULTASKER_API_URL=${origin}/api/v1`,
    `ULTASKER_MCP_URL=${origin}/mcp`,
    ...(activeWs ? [`ULTASKER_WORKSPACE_ID=${activeWs.id}`, `ULTASKER_WORKSPACE_SLUG=${activeWs.slug}`] : []),
    ...(scopedProjects.length === 1
      ? [`ULTASKER_PROJECT_ID=${scopedProjects[0].id}`, `ULTASKER_PROJECT_KEY=${scopedProjects[0].key}`]
      : scopedProjects.length > 1
        ? [`# Available projects: ${scopedProjects.map((p) => `${p.key}=${p.id}`).join(', ')}`]
        : []),
    `ULTASKER_TOKEN=${tokenVal || '<INSERT_ULTASKER_JWT_TOKEN>'}`,
    ...(channel === 'MCP' && tokenVal
      ? [`ULTASKER_MCP_TOKEN=${tokenVal}`]
      : channel === 'REST API' && tokenVal
        ? [`ULTASKER_API_TOKEN=${tokenVal}`]
        : []),
    '',
  ];
  return lines.join('\n');
}

function preferredEnvToken(channel?: 'MCP' | 'REST API') {
  if (lastIssuedToken.value && (!channel || lastIssuedToken.value.channel === channel)) {
    return {
      name: lastIssuedToken.value.name,
      channel: lastIssuedToken.value.channel,
      tokenValue: lastIssuedToken.value.value,
      projectIds: lastIssuedToken.value.projectIds,
    };
  }
  const active = state.value.tokens.find(
    (tok) => !tok.revoked && tok.tokenValue && (!channel || tok.channel === channel)
  );
  if (active) {
    return {
      name: active.name,
      channel: active.channel,
      tokenValue: active.tokenValue,
      projectIds: active.projectIds,
    };
  }
  return channel ? { channel } : undefined;
}

function downloadEnvFile(token?: {
  name?: string;
  channel?: string;
  tokenValue?: string;
  projectIds?: string[] | null;
}) {
  const content = buildEnvContent(token);
  const blob = new Blob([content], { type: 'application/octet-stream' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = '.env';
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  URL.revokeObjectURL(url);
  pushToast('success', locale.value === 'en' ? '.env file downloaded' : 'Файл .env скачан');
}

async function copyText(value: string, toastTitle: string) {
  if (!value) return;
  try {
    await navigator.clipboard.writeText(value);
    pushToast('success', toastTitle);
  } catch {
    pushToast('info', t('common.copy'));
  }
}

function maskToken(value: string): string {
  if (!value) return '—';
  if (value.length <= 24) return value;
  return `${value.slice(0, 14)}…${value.slice(-8)}`;
}

async function revokeToken(id: string) {
  await mutate(`/api/ui/tokens/${id}/revoke`, 'POST', undefined, locale.value === 'en' ? 'Token revoked' : 'Токен отозван');
}

async function deleteToken(id: string, name: string) {
  const msg = locale.value === 'en' ? `Delete JWT token "${name}"?` : `Удалить JWT-токен «${name}»?`;
  if (!(await confirmDialog(msg))) return;
  await mutate(`/api/ui/tokens/${id}`, 'DELETE', undefined, locale.value === 'en' ? 'Token deleted' : 'Токен удалён');
}

async function onLogout() {
  await logout();
  router.push('/login?logout=true');
}
</script>

<template>
  <section class="settings-page">
    <header class="view-topbar">
      <div class="topbar-left">
        <Settings :size="14" style="color:var(--text-secondary);flex-shrink:0" />
        <span class="view-title">{{ t('settings.title') }}</span>
        <span v-if="ws" class="badge">{{ ws.name }}</span>
        <span class="v-sep"></span>
        <div class="tab-strip">
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'general' }" @click="selectTab('general')">
            <SlidersHorizontal :size="12" />
            <span>{{ t('settings.tabGeneral') }}</span>
          </button>
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'workspace' }" @click="selectTab('workspace')">
            <Building2 :size="12" />
            <span>{{ t('settings.tabWorkspace') }}</span>
          </button>
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'users' }" @click="selectTab('users')">
            <Users :size="12" />
            <span>{{ t('settings.tabUsers') }} ({{ state.users.length }})</span>
          </button>
          <button type="button" class="strip-tab" :class="{ active: activeTab === 'api' }" @click="selectTab('api')">
            <KeyRound :size="12" />
            <span>{{ t('settings.tabApi') }}</span>
          </button>
        </div>
      </div>
    </header>

    <div class="settings-scroll">
      <!-- TAB 1: GENERAL (Theme, Language, Session) -->
      <template v-if="activeTab === 'general'">
        <section class="flat-section">
          <div class="sec-head-line"><span class="sec-label">{{ t('settings.themeTitle') }}</span></div>
          <div class="setting-row">
            <div class="setting-key">{{ t('settings.themeTitle') }}</div>
            <div class="setting-val">
              <div class="segmented">
                <button type="button" class="segmented-btn" :class="{ active: themeMode === 'system' }" @click="applyTheme('system')">
                  <Monitor :size="12" />
                  <span>{{ t('settings.themeSystem') }}</span>
                </button>
                <button type="button" class="segmented-btn" :class="{ active: themeMode === 'light' }" @click="applyTheme('light')">
                  <Sun :size="12" />
                  <span>{{ t('settings.themeLight') }}</span>
                </button>
                <button type="button" class="segmented-btn" :class="{ active: themeMode === 'dark' }" @click="applyTheme('dark')">
                  <Moon :size="12" />
                  <span>{{ t('settings.themeDark') }}</span>
                </button>
              </div>
            </div>
          </div>

          <div class="setting-row" style="margin-top:10px">
            <div class="setting-key">{{ t('settings.languageTitle') }}</div>
            <div class="setting-val">
              <div class="segmented">
                <button type="button" class="segmented-btn" :class="{ active: locale === 'ru' }" @click="setLocale('ru')">
                  <Globe :size="12" />
                  <span>{{ t('settings.langRu') }}</span>
                </button>
                <button type="button" class="segmented-btn" :class="{ active: locale === 'en' }" @click="setLocale('en')">
                  <Globe :size="12" />
                  <span>{{ t('settings.langEn') }}</span>
                </button>
              </div>
            </div>
          </div>
        </section>

        <section class="flat-section">
          <div class="sec-head-line"><span class="sec-label">{{ t('settings.sessionTitle') }}</span></div>
          <div class="setting-row">
            <div class="setting-key">{{ t('common.login') }}</div>
            <div class="setting-val" style="gap:8px;flex-wrap:wrap">
              <span style="font-weight:600">{{ state.currentUser.name }}</span>
              <span class="mono" style="color:var(--text-secondary)">@{{ state.currentUser.handle }}</span>
              <span class="mono" style="color:var(--text-muted)">{{ state.currentUser.email }}</span>
              <span v-if="ws" class="badge">{{ roleLabel(getWorkspaceRole(state.currentUser.id, ws.id)) }}</span>
              <button type="button" class="btn btn-sm" @click="onLogout">
                <LogOut :size="12" />
                <span>{{ t('nav.logout') }}</span>
              </button>
            </div>
          </div>

          <table v-if="wsProjects.length" class="data-table" style="margin-top:14px;max-width:720px">
            <thead>
              <tr>
                <th>{{ t('search.project') }}</th>
                <th style="width:140px">{{ locale === 'en' ? 'Visibility' : 'Видимость' }}</th>
                <th style="width:170px">{{ locale === 'en' ? 'Your access' : 'Доступ текущей сессии' }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="p in wsProjects" :key="p.id">
                <td>
                  <span class="mono" style="margin-right:6px;color:var(--text-secondary)">{{ p.key }}</span>
                  <span style="font-weight:500">{{ p.name }}</span>
                </td>
                <td>
                  <span class="badge" :class="{ 'badge-warning': p.isPrivate }">
                    {{ p.isPrivate ? (locale === 'en' ? 'Private' : 'Закрытый') : (locale === 'en' ? 'Public' : 'Открытый') }}
                  </span>
                </td>
                <td>
                  <span v-if="getProjectRole(state.currentUser.id, p.id)" class="badge badge-success">
                    {{ roleLabel(getProjectRole(state.currentUser.id, p.id)) }}
                  </span>
                  <span v-else class="badge badge-danger">{{ t('role.none') }}</span>
                </td>
              </tr>
            </tbody>
          </table>
        </section>
      </template>

      <!-- TAB 2: WORKSPACE & PROJECTS (with DnD project ordering ULT-2 & Slug ULT-7) -->
      <template v-else-if="activeTab === 'workspace'">
        <div v-if="ws" class="two-col-split" style="min-height:auto;border-bottom:1px solid var(--border-subtle)">
          <div class="split-pane">
            <div class="sec-head-line"><span class="sec-label">{{ t('settings.workspaceEditTitle') }}</span></div>
            <form style="display:flex;flex-direction:column;gap:8px" @submit.prevent="saveWorkspace">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }}</label>
                <input v-model="wsEditName" class="input" required :disabled="!canAdminWs" @blur="saveWorkspace" />
              </div>
              <div class="field-group">
                <label class="field-label">Slug</label>
                <input class="input mono" :value="ws.slug" disabled />
              </div>
              <div v-if="canAdminWs && isWsOwner" style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">
                <button type="button" class="btn btn-danger btn-sm" @click="deleteWorkspace">
                  <Trash2 :size="12" />
                  <span>{{ t('settings.workspaceDeleteBtn') }}</span>
                </button>
              </div>
            </form>
          </div>

          <div class="split-pane">
            <div class="sec-head-line"><span class="sec-label">{{ t('settings.workspaceCreateTitle') }}</span></div>
            <form style="display:flex;flex-direction:column;gap:8px" @submit.prevent="createWorkspace">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input v-model="newWsName" class="input" required :placeholder="t('modal.workspacePlaceholder')" />
              </div>
              <div>
                <button type="submit" class="btn btn-sm">{{ t('common.create') }}</button>
              </div>
            </form>
          </div>
        </div>

        <section v-if="ws" class="flat-section">
          <div class="sec-head-line" style="flex-wrap:wrap;gap:8px">
            <div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap">
              <span class="sec-label">{{ t('settings.projectsOrderTitle') }} ({{ allWsProjects.length }})</span>
              <span style="font-size:11.5px;color:var(--text-muted)">{{ t('settings.projectsOrderHint') }}</span>
            </div>
            <button
              v-if="canAdminWs"
              type="button"
              class="btn btn-sm"
              :class="{ 'btn-primary': !showCreateProjectForm }"
              @click="showCreateProjectForm = !showCreateProjectForm"
            >
              <Plus v-if="!showCreateProjectForm" :size="12" />
              <X v-else :size="12" />
              <span>{{ showCreateProjectForm ? t('common.close') : t('modal.createProject') }}</span>
            </button>
          </div>

          <form
            v-if="canAdminWs && showCreateProjectForm"
            class="settings-inline-card"
            style="margin-bottom:14px"
            @submit.prevent="createProject"
          >
            <div class="sec-head-line" style="margin-bottom:8px">
              <span class="sec-label">{{ t('settings.createProjectTitle') }}</span>
            </div>
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input v-model="projectForm.name" class="input" required :placeholder="t('modal.projectNamePlaceholder')" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('modal.projectKeyLabel') }} <span class="field-required">*</span></label>
                <input v-model="projectForm.key" class="input mono" required placeholder="KEY" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('common.slug') }}</label>
                <input
                  :value="projectForm.slug"
                  class="input mono"
                  placeholder="my-project"
                  @input="onProjectSlugInput"
                />
                <span style="font-size:10.5px;color:var(--text-muted)">{{ t('modal.projectSlugHint') }}</span>
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('common.template') }}</label>
                <ComboBox v-model="projectForm.templateId" :options="templateOptions" size="md" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('common.description') }}</label>
                <input v-model="projectForm.description" class="input" :placeholder="t('common.description')" />
              </div>
              <div class="field-group" style="justify-content:center">
                <label style="display:flex;align-items:center;gap:6px;font-size:12.5px">
                  <input v-model="projectForm.isPrivate" type="checkbox" />
                  <span>{{ t('nav.privateProject') }}</span>
                </label>
              </div>
            </div>
            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="showCreateProjectForm = false">{{ t('common.cancel') }}</button>
              <button type="submit" class="btn btn-primary btn-sm">{{ t('modal.createProject') }}</button>
            </div>
          </form>

          <table v-if="allWsProjects.length" class="data-table">
            <thead>
              <tr>
                <th v-if="canAdminWs" style="width:34px"></th>
                <th style="width:84px">{{ t('common.key') }}</th>
                <th>{{ t('common.name') }}</th>
                <th style="width:180px">Slug</th>
                <th style="width:115px">{{ locale === 'en' ? 'Visibility' : 'Видимость' }}</th>
                <th style="width:155px"></th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="p in allWsProjects"
                :key="p.id"
                :class="{
                  'order-dragging': draggedProjectId === p.id,
                  'order-before': hoveredProject?.id === p.id && !hoveredProject.after,
                  'order-after': hoveredProject?.id === p.id && hoveredProject.after,
                }"
                @dragover="onProjectDragOver(p.id, $event)"
                @dragleave="onProjectDragLeave(p.id, $event)"
                @drop.prevent="onProjectDrop(p.id, $event)"
              >
                <td v-if="canAdminWs" style="width:34px">
                  <OrderHandle
                    :label="p.name"
                    :busy="projectOrderBusy"
                    @start="(event) => startProjectDrag(p.id, event)"
                    @end="clearProjectDrag"
                    @move="(direction) => moveProjectOrder(p.id, direction)"
                  />
                </td>
                <td class="mono" style="font-weight:600;color:var(--text-secondary)">{{ p.key }}</td>
                <td>
                  <div style="font-weight:500">{{ p.name }}</div>
                  <div v-if="p.description" style="font-size:11.5px;color:var(--text-muted)">{{ p.description }}</div>
                </td>
                <td class="mono" style="font-size:11.5px;color:var(--text-secondary)">{{ p.slug || '—' }}</td>
                <td>
                  <span class="badge" :class="{ 'badge-warning': p.isPrivate }">
                    <Lock v-if="p.isPrivate" :size="10" />
                    {{ p.isPrivate ? (locale === 'en' ? 'Private' : 'Закрытый') : (locale === 'en' ? 'Public' : 'Открытый') }}
                  </span>
                </td>
                <td>
                  <div style="display:flex;align-items:center;gap:4px;justify-content:flex-end">
                    <RouterLink :to="projectPath(p.id, 'settings')" class="btn btn-sm">
                      <Settings :size="12" />
                      <span>{{ t('common.edit') }}</span>
                    </RouterLink>
                    <button
                      v-if="canAdminProject(p.id)"
                      type="button"
                      class="btn btn-danger btn-sm"
                      style="padding:0 6px"
                      :title="t('projSettings.deleteProject')"
                      @click="deleteProject(p.id, p.key, p.name)"
                    >
                      <Trash2 :size="12" />
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
          <div v-else class="empty-state" style="padding:18px 0">{{ t('settings.projectsEmpty') }}</div>
        </section>

        <section v-if="ws && canAdminWs" class="flat-section">
          <div class="sec-head-line">
            <span class="sec-label">{{ locale === 'en' ? 'Project templates' : 'Шаблоны проектов' }} ({{ ws.templates.length }})</span>
            <button
              type="button"
              class="btn btn-sm"
              :class="{ 'btn-primary': !showCreateTplForm }"
              @click="showCreateTplForm = !showCreateTplForm"
            >
              <Plus v-if="!showCreateTplForm" :size="12" />
              <X v-else :size="12" />
              <span>{{ showCreateTplForm ? t('common.close') : (locale === 'en' ? 'New template' : 'Новый шаблон') }}</span>
            </button>
          </div>

          <form v-if="showCreateTplForm" class="settings-inline-card" style="margin-bottom:12px" @submit.prevent="createWorkspaceTemplate">
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input v-model="createTplForm.name" class="input input-sm" required :placeholder="locale === 'en' ? 'Template name' : 'Название шаблона'" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Base template' : 'Основа шаблона' }}</label>
                <ComboBox v-model="createTplForm.baseTemplateId" :options="createTplBaseOptions" size="sm" />
              </div>
              <div class="field-group" style="grid-column:1 / -1">
                <label class="field-label">{{ t('common.description') }}</label>
                <input v-model="createTplForm.description" class="input input-sm" :placeholder="t('common.description')" />
              </div>
            </div>
            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="showCreateTplForm = false">{{ t('common.cancel') }}</button>
              <button type="submit" class="btn btn-primary btn-sm">{{ t('common.create') }}</button>
            </div>
          </form>

          <div class="settings-list">
            <div v-for="tpl in ws.templates" :key="tpl.id" class="sub-item-row" style="cursor:default;flex-wrap:wrap">
              <div style="flex:1;min-width:0">
                <div style="font-weight:600;display:flex;align-items:center;gap:6px;flex-wrap:wrap">
                  <span>{{ tpl.name }}</span>
                  <span class="badge mono">{{ tpl.statuses.length }} {{ locale === 'en' ? 'statuses' : 'статусов' }}</span>
                  <span class="badge mono">{{ tpl.issueTypes.length }} {{ locale === 'en' ? 'types' : 'типов' }}</span>
                  <span class="badge mono">{{ tpl.customFields.length }} {{ locale === 'en' ? 'fields' : 'полей' }}</span>
                </div>
                <div v-if="tpl.description" style="font-size:12px;color:var(--text-muted);margin-top:2px">{{ tpl.description }}</div>
              </div>
              <div style="display:flex;gap:4px">
                <button
                  type="button"
                  class="btn btn-sm"
                  :class="{ 'btn-primary': editingTplId === tpl.id }"
                  @click="editingTplId = editingTplId === tpl.id ? null : tpl.id"
                >
                  {{ editingTplId === tpl.id ? t('common.close') : (locale === 'en' ? 'Configure' : 'Настроить') }}
                </button>
                <button
                  v-if="ws.templates.length > 1"
                  type="button"
                  class="btn btn-danger btn-sm"
                  style="padding:0 6px"
                  @click="deleteWorkspaceTemplate(tpl)"
                >
                  <Trash2 :size="12" />
                </button>
              </div>
              <WorkspaceTemplateEditor
                v-if="editingTplId === tpl.id"
                :workspace-id="ws.id"
                :template="tpl"
                @close="editingTplId = null"
              />
            </div>
          </div>
        </section>

        <section v-if="!ws" class="flat-section">
          <div class="empty-state">
            <div style="font-weight:600;color:var(--text-primary)">{{ t('settings.workspaceCreateTitle') }}</div>
            <form style="display:flex;gap:6px;margin-top:8px" @submit.prevent="createWorkspace">
              <input v-model="newWsName" class="input input-sm" style="width:220px" required :placeholder="t('modal.workspacePlaceholder')" />
              <button type="submit" class="btn btn-primary btn-sm">{{ t('common.create') }}</button>
            </form>
          </div>
        </section>
      </template>

      <!-- TAB 3: UNIFIED USERS, ACCESS, INVITATIONS & OWNERSHIP (ULT-55) -->
      <template v-else-if="activeTab === 'users'">
        <section class="flat-section">
          <div class="sec-head-line" style="flex-wrap:wrap;gap:8px">
            <div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap">
              <span class="sec-label">{{ t('settings.tabUsers') }}</span>
              <div class="segmented">
                <button
                  type="button"
                  class="segmented-btn"
                  :class="{ active: usersScopeFilter === 'all' }"
                  @click="usersScopeFilter = 'all'"
                >
                  <span>{{ locale === 'en' ? 'All accounts' : 'Все учётные записи' }} ({{ state.users.length }})</span>
                </button>
                <button
                  v-if="ws"
                  type="button"
                  class="segmented-btn"
                  :class="{ active: usersScopeFilter === 'members' }"
                  @click="usersScopeFilter = 'members'"
                >
                  <span>{{ locale === 'en' ? 'Workspace members' : 'Участники пространства' }} ({{ workspaceMemberCount }})</span>
                </button>
              </div>
            </div>
            <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">
              <div class="search-input-wrap" style="width:200px">
                <Search :size="12" class="search-input-icon" />
                <input
                  v-model="userSearchQuery"
                  class="input input-sm"
                  style="padding-left:26px"
                  :placeholder="locale === 'en' ? 'Filter users...' : 'Поиск по имени или email...'"
                />
              </div>
              <button
                v-if="canAdminWs"
                type="button"
                class="btn btn-sm"
                :class="{ 'btn-primary': !showAddAccountForm }"
                @click="showAddAccountForm = !showAddAccountForm"
              >
                <Plus v-if="!showAddAccountForm" :size="12" />
                <X v-else :size="12" />
                <span>{{ showAddAccountForm ? t('common.close') : (locale === 'en' ? 'Add account' : 'Добавить учётную запись') }}</span>
              </button>
              <span v-else class="badge">{{ locale === 'en' ? 'Read only' : 'Только чтение' }}</span>
            </div>
          </div>

          <div v-if="canAdminWs && showAddAccountForm" class="settings-inline-card" style="margin-bottom:14px">
            <div class="sec-head-line" style="margin-bottom:10px">
              <span class="sec-label">{{ locale === 'en' ? 'New account' : 'Новая учётная запись' }}</span>
            </div>
            <form @submit.prevent="onCreateAccount">
              <div class="form-grid">
                <div class="field-group">
                  <label class="field-label">{{ t('auth.fullName') }} <span class="field-required">*</span></label>
                  <input v-model="createForm.name" class="input" required />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ t('common.login') }} <span class="field-required">*</span></label>
                  <input v-model="createForm.handle" class="input mono" required placeholder="username" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ t('common.email') }} <span class="field-required">*</span></label>
                  <input v-model="createForm.email" type="email" class="input" required placeholder="user@example.com" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ locale === 'en' ? 'Title' : 'Должность' }}</label>
                  <input v-model="createForm.title" class="input" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ t('common.password') }} <span class="field-required">*</span></label>
                  <input v-model="createForm.password" type="password" class="input" required minlength="4" placeholder="••••" />
                </div>
                <div class="field-group">
                  <label class="field-label">{{ t('common.role') }}</label>
                  <ComboBox v-model="createForm.workspaceRole" :options="createRoleOptions" size="md" />
                </div>
              </div>
              <div class="form-actions">
                <button type="button" class="btn btn-sm" @click="showAddAccountForm = false">{{ t('common.cancel') }}</button>
                <button type="submit" class="btn btn-primary btn-sm">{{ t('common.create') }}</button>
              </div>
            </form>
          </div>

          <table class="data-table">
            <thead>
              <tr>
                <th>{{ locale === 'en' ? 'User' : 'Пользователь' }}</th>
                <th style="width:130px">{{ t('common.login') }}</th>
                <th style="width:105px">{{ t('common.status') }}</th>
                <th style="width:220px">{{ locale === 'en' ? 'Workspace role' : 'Роль в пространстве' }}</th>
                <th style="width:155px"></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="u in filteredUsers" :key="u.id" :style="!u.enabled ? 'opacity:0.6' : ''">
                <td>
                  <div style="display:flex;align-items:center;gap:8px">
                    <span class="avatar" style="width:22px;height:22px">{{ u.initials }}</span>
                    <div>
                      <div style="font-weight:500">{{ u.name }}</div>
                      <div style="font-size:11px;color:var(--text-muted)">
                        {{ u.email }}{{ u.title ? ` · ${u.title}` : '' }}
                      </div>
                    </div>
                  </div>
                </td>
                <td class="mono" style="color:var(--text-secondary)">@{{ u.handle }}</td>
                <td>
                  <span v-if="u.enabled" class="badge badge-success">{{ locale === 'en' ? 'Active' : 'Активна' }}</span>
                  <span v-else class="badge badge-danger">{{ locale === 'en' ? 'Disabled' : 'Отключена' }}</span>
                </td>
                <td>
                  <span v-if="ws && getWorkspaceRole(u.id, ws.id) === 'workspace_owner'" class="badge badge-accent">
                    <Crown :size="11" />
                    <span>{{ roleLabel('workspace_owner') }}</span>
                  </span>
                  <ComboBox
                    v-else-if="ws"
                    :model-value="getWorkspaceRole(u.id, ws.id) || ''"
                    :options="wsRoleOptions"
                    size="sm"
                    :disabled="!canAdminWs"
                    @change="(val) => onSetWsRole(u.id, ws!.id, val)"
                  />
                  <span v-else class="badge">—</span>
                </td>
                <td>
                  <button
                    type="button"
                    class="btn btn-sm"
                    :class="{ 'btn-primary': editingUserId === u.id }"
                    @click="editingUserId = editingUserId === u.id ? null : u.id"
                  >
                    <Shield :size="12" />
                    <span>{{ locale === 'en' ? 'Profile & access' : 'Права и профиль' }}</span>
                  </button>
                </td>
              </tr>
              <tr v-if="!filteredUsers.length">
                <td colspan="5" style="text-align:center;color:var(--text-muted);padding:16px">
                  {{ locale === 'en' ? 'No users match the filter' : 'Нет пользователей по фильтру' }}
                </td>
              </tr>
            </tbody>
          </table>
        </section>

        <section v-if="editingUser" class="flat-section" style="background:var(--bg-sidebar)">
          <div class="sec-head-line">
            <span class="sec-label">{{ editingUser.name }} (@{{ editingUser.handle }})</span>
            <button type="button" class="btn btn-ghost btn-sm" @click="editingUserId = null">{{ t('common.close') }}</button>
          </div>

          <form style="margin-bottom:16px" @submit.prevent="onUpdateAccount">
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('auth.fullName') }}</label>
                <input v-model="editForm.name" class="input" required :disabled="!canAdminWs" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('common.email') }}</label>
                <input v-model="editForm.email" type="email" class="input" required :disabled="!canAdminWs" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Title' : 'Должность' }}</label>
                <input v-model="editForm.title" class="input" :disabled="!canAdminWs" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'New password (optional)' : 'Новый пароль (опционально)' }}</label>
                <input v-model="editForm.newPassword" type="password" class="input" placeholder="••••" :disabled="!canAdminWs" />
              </div>
            </div>

            <div v-if="canAdminWs" style="display:flex;align-items:center;justify-content:space-between;margin-top:10px;flex-wrap:wrap;gap:8px">
              <label style="display:flex;align-items:center;gap:6px;font-size:12.5px">
                <input v-model="editForm.enabled" type="checkbox" />
                <span>{{ locale === 'en' ? 'Account enabled' : 'Учётная запись активна' }}</span>
              </label>
              <div style="display:flex;align-items:center;gap:6px">
                <button
                  v-if="editingUser.id !== state.currentUser.id && !isOwnerAnywhere(editingUser.id)"
                  type="button"
                  class="btn btn-danger btn-sm"
                  @click="onDeleteAccount(editingUser.id, editingUser.handle)"
                >
                  <Trash2 :size="12" />
                  <span>{{ t('common.delete') }}</span>
                </button>
                <button type="submit" class="btn btn-primary btn-sm">{{ t('common.save') }}</button>
              </div>
            </div>
          </form>

          <div class="two-col-split" style="border:1px solid var(--border-subtle);background:var(--bg-panel)">
            <div class="split-pane">
              <div class="sec-head-line"><span class="sec-label">{{ locale === 'en' ? 'Workspace access' : 'Доступ к пространствам' }}</span></div>
              <table class="data-table">
                <thead>
                  <tr>
                    <th>{{ t('nav.workspace') }}</th>
                    <th style="width:190px">{{ t('common.role') }}</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="w in state.allWorkspaces" :key="w.id">
                    <td>
                      <div style="font-weight:500">{{ w.name }}</div>
                      <div class="mono" style="font-size:11px;color:var(--text-muted)">{{ w.slug }}</div>
                    </td>
                    <td>
                      <span v-if="getWorkspaceRole(editingUser.id, w.id) === 'workspace_owner'" class="badge badge-accent">
                        {{ roleLabel('workspace_owner') }}
                      </span>
                      <ComboBox
                        v-else
                        :model-value="getWorkspaceRole(editingUser.id, w.id) || ''"
                        :options="wsRoleOptionsFor(w.id)"
                        size="sm"
                        :disabled="!canAdminWorkspace(w.id)"
                        @change="(val) => onSetWsRole(editingUser!.id, w.id, val)"
                      />
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>

            <div class="split-pane">
              <div class="sec-head-line"><span class="sec-label">{{ locale === 'en' ? 'Project access' : 'Доступ к проектам' }}</span></div>
              <table class="data-table">
                <thead>
                  <tr>
                    <th>{{ t('search.project') }}</th>
                    <th style="width:205px">{{ t('common.role') }}</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="p in state.allProjects" :key="p.id">
                    <td>
                      <div style="display:flex;align-items:center;gap:5px">
                        <span class="mono" style="color:var(--text-secondary)">{{ p.key }}</span>
                        <span style="font-weight:500">{{ p.name }}</span>
                        <Lock v-if="p.isPrivate" :size="11" style="color:var(--warning-text)" />
                      </div>
                    </td>
                    <td>
                      <ComboBox
                        :model-value="getExplicitProjectRole(editingUser.id, p.id)"
                        :options="projectRoleOptions(p.isPrivate)"
                        size="sm"
                        :disabled="!canAdminProject(p.id) || !getWorkspaceRole(editingUser.id, p.workspaceId)"
                        @change="(val) => onSetProjectRole(editingUser!.id, p.id, val)"
                      />
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </section>

        <!-- Invitations (ULT-9 + ULT-63) -->
        <section v-if="ws && canAdminWs" class="flat-section">
          <div class="sec-head-line">
            <span class="sec-label" style="display:inline-flex;align-items:center;gap:6px">
              <Mail :size="12" />
              <span>{{ t('settings.invitationsTitle') }} ({{ workspaceInvitations.length }})</span>
            </span>
            <button
              type="button"
              class="btn btn-sm"
              :class="{ 'btn-primary': !showInviteForm }"
              @click="showInviteForm = !showInviteForm"
            >
              <Plus v-if="!showInviteForm" :size="12" />
              <X v-else :size="12" />
              <span>{{ showInviteForm ? t('common.close') : t('settings.invitationsCreate') }}</span>
            </button>
          </div>

          <form
            v-if="showInviteForm"
            class="settings-inline-card"
            style="margin-bottom:14px"
            @submit.prevent="onCreateInvitation"
          >
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('common.email') }} <span class="field-required">*</span></label>
                <input v-model="inviteForm.email" type="email" class="input" required placeholder="user@example.com" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('common.role') }}</label>
                <ComboBox v-model="inviteForm.role" :options="memberWsRoleOptions" size="md" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('settings.invitationsDays') }}</label>
                <input v-model.number="inviteForm.expiresInDays" type="number" min="1" max="90" class="input" />
              </div>
            </div>
            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="showInviteForm = false">{{ t('common.cancel') }}</button>
              <button type="submit" class="btn btn-primary btn-sm">{{ t('settings.invitationsCreate') }}</button>
            </div>
          </form>

          <table v-if="workspaceInvitations.length" class="data-table">
            <thead>
              <tr>
                <th>{{ t('common.email') }}</th>
                <th style="width:140px">{{ t('common.role') }}</th>
                <th style="width:110px">{{ t('common.status') }}</th>
                <th style="width:130px">{{ t('invite.expiresAt') }}</th>
                <th style="width:210px"></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="inv in workspaceInvitations" :key="inv.id">
                <td>
                  <div class="mono" style="font-size:12px">{{ inv.email }}</div>
                  <div style="font-size:11px;color:var(--text-muted)">
                    {{ t('invite.invitedBy') }}: {{ getUser(inv.invitedById)?.name || '—' }}
                  </div>
                </td>
                <td><span class="badge">{{ roleLabel(inv.role) }}</span></td>
                <td>
                  <span class="badge" :class="invitationStatusBadge(inv).cls">
                    {{ invitationStatusBadge(inv).label }}
                  </span>
                </td>
                <td class="mono" style="font-size:11.5px;color:var(--text-secondary)">
                  {{ inv.expiresAt.slice(0, 10) }}
                </td>
                <td>
                  <div style="display:flex;align-items:center;gap:4px">
                    <button
                      v-if="inv.status === 'pending'"
                      type="button"
                      class="btn btn-sm"
                      @click="copyText(inviteLink(inv.token), t('common.copied'))"
                    >
                      <Copy :size="12" />
                      <span>{{ t('settings.invitationsCopyLink') }}</span>
                    </button>
                    <button
                      v-if="inv.status === 'pending'"
                      type="button"
                      class="btn btn-danger btn-sm"
                      @click="onRevokeInvitation(inv.id)"
                    >
                      {{ t('common.revoke') }}
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
          <div v-else class="empty-state" style="padding:14px 0">{{ t('settings.invitationsEmpty') }}</div>
        </section>

        <!-- Transfer Ownership (ULT-10) -->
        <section v-if="ws && isWsOwner" class="flat-section" style="background:var(--bg-sidebar)">
          <div class="sec-head-line">
            <span class="sec-label" style="display:inline-flex;align-items:center;gap:6px">
              <Crown :size="12" />
              <span>{{ t('settings.ownershipTitle') }}</span>
            </span>
            <span class="badge">{{ t('settings.ownershipCurrent') }}: {{ getUser(ws.ownerId)?.name }}</span>
          </div>
          <p style="margin:0 0 10px;font-size:12px;color:var(--text-secondary)">{{ t('settings.ownershipDesc') }}</p>
          <div v-if="ownershipCandidates.length" style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;max-width:540px">
            <div style="flex:1;min-width:220px">
              <ComboBox
                v-model="ownershipCandidateId"
                :options="ownershipCandidates"
                :placeholder="t('settings.ownershipSelect')"
                size="md"
              />
            </div>
            <button
              type="button"
              class="btn btn-danger btn-sm"
              :disabled="!ownershipCandidateId"
              @click="onTransferOwnership"
            >
              <Crown :size="12" />
              <span>{{ t('settings.ownershipBtn') }}</span>
            </button>
          </div>
          <div v-else class="badge">{{ t('settings.ownershipNoCandidates') }}</div>
        </section>
      </template>

      <!-- TAB 5: API & MCP TOKENS -->
      <template v-else>
        <section v-if="lastIssuedToken" class="flat-section" style="background:var(--bg-sidebar)">
          <div class="sec-head-line">
            <span class="sec-label">JWT: {{ lastIssuedToken.name }}</span>
            <button type="button" class="btn btn-ghost btn-sm" @click="lastIssuedToken = null"><X :size="12" /></button>
          </div>
          <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">
            <code class="token-code-box mono">{{ lastIssuedToken.value }}</code>
            <button type="button" class="btn btn-primary btn-sm" @click="copyText(lastIssuedToken.value, t('common.copied'))">
              <Copy :size="12" />
              <span>{{ t('common.copy') }}</span>
            </button>
            <button
              type="button"
              class="btn btn-sm"
              @click="downloadEnvFile({ name: lastIssuedToken.name, channel: lastIssuedToken.channel, tokenValue: lastIssuedToken.value, projectIds: lastIssuedToken.projectIds })"
            >
              <Download :size="12" />
              <span>{{ locale === 'en' ? 'Download .env' : 'Скачать .env' }}</span>
            </button>
          </div>
        </section>

        <section class="flat-section">
          <div class="sec-head-line" style="flex-wrap:wrap;gap:8px">
            <span class="sec-label">{{ locale === 'en' ? 'JWT tokens' : 'JWT-токены' }} ({{ state.tokens.length }})</span>
            <div style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
              <button type="button" class="btn btn-sm" @click="downloadEnvFile(preferredEnvToken())">
                <Download :size="12" />
                <span>{{ locale === 'en' ? 'Download .env' : 'Скачать .env' }}</span>
              </button>
              <a href="/swagger-ui.html" target="_blank" rel="noopener" class="btn btn-sm">
                <ExternalLink :size="12" />
                <span>Swagger UI</span>
              </a>
              <a href="/v3/api-docs" target="_blank" rel="noopener" class="btn btn-sm mono">OpenAPI JSON</a>
              <button
                v-if="ws"
                type="button"
                class="btn btn-sm"
                :class="{ 'btn-primary': !showIssueTokenForm }"
                @click="showIssueTokenForm = !showIssueTokenForm"
              >
                <Plus v-if="!showIssueTokenForm" :size="12" />
                <X v-else :size="12" />
                <span>{{ showIssueTokenForm ? t('common.close') : (locale === 'en' ? 'Issue token' : 'Выпустить токен') }}</span>
              </button>
            </div>
          </div>

          <form
            v-if="ws && showIssueTokenForm"
            class="settings-inline-card"
            style="margin-bottom:14px"
            @submit.prevent="issueToken"
          >
            <div class="sec-head-line" style="margin-bottom:8px">
              <span class="sec-label">{{ locale === 'en' ? 'Issue new token' : 'Выпуск нового токена' }}</span>
            </div>
            <div class="form-grid">
              <div class="field-group">
                <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
                <input v-model="tokenForm.name" class="input" required />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Channel' : 'Канал' }}</label>
                <ComboBox v-model="tokenForm.channel" :options="channelOptions" size="md" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Profile' : 'Профиль' }}</label>
                <ComboBox v-model="tokenForm.profile" :options="profileOptions" size="md" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ t('settings.invitationsDays') }}</label>
                <input v-model.number="tokenForm.expiresInDays" type="number" min="1" max="365" class="input" />
              </div>
            </div>

            <div class="wf-card" style="margin-top:10px;padding:10px">
              <label style="display:inline-flex;align-items:center;gap:6px;font-size:12.5px;cursor:pointer">
                <input v-model="restrictTokenProjects" type="checkbox" />
                <span>{{ locale === 'en' ? 'Restrict to selected projects only' : 'Ограничить доступ только выбранными проектами' }}</span>
              </label>
              <div v-if="restrictTokenProjects" class="wf-chip-grid">
                <button
                  v-for="project in tokenProjects"
                  :key="project.id"
                  type="button"
                  class="wf-chip"
                  :class="{ active: selectedTokenProjects.includes(project.id) }"
                  @click="toggleTokenProject(project.id)"
                >
                  <Check v-if="selectedTokenProjects.includes(project.id)" :size="10" />
                  <span class="mono">{{ project.key }}</span>
                  <span>{{ project.name }}</span>
                </button>
              </div>
            </div>

            <div class="form-actions">
              <button type="button" class="btn btn-sm" @click="showIssueTokenForm = false">{{ t('common.cancel') }}</button>
              <button type="submit" class="btn btn-primary btn-sm" :disabled="restrictTokenProjects && !selectedTokenProjects.length">
                {{ t('common.create') }}
              </button>
            </div>
          </form>

          <table v-if="state.tokens.length" class="data-table">
            <thead>
              <tr>
                <th>{{ t('common.name') }}</th>
                <th>{{ locale === 'en' ? 'Token' : 'Токен' }}</th>
                <th style="width:95px">{{ locale === 'en' ? 'Channel' : 'Канал' }}</th>
                <th style="width:140px">{{ locale === 'en' ? 'Profile' : 'Профиль' }}</th>
                <th style="width:95px">{{ t('common.status') }}</th>
                <th style="width:215px"></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="tok in state.tokens" :key="tok.id">
                <td>
                  <div style="font-weight:500">{{ tok.name }}</div>
                  <div class="mono" style="font-size:11px;color:var(--text-muted)">{{ tok.operations.join(', ') }}</div>
                </td>
                <td style="max-width:260px">
                  <div v-if="tok.tokenValue" class="mono" style="font-size:11px;word-break:break-all;color:var(--text-secondary)">
                    {{ revealedTokens[tok.id] ? tok.tokenValue : maskToken(tok.tokenValue) }}
                  </div>
                  <span v-else style="color:var(--text-muted)">—</span>
                </td>
                <td class="mono">{{ tok.channel }}</td>
                <td>
                  <span class="badge">{{ tok.profile }}</span>
                  <div v-if="tok.projectIds" style="color:var(--text-muted)">
                    {{ tok.projectIds.map((id) => tokenProjects.find((project) => project.id === id)?.key).filter(Boolean).join(', ') || (locale === 'en' ? 'Restricted' : 'Ограничен') }}
                  </div>
                </td>
                <td>
                  <span class="badge" :class="tok.revoked ? 'badge-danger' : 'badge-success'">
                    {{ tok.revoked ? t('settings.invStatusRevoked') : (locale === 'en' ? 'Active' : 'Активен') }}
                  </span>
                </td>
                <td>
                  <div style="display:flex;align-items:center;gap:4px;justify-content:flex-end">
                    <button
                      v-if="tok.tokenValue"
                      type="button"
                      class="btn btn-sm"
                      style="padding:0 6px"
                      :title="revealedTokens[tok.id] ? (locale === 'en' ? 'Hide token' : 'Скрыть токен') : (locale === 'en' ? 'Show token' : 'Показать токен')"
                      @click="revealedTokens[tok.id] = !revealedTokens[tok.id]"
                    >
                      <EyeOff v-if="revealedTokens[tok.id]" :size="12" />
                      <Eye v-else :size="12" />
                    </button>
                    <button
                      v-if="tok.tokenValue"
                      type="button"
                      class="btn btn-sm"
                      style="padding:0 6px"
                      :title="t('common.copy')"
                      @click="copyText(tok.tokenValue, t('common.copied'))"
                    >
                      <Copy :size="12" />
                    </button>
                    <button
                      v-if="tok.tokenValue"
                      type="button"
                      class="btn btn-sm"
                      style="padding:0 6px"
                      :title="locale === 'en' ? 'Download .env' : 'Скачать .env'"
                      @click="downloadEnvFile(tok)"
                    >
                      <Download :size="12" />
                    </button>
                    <button v-if="!tok.revoked" type="button" class="btn btn-sm" @click="revokeToken(tok.id)">
                      {{ t('common.revoke') }}
                    </button>
                    <button
                      type="button"
                      class="btn btn-danger btn-sm"
                      style="padding:0 6px"
                      :title="t('common.delete')"
                      @click="deleteToken(tok.id, tok.name)"
                    >
                      <Trash2 :size="12" />
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
          <div v-else class="empty-state" style="padding:18px 0">
            {{ locale === 'en' ? 'No API or MCP tokens issued yet' : 'Токены API и MCP ещё не выпущены' }}
          </div>
        </section>

        <section class="flat-section">
          <div class="sec-head-line">
            <span class="sec-label">MCP (Streamable HTTP)</span>
            <div style="display:flex;align-items:center;gap:6px">
              <button type="button" class="btn btn-sm" @click="downloadEnvFile(preferredEnvToken('MCP'))">
                <Download :size="12" />
                <span>{{ locale === 'en' ? 'Download .env' : 'Скачать .env' }}</span>
              </button>
              <button type="button" class="btn btn-sm" @click="copyText(mcpClientConfigJson, t('common.copied'))">
                <Copy :size="12" />
                <span>{{ t('common.copy') }}</span>
              </button>
            </div>
          </div>
          <div style="display:flex;align-items:center;gap:8px;margin-bottom:8px;font-size:12px;color:var(--text-secondary)">
            <span>Endpoint:</span>
            <code class="mono" style="color:var(--text-primary)">{{ mcpEndpointUrl }}</code>
          </div>
          <pre class="token-code-box mono" style="margin:0;white-space:pre-wrap;overflow-x:auto">{{ mcpClientConfigJson }}</pre>
        </section>
      </template>
    </div>
  </section>
</template>
