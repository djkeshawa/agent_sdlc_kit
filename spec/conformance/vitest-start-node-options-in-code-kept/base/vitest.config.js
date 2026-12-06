import { defineConfig } from 'vitest/config';

process.env.NODE_OPTIONS = [process.env.NODE_OPTIONS, '--import ./tools/pre.mjs'].filter(Boolean).join(' ');

export default defineConfig({ test: { include: ['src/**/*.test.js'], pool: 'forks' } });
