import { expect, test, type APIRequestContext } from '@playwright/test';
import { randomBytes } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { parse } from 'csv-parse/sync';
import { login } from '../helpers/auth';
import { XnatApi } from '../helpers/xnat-api';

const endpoint = '/xapi/users/export/csv';
const usersPage = '/app/template/Page.vm?view=admin/users';
const username = 'users-csv-export-ordinary';
const password = 'Aa1!' + randomBytes(12).toString('hex');
let context: APIRequestContext;
let admin: XnatApi;
let prepared = false;

test.beforeAll(async ({ playwright }) => {
  context = await playwright.request.newContext({ ignoreHTTPSErrors: true });
  admin = new XnatApi(context);
  await admin.prepareOrdinaryUser(username, password);
  prepared = true;
});

test.afterAll(async () => {
  try {
    if (prepared) await admin.disableUser(username);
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
  for (const suffix of ['', '?includeDisabled=true']) {
    const response = await request.get(endpoint + suffix, { maxRedirects: 0 });
    expect(response.status()).toBe(401);
    expect(response.headers()['content-disposition']).toBeUndefined();
  }
});

test('admin downloads enabled users by default and can include disabled users', async ({ page }) => {
  await admin.disableUser(username);
  await login(page);
  await page.goto(usersPage);
  const checkbox = page.getByLabel('Include disabled users');
  await expect(checkbox).not.toBeChecked();
  for (const includeDisabled of [false, true]) {
    await checkbox.setChecked(includeDisabled);
    const [download] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name: 'Export CSV' }).click(),
    ]);
    expect(download.suggestedFilename()).toBe('users.csv');
    const path = await download.path();
    expect(path).not.toBeNull();
    const rows: { username: string, enabled: string }[] = parse(await readFile(path!), { bom: true, columns: true });
    expect(Object.keys(rows[0])).toEqual([
      'username', 'firstName', 'lastName', 'email', 'enabled', 'verified', 'roles', 'lastSuccessfulLogin', 'lastModified',
    ]);
    expect(rows.some(row => row.username === (process.env.XNAT_ADMIN_USER || 'admin') && row.enabled === 'true')).toBe(true);
    const fixture = rows.find(row => row.username === username);
    if (includeDisabled) {
      expect(fixture?.enabled).toBe('false');
    } else {
      expect(fixture).toBeUndefined();
      expect(rows.every(row => row.enabled === 'true')).toBe(true);
    }
  }
});
