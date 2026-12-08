<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  Bell,
  Kanban,
  Lock,
  LogOut,
  Menu,
  Plus,
  Search,
  Settings,
  Terminal,
  Workflow,
  X,
} from 'lucide-vue-next';
import ComboBox from './components/ComboBox.vue';
import ConfirmModal from './components/ConfirmModal.vue';
import { locale, t } from './i18n';
import { transliterateSlug } from './utils/slug';
import {
  currentWorkspace,
  dismissToast,
  getProjectByRoute,
  getWorkspaceRole,
  issuePath,
  logout,
  mutate,
  projectPath,
  roleLabel,
  store,
  workspaceProjects,
} from './store';

const route = useRoute();
const router = useRouter();

const state = computed(() => store.state);
const isLoginRoute = computed(() => route.path === '/login');
const activeWs = computed(() => currentWorkspace());
const projects = computed(() => workspaceProjects());
const selectedProjectId = computed(() => getProjectByRoute(String(route.params.projectSlug || ''))?.id);
const unreadCount = computed(() => (state.value?.notifications || []).filter((n) => !n.read).length);

const wsOptions = computed(() =>
  (state.value?.workspaces || []).map((w) => ({ value: w.id, label: w.name }))
);

const templateOptions = computed(() =>
  (activeWs.value?.templates || []).map((tpl) => ({ value: tpl.id, label: tpl.name }))
);

const createWsOpen = ref(false);
const createProjOpen = ref(false);
const mobileSidebarOpen = ref(false);

watch(() => route.fullPath, () => {
  mobileSidebarOpen.value = false;
});

const wsNameDraft = ref('');
const newProjForm = reactive({
  name: '',
  key: '',
  slug: '',
  templateId: '',
  description: '',
  isPrivate: false,
});
const newProjSlugEdited = ref(false);

watch(
  () => newProjForm.name,
  (val) => {
    if (!newProjSlugEdited.value) {
      newProjForm.slug = transliterateSlug(val);
    }
  }
);

function onNewProjSlugInput(e: Event) {
  const val = (e.target as HTMLInputElement).value;
  newProjSlugEdited.value = val.trim().length > 0;
  newProjForm.slug = val;
}

function openCreateWs() {
  wsNameDraft.value = '';
  createWsOpen.value = true;
}

function openCreateProject() {
  newProjForm.name = '';
  newProjForm.key = '';
  newProjForm.slug = '';
  newProjForm.templateId = activeWs.value?.templates[0]?.id || '';
  newProjForm.description = '';
  newProjForm.isPrivate = false;
  newProjSlugEdited.value = false;
  createProjOpen.value = true;
}

async function submitCreateWs() {
  if (!wsNameDraft.value.trim()) return;
  const res = await mutate(
    '/api/ui/workspaces',
    'POST',
    { name: wsNameDraft.value.trim() },
    locale.value === 'en' ? 'Workspace created' : 'Пространство создано'
  );
  if (res.ok) {
    createWsOpen.value = false;
    router.push('/settings?tab=workspace');
  }
}

async function submitCreateProject() {
  if (!activeWs.value || !newProjForm.name.trim() || !newProjForm.key.trim()) return;
  const tplId = newProjForm.templateId || activeWs.value.templates[0]?.id || '';
  const res = await mutate<{ id: string }>(
    `/api/ui/workspaces/${activeWs.value.id}/projects`,
    'POST',
    {
      ...newProjForm,
      slug: newProjForm.slug.trim() || undefined,
      templateId: tplId,
    },
    locale.value === 'en'
      ? `Project ${newProjForm.key.trim().toUpperCase()} created`
      : `Создан проект ${newProjForm.key.trim().toUpperCase()}`
  );
  if (res.ok && res.data?.id) {
    createProjOpen.value = false;
    router.push(projectPath(res.data.id, 'boards'));
  }
}

const currentRoleLabel = computed(() => {
  if (!state.value || !activeWs.value) return '';
  return roleLabel(getWorkspaceRole(state.value.currentUser.id, activeWs.value.id));
});

async function onSwitchWorkspace(wsId: string) {
  await mutate('/api/ui/session/workspace', 'POST', { workspaceId: wsId });
  const firstProj = workspaceProjects()[0];
  if (firstProj) {
    const brd = state.value?.boards.find((b) => b.projectId === firstProj.id);
    if (brd) router.push(projectPath(firstProj.id, `boards/${brd.id}`));
    else router.push(projectPath(firstProj.id, 'settings'));
  } else {
    router.push('/settings?tab=workspace');
  }
}

