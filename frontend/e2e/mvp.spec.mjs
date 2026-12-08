import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';

async function post(api, path, data) {
  const response = await api.post(path, { data });
  expect(response.ok(), path).toBeTruthy();
  const body = await response.json();
  expect(body.ok, path).toBe(true);
  return body.data ?? body;
}

test('board, issue, canvas and project visibility on a clean instance', async ({ browser, page }) => {
  const password = process.env.ULTRACKER_E2E_PASSWORD || randomUUID();
  await post(page.request, '/api/auth/setup', {
    name: 'Smoke owner', handle: 'smokeowner', email: 'owner@example.invalid', password, workspaceName: 'Smoke workspace',
  });
  const state = await (await page.request.get('/api/ui/state')).json();
  const workspaceId = state.currentWorkspaceId;
  async function project(name, isPrivate) {
    return await post(page.request, `/api/ui/workspaces/${workspaceId}/projects`, {
      name, key: name, templateId: 'tpl-software', isPrivate,
    });
  }
  const visible = await project('OPEN', false);
  const closed = await project('CLOSED', true);
  const issue = await post(page.request, '/api/ui/issues', {
    title: 'Move from queue', projectId: visible.id, typeId: 'type-task', assigneeId: state.currentUser.id, priorityId: 'pr-high',
  });
  const second = await post(page.request, '/api/ui/issues', { title: 'Second queued issue', projectId: visible.id, typeId: 'type-task' });
  const secret = await post(page.request, '/api/ui/issues', { title: 'Confidential sample', projectId: closed.id, typeId: 'type-task' });
  await post(page.request, '/api/ui/accounts', {
    workspaceId, name: 'Smoke viewer', handle: 'smokeviewer', email: 'viewer@example.invalid',
    password, workspaceRole: 'viewer',
  });
  const snapshots = await (await page.request.get('/api/ui/state')).json();
  const board = snapshots.boards.find((item) => item.projectId === visible.id);
  const canvas = await post(page.request, '/api/ui/canvases', { projectId: visible.id, name: 'Smoke canvas' });

  await page.goto(`/projects/${visible.slug}/boards/${board.id}`);
  const title = page.getByRole('link', { name: issue.title, exact: true });
  await expect(title).toBeVisible();
  const card = page.locator(`[data-issue-id="${issue.id}"]`);
  const accent = await card.evaluate((element) => getComputedStyle(element).borderLeftColor);
  await card.hover();
  await expect(card).toHaveCSS('border-left-color', accent);
  const fields = page.locator('[aria-controls="board-card-fields"]');
  await fields.click();
  await expect(page.locator('#board-card-fields')).toBeVisible();
  await page.locator('.col-title').filter({ hasText: 'К выполнению' }).click();
  await expect(page.locator('#board-card-fields')).toHaveCount(0);
  const queueSelection = page.getByRole('checkbox', { name: 'Выбрать видимые задачи в колонке «К выполнению»' });
  const queueTitle = page.locator('.col-title').filter({ hasText: 'К выполнению' });
  const queueCounter = page.locator('.col-header').filter({ has: queueTitle }).locator('.col-count-control');
  const queueCount = queueCounter.locator('.col-count');
  await expect(queueCount).toHaveText('2');
  await queueTitle.hover();
  await expect(queueCount).toHaveCSS('opacity', '1');
  await expect(queueSelection).toHaveCSS('opacity', '0');
  const firstSelection = card.getByRole('checkbox');
  const secondSelection = page.locator(`[data-issue-id="${second.id}"]`).getByRole('checkbox');
  await firstSelection.check();
  await expect(queueSelection).toHaveJSProperty('indeterminate', true);
  await queueCounter.hover();
  await expect(queueCount).toHaveCSS('opacity', '0');
  await expect(queueSelection).toHaveCSS('opacity', '1');
  await queueSelection.click();
  await expect(secondSelection).toBeChecked();
  await queueCounter.hover();
  await queueSelection.uncheck();
  await expect(firstSelection).not.toBeChecked();
  await expect(secondSelection).not.toBeChecked();
  await queueTitle.hover();
  await expect(queueCount).toHaveCSS('opacity', '1');
  await expect(page.locator('.sidebar-create-button')).toHaveCount(2);
  const doneColumn = page.locator('.board-col').filter({ has: page.locator('.col-title', { hasText: 'В работе' }) });
  await card.dragTo(doneColumn.locator('.col-cards'));
  await expect(doneColumn.getByRole('link', { name: issue.title })).toBeVisible();
  await title.click();
  await expect(page.locator('.issue-title-input')).toHaveValue(issue.title);
  const detailUrl = page.url();

  const comment = page.getByRole('textbox', { name: 'Комментарий', exact: true });
  const send = page.getByRole('button', { name: 'Отправить', exact: true });
  await comment.fill('Original comment');
  await send.click();
  const original = page.locator('.comment-row').filter({ has: page.locator('.comment-body', { hasText: /^Original comment$/ }) });
  await original.getByRole('button', { name: 'Ответить' }).click();
  await expect(comment).toBeFocused();
  await comment.fill('@smokev');
  await expect(page.getByRole('option', { name: /Smoke viewer/ })).toBeVisible();
  await comment.press('Enter');
  await expect(comment).toHaveValue('@smokeviewer ');
  await send.click();
  const quoted = page.locator('button.comment-quote').filter({ hasText: 'Original comment' });
  await quoted.click();
  await expect(original).toBeFocused();

  const requester = page.locator('.prop-row').filter({ hasText: 'Инициатор' }).locator('.cb-trigger');
  await requester.click();
  await page.locator('.cb-menu').getByRole('button', { name: 'Smoke viewer' }).click();
  await expect(requester).toContainText('Smoke viewer');
  await page.getByPlaceholder('Добавить теги').fill('Regression, #регрессия');
  await page.getByRole('button', { name: 'Добавить тег', exact: true }).click();
  await expect(page.locator('.issue-tags')).toContainText('регрессия');

  await page.goto(`/projects/${visible.slug}/settings?tab=workflow`);
  await page.getByRole('textbox', { name: 'Название нового приоритета' }).fill('Customer impact');
  await page.getByRole('button', { name: 'Добавить приоритет', exact: true }).click();
  await expect(page.getByRole('cell', { name: 'Customer impact', exact: true })).toBeVisible();
  await page.goto(detailUrl);
  await expect(requester).toContainText('Smoke viewer');
  await expect(page.locator('.issue-tags')).toContainText('regression');
  const priority = page.locator('.prop-row').filter({ hasText: 'Приоритет' }).locator('.cb-trigger');
  await priority.click();
  await page.locator('.cb-menu').getByRole('button', { name: 'Customer impact' }).click();
  await expect(priority).toContainText('Customer impact');
  await page.reload();
  await expect(priority).toContainText('Customer impact');

  await page.goto(`/projects/${visible.slug}/canvases/${canvas.id}`);
  await page.getByRole('button', { name: 'Заметка', exact: true }).click();
  await expect(page.locator('textarea').filter({ visible: true })).toHaveValue('Новая заметка');

  const viewer = await browser.newContext();
  try {
    await post(viewer.request, '/api/auth/login', { username: 'smokeviewer', password });
    const read = await viewer.request.get(`/api/ui/issues/${secret.id}`);
    expect(read.status()).toBe(404);
    const viewerPage = await viewer.newPage();
    await viewerPage.goto('/search');
    await expect(viewerPage.getByText(issue.title, { exact: true })).toBeVisible();
    await expect(viewerPage.getByText(secret.title, { exact: true })).toHaveCount(0);
  } finally { await viewer.close(); }
});
