import { defineConfig } from 'vitest/config';
import shared from 'ownload';

export default defineConfig({ test: { include: ['src/**/*.test.js'], ...shared } });