async function onLogout() {
  await logout();
  router.push('/login?logout=true');
}

async function openNotification(id: string) {
  await mutate(`/api/ui/notifications/${encodeURIComponent(id)}/read`, 'POST');
  store.notificationsOpen = false;
  const notification = state.value?.notifications.find((item) => item.id === id);
  if (notification?.accessible && notification.issueId) router.push(issuePath(notification.issueId));
}

async function markAllRead() {
  await mutate('/api/ui/notifications/read-all', 'POST');
}

function defaultBoardPath(projectId: string) {
  const brd = (state.value?.boards || [])
    .filter((b) => b.projectId === projectId)
    .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))[0];
  return projectPath(projectId, brd ? `boards/${brd.id}` : 'boards');
}

function defaultCanvasPath(projectId: string) {
  const cv = (state.value?.canvases || [])
    .filter((c) => c.projectId === projectId)
    .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))[0];
  return projectPath(projectId, cv ? `canvases/${cv.id}` : 'canvases');
}

function projectIssueCount(projectId: string): number {
  return (state.value?.issues || []).filter((i) => i.projectId === projectId && !i.archived).length;
}
</script>

<template>
  <!-- Login page (full-screen without sidebar chrome) -->
  <RouterView v-if="isLoginRoute || !store.authenticated || !state" />

  <!-- Authenticated application shell -->
  <div v-else class="app-shell">
    <!-- Mobile Topbar (ULT-4) -->
    <div class="mobile-topbar">
      <button
        type="button"
        class="btn btn-ghost btn-sm"
        :aria-label="t('nav.menu')"
        @click="mobileSidebarOpen = !mobileSidebarOpen"
      >
        <Menu :size="16" />
      </button>
      <div class="brand-row" style="flex:1;min-width:0">
        <Terminal :size="14" class="brand-icon" />
        <span class="brand-name" style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap">
          {{ activeWs?.name || 'ULTracker' }}
        </span>
      </div>
      <button
        type="button"
        class="btn btn-ghost btn-sm"
        :title="t('nav.notifications')"
        style="position:relative"
        @click="store.notificationsOpen = !store.notificationsOpen"
      >
        <Bell :size="15" />
        <span v-if="unreadCount > 0" class="unread-badge mono">{{ unreadCount }}</span>
      </button>
    </div>

    <div
      v-if="mobileSidebarOpen"
      class="sidebar-backdrop"
      @click="mobileSidebarOpen = false"
    ></div>

    <aside class="sidebar" :class="{ 'mobile-open': mobileSidebarOpen }">
      <div class="sidebar-brand" style="display:flex;align-items:center;justify-content:space-between">
        <div class="brand-row">
          <Terminal :size="15" class="brand-icon" />
          <span class="brand-name">ULTracker</span>
        </div>
        <button
          type="button"
          class="btn btn-ghost btn-sm mobile-close-btn"
          :aria-label="t('common.close')"
          @click="mobileSidebarOpen = false"
        >
          <X :size="14" />
        </button>
      </div>

      <div class="ws-picker" style="display:flex;align-items:center;gap:4px">
        <div style="flex:1;min-width:0">
          <ComboBox
            :model-value="state.currentWorkspaceId"
            :options="wsOptions"
            size="sm"
            @change="onSwitchWorkspace"
          />
        </div>
        <button
          type="button"
          class="btn btn-ghost btn-sm sidebar-create-button"
          :aria-label="t('nav.newWorkspace')"
          :title="t('nav.newWorkspace')"
          @click="openCreateWs"
        >
          <Plus :size="13" />
        </button>
      </div>

      <div class="sidebar-scroll">
        <div class="nav-group">
          <div class="nav-group-label project-group-heading">
            <span>{{ t('nav.workspace') }}</span>
            <RouterLink
              to="/settings"
              class="project-gear-btn"
              :class="{ active: route.name === 'settings' }"
              :title="t('nav.settings')"
              :aria-label="t('nav.settings')"
            >
              <Settings :size="12" />
            </RouterLink>
          </div>
          <RouterLink to="/search" class="nav-item" :class="{ active: route.name === 'search' }">
            <Search :size="14" />
            <span>{{ t('nav.search') }}</span>
          </RouterLink>
        </div>

        <div class="nav-group">
          <div class="nav-group-label project-group-heading">
            <span>{{ t('nav.projects') }}</span>
            <button
              v-if="state.canAdminWorkspace"
              type="button"
              class="btn btn-ghost btn-sm sidebar-create-button"
              :aria-label="t('nav.newProject')"
              :title="t('nav.newProject')"
              @click="openCreateProject"
            >
              <Plus :size="13" />
            </button>
          </div>
          <div v-for="proj in projects" :key="proj.id" class="project-block">
            <div class="project-head">
              <div class="project-title-line">
                <span class="project-key mono">{{ proj.key }}</span>
                <span class="project-name">{{ proj.name }}</span>
                <Lock v-if="proj.isPrivate" :size="11" class="lock-icon" :title="t('nav.privateProject')" />
              </div>
              <RouterLink
                :to="projectPath(proj.id, 'settings')"
                class="project-gear-btn"
                :class="{ active: route.name === 'project-settings' && selectedProjectId === proj.id }"
                :title="t('nav.projectSettings')"
              >
                <Settings :size="12" />
              </RouterLink>
            </div>

            <div class="project-sub">
              <RouterLink
                :to="defaultBoardPath(proj.id)"
                class="nav-item sub-item"
                :class="{ active: route.name === 'board' && selectedProjectId === proj.id }"
              >
                <Kanban :size="13" />
                <span>{{ t('nav.boards') }}</span>
                <span class="nav-count mono">{{ projectIssueCount(proj.id) }}</span>
              </RouterLink>
              <RouterLink
                :to="defaultCanvasPath(proj.id)"
                class="nav-item sub-item"
                :class="{ active: route.name === 'canvas' && selectedProjectId === proj.id }"
              >
                <Workflow :size="13" />
                <span>{{ t('nav.canvas') }}</span>
                <span class="nav-count mono">{{ state.canvases.filter((c) => c.projectId === proj.id).length }}</span>
              </RouterLink>
            </div>
          </div>
        </div>
      </div>

      <div class="sidebar-bottom">
        <div class="sidebar-user-foot">
          <div class="avatar">{{ state.currentUser.initials }}</div>
          <div class="user-meta">
            <div class="user-name">{{ state.currentUser.name }}</div>
            <div class="user-role">{{ currentRoleLabel }}</div>
          </div>
          <button
            type="button"
            class="btn btn-ghost btn-sm"
            style="width:24px;height:24px;padding:0;flex-shrink:0"
            :title="t('nav.logout')"
            @click="onLogout"
          >
            <LogOut :size="13" />
          </button>
        </div>
      </div>
    </aside>

    <main class="main-area">
      <RouterView />

      <!-- Top-right floating notification bell (desktop) -->
      <div class="topbar-bell-dock">
        <button
          type="button"
          class="bell-dock-btn"
          :title="t('nav.notifications')"
          @click="store.notificationsOpen = !store.notificationsOpen"
        >
          <Bell :size="15" />
          <span v-if="unreadCount > 0" class="unread-badge mono">{{ unreadCount }}</span>
        </button>
      </div>
    </main>

    <!-- Notifications Drawer -->
    <div
      v-if="store.notificationsOpen"
      class="drawer-backdrop"
      @click.self="store.notificationsOpen = false"
    >
      <div class="drawer-panel">
        <div class="drawer-header">
          <div style="display:flex;align-items:center;gap:6px">
            <Bell :size="14" />
            <span style="font-weight:600">{{ t('nav.notifications') }}</span>
            <span class="badge mono">{{ unreadCount }}</span>
          </div>
          <div style="display:flex;align-items:center;gap:6px">
            <button type="button" class="btn btn-ghost btn-sm" @click="markAllRead">{{ t('nav.markAllRead') }}</button>
            <button type="button" class="btn btn-ghost btn-sm" @click="store.notificationsOpen = false">
              <X :size="14" />
            </button>
          </div>
        </div>
        <div class="drawer-body">
          <div v-if="state.notifications.length === 0" class="empty-state">{{ t('nav.noNotifications') }}</div>
          <div
            v-for="n in state.notifications"
            :key="n.id"
            class="notif-row"
            :class="{ unread: !n.read, locked: !n.accessible }"
            @click="openNotification(n.id)"
          >
            <div style="display:flex;justify-content:space-between;align-items:center;gap:6px">
              <span class="mono" style="font-weight:600;font-size:11.5px;color:var(--accent-text)">
                {{ n.accessible ? n.issueKey : t('nav.restricted') }}
              </span>
              <span class="mono" style="font-size:10.5px;color:var(--text-muted)">
                {{ n.createdAt.slice(0, 10) }}
              </span>
            </div>
            <div style="font-weight:500;font-size:12.5px;margin-top:2px">{{ n.issueTitle }}</div>
            <div style="font-size:12px;color:var(--text-secondary);margin-top:2px">{{ n.preview }}</div>
          </div>
        </div>
      </div>
    </div>

    <!-- Top-right Toast Stack -->
    <div class="toast-stack">
      <div v-for="toast in store.toasts" :key="toast.id" class="toast" :class="toast.kind">
        <div style="flex:1;min-width:0">
          <div style="font-weight:600">{{ toast.title }}</div>
          <div v-if="toast.detail" style="font-size:12px;color:var(--text-secondary);margin-top:2px">{{ toast.detail }}</div>
        </div>
        <button type="button" class="btn btn-ghost btn-sm" style="height:20px;padding:0 5px" @click="dismissToast(toast.id)">
          ×
        </button>
      </div>
    </div>

    <!-- Create Workspace Modal -->
    <div v-if="createWsOpen" class="modal-backdrop" @click.self="createWsOpen = false">
      <div class="modal-box" style="max-width:400px">
        <div class="modal-head">
          <span>{{ t('modal.newWorkspace') }}</span>
          <button type="button" class="btn btn-ghost btn-sm" @click="createWsOpen = false"><X :size="14" /></button>
        </div>
        <form class="modal-body" @submit.prevent="submitCreateWs">
          <div class="field-group">
            <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
            <input v-model="wsNameDraft" class="input" required autofocus :placeholder="t('modal.workspacePlaceholder')" />
          </div>
          <div class="modal-foot">
            <button type="button" class="btn btn-sm" @click="createWsOpen = false">{{ t('common.cancel') }}</button>
            <button type="submit" class="btn btn-primary btn-sm">{{ t('common.create') }}</button>
          </div>
        </form>
      </div>
    </div>

    <!-- Create Project Modal (with auto-transliterated Slug ULT-7) -->
    <div v-if="createProjOpen" class="modal-backdrop" @click.self="createProjOpen = false">
      <div class="modal-box" style="max-width:480px">
        <div class="modal-head">
          <span>{{ t('modal.newProject') }}</span>
          <button type="button" class="btn btn-ghost btn-sm" @click="createProjOpen = false"><X :size="14" /></button>
        </div>
        <form class="modal-body" @submit.prevent="submitCreateProject">
          <div class="form-grid">
            <div class="field-group">
              <label class="field-label">{{ t('common.name') }} <span class="field-required">*</span></label>
              <input v-model="newProjForm.name" class="input" required autofocus :placeholder="t('modal.projectNamePlaceholder')" />
            </div>
            <div class="field-group">
              <label class="field-label">{{ t('modal.projectKeyLabel') }} <span class="field-required">*</span></label>
              <input v-model="newProjForm.key" class="input mono" required placeholder="KEY" />
            </div>
          </div>
          <div class="field-group">
            <label class="field-label">{{ t('common.slug') }}</label>
            <input
              :value="newProjForm.slug"
              class="input mono"
              placeholder="my-project"
              @input="onNewProjSlugInput"
            />
            <span style="font-size:10.5px;color:var(--text-muted)">{{ t('modal.projectSlugHint') }}</span>
          </div>
          <div class="field-group">
            <label class="field-label">{{ t('common.description') }}</label>
            <textarea v-model="newProjForm.description" class="textarea" rows="2" :placeholder="t('common.description')"></textarea>
          </div>
          <div class="field-group">
            <label class="field-label">{{ t('common.template') }}</label>
            <ComboBox v-model="newProjForm.templateId" :options="templateOptions" size="md" />
          </div>
          <label style="display:flex;align-items:center;gap:6px;font-size:12.5px">
            <input v-model="newProjForm.isPrivate" type="checkbox" />
            <span>{{ t('nav.privateProject') }}</span>
          </label>
          <div class="modal-foot">
            <button type="button" class="btn btn-sm" @click="createProjOpen = false">{{ t('common.cancel') }}</button>
            <button type="submit" class="btn btn-primary btn-sm">{{ t('modal.createProject') }}</button>
          </div>
        </form>
      </div>
    </div>

    <ConfirmModal />
  </div>
</template>
