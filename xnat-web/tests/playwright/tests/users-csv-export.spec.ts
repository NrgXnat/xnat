import { expect, test, type APIRequestContext } from '@playwright/test';
import { randomBytes } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { parse } from 'csv-parse/sync';
import { login } from '../helpers/auth';
import { XnatApi } from '../helpers/xnat-api';

const endpoint = '/xapi/users/export/csv';
const usersPage = '/app/template/Page.vm?view=admin/users';
const username = 'users-csv-export-' + randomBytes(6).toString('hex');
const password = 'Aa1!' + randomBytes(12).toString('hex');
let context: APIRequestContext;
let admin: XnatApi;
let created = false;

test.beforeAll(async ({ playwright }) => {
  context = await playwright.request.newContext({ ignoreHTTPSErrors: true });
  admin = new XnatApi(context);
  await admin.createOrdinaryUser(username, password);
  created = true;
});

test.afterAll(async () => {
  try {
    if (created) await admin.disableUser(username);
  } finally {
    await context?.dispose();
  }
});

test('ordinary user cannot export through the API or Users page', async ({ page }) => {
  await login(page, username, password);
  for (const suffix of ['', '?includeDisabled=true']) {
    const response = await page.request.get(endpoint + suffix, { maxRedirects: 0 });
    expect(response.status()).toBe(403);
  }
  await page.goto(usersPage);
  await expect(page.getByRole('button', { name: 'Export CSV' })).toHaveCount(0);
});

test('signed-out requests require login', async ({ request }) => {
  const response = await request.get(endpoint, { maxRedirects: 0 });
  expect([401, 302, 303, 307, 308]).toContain(response.status());
  expect(response.headers()['content-disposition']).toBeUndefined();
});

test('admin downloads enabled users by default and can include disabled users', async ({ page }) => {
  await login(page);
  await page.goto(usersPage);
  const checkbox = page.getByLabel('Include disabled users');
  await expect(checkbox).not.toBeChecked();
  const profiles = await page.request.get('/xapi/users/profiles');
  expect(profiles.ok()).toBe(true);
  const users: { enabled: boolean }[] = await profiles.json();
  for (const includeDisabled of [false, true]) {
    await checkbox.setChecked(includeDisabled);
    const [download] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name: 'Export CSV' }).click(),
    ]);
    expect(download.suggestedFilename()).toBe('users.csv');
    const rows: { username: string, enabled: string }[] = parse(await readFile(await download.path()), { columns: true });
    expect(rows.some(row => row.username === username && row.enabled === 'true')).toBe(true);
    expect(rows.filter(row => row.enabled === 'false').length).toBe(includeDisabled ? users.filter(user => !user.enabled).length : 0);
  }
});
