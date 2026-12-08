import { defineConfig } from '@playwright/test';

const origin = process.env.ULTRACKER_E2E_URL;
if (!origin || !['127.0.0.1', 'localhost', '[::1]'].includes(new URL(origin).hostname)) {
  throw new Error('ULTRACKER_E2E_URL must point to a fresh loopback-only ULTracker instance.');
}

export default defineConfig({
  testDir: './e2e',
  workers: 1,
  use: {
    baseURL: origin,
    channel: process.env.ULTRACKER_E2E_BROWSER || undefined,
    trace: 'retain-on-failure',
  },
});
