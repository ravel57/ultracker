import { createRouter, createWebHistory } from 'vue-router';
import { bootstrapAuth, getProjectByRoute, projectPath, store, workspaceProjects } from './store';
import { flushActiveFields } from './utils/flushEdits';
import LoginView from './views/LoginView.vue';
import BoardView from './views/BoardView.vue';
import IssueDetailView from './views/IssueDetailView.vue';
import CanvasView from './views/CanvasView.vue';
import SearchView from './views/SearchView.vue';
import ProjectSettingsView from './views/ProjectSettingsView.vue';
import SettingsView from './views/SettingsView.vue';
import AcceptInvitationView from './views/AcceptInvitationView.vue';
import ErrorView from './views/ErrorView.vue';

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', name: 'login', component: LoginView, meta: { public: true } },
    {
      path: '/',
      redirect: () => {
        const s = store.state;
        if (!s) return '/login';
        const proj = workspaceProjects()[0] || s.projects[0];
        if (!proj) return '/settings?tab=workspace';
        const brd = s.boards
          .filter((b) => b.projectId === proj.id)
          .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))[0];
        return projectPath(proj.id, brd ? `boards/${brd.id}` : 'settings');
      },
    },
    { path: '/projects/:projectSlug/boards/:boardId?', name: 'board', component: BoardView },
    { path: '/issues/:issueKey', name: 'issue', component: IssueDetailView },
    { path: '/projects/:projectSlug/canvases/:canvasId?', name: 'canvas', component: CanvasView },
    { path: '/search', name: 'search', component: SearchView },
    { path: '/projects/:projectSlug/settings', name: 'project-settings', component: ProjectSettingsView },
    {
      path: '/workspace/settings',
      name: 'workspace-settings',
      redirect: (to) => {
        const qTab = String(to.query.tab || '');
        const mapped =
          qTab === 'tokens' ? 'api' : qTab === 'members' || qTab === 'accounts' || qTab === 'users' ? 'users' : 'workspace';
        return { path: '/settings', query: { tab: mapped } };
      },
    },
    { path: '/settings', name: 'settings', component: SettingsView },
    { path: '/invitations/:token', name: 'invitation', component: AcceptInvitationView },
    { path: '/error/:code?', name: 'error', component: ErrorView, meta: { public: true } },
    { path: '/:pathMatch(.*)*', name: 'not-found', component: ErrorView, props: { code: 404 }, meta: { public: true } },
  ],
});

router.beforeEach(async (to, from) => {
  if (from.matched.length > 0 && to.fullPath !== from.fullPath) {
    await flushActiveFields(false);
  }
  if (!store.initialized) {
    await bootstrapAuth();
  }
  if (!to.meta.public && !store.authenticated) {
    return { path: '/login', query: to.fullPath !== '/' ? { redirect: to.fullPath } : undefined };
  }
  if (to.path === '/login' && store.authenticated) {
    const redir = typeof to.query.redirect === 'string' ? to.query.redirect : '/';
    return redir.startsWith('/') ? redir : '/';
  }
  const parameter = to.params.projectSlug;
  if (typeof parameter === 'string') {
    const project = getProjectByRoute(parameter);
    if (to.name && project?.slug && parameter !== project.slug) {
      return { name: to.name, params: { ...to.params, projectSlug: project.slug }, query: to.query, hash: to.hash, replace: true };
    }
  }
  return true;
});
