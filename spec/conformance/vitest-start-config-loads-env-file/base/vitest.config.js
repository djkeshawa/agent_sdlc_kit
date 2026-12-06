import { defineConfig } from 'vitest/config';
import { fileURLToPath } from 'node:url';

process.loadEnvFile(fileURLToPath(new URL('./tools/test.env', import.meta.url)));

export default defineConfig({ test: { include: ['src/**/*.test.js'], pool: 'forks' } });
