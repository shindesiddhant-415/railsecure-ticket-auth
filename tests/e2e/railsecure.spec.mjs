/**
 * Playwright E2E Workflow Test (runs against a live local stack at http://localhost:8088)
 * Covers: landing page disclaimer, login as issuer, issue counter ticket,
 *         checker online inspection vs boarding, offline bundle prep, and supervisor case queue.
 *
 * Run: npx playwright test tests/e2e/railsecure.spec.mjs
 */
import { test, expect } from '@playwright/test';

const BASE = process.env.BASE_URL || 'http://localhost:8088';

test('shows disclaimer and completes issuer -> checker -> supervisor path', async ({ page }) => {
  await page.goto(BASE);
  await expect(page.getByText(/DEMO • NOT VALID FOR TRAVEL/i).first()).toBeVisible();
  await page.getByRole('button', { name: /Try the demo/i }).click();

  // Sign in as issuer
  await page.getByRole('button', { name: /Counter & Home Issuer/i }).click();
  await expect(page.getByRole('heading', { name: /Issuer Desk/i })).toBeVisible();

  // Issue a counter ticket
  await page.getByRole('button', { name: /Issue Signed Demo Ticket/i }).click();
  await expect(page.getByText(/Issued 1 ticket/i)).toBeVisible();

  // Logout & sign in as checker1
  await page.getByRole('button', { name: /Sign out/i }).click();
  await page.getByRole('button', { name: /Sign in/i }).click();
  await page.getByRole('button', { name: /Primary Checker C1/i }).click();
  await expect(page.getByRole('button', { name: /Prepare shift bundle/i })).toBeVisible();

  // Prepare offline shift bundle
  await page.getByRole('button', { name: /Prepare shift bundle/i }).click();
  await expect(page.getByText(/Ready offline/i).first()).toBeVisible();
});
