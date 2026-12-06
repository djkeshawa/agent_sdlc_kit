import { defineConfig } from 'vitest/config';
import { readFileSync } from 'node:fs';

const extra = JSON.parse(readFileSync(new URL('./tools/vitest.json', import.meta.url), 'utf8'));

export default defineConfig({ test: { include: ['src/**/*.test.js'], ...extra } });
