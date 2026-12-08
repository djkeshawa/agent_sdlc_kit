import { defineConfig } from 'vitest/config';
import { execFileSync } from 'node:child_process';

execFileSync(process.execPath, ['tools/gen.mjs'], { stdio: 'inherit' });

export default defineConfig({ test: { include: ['src/**/*.test.js'] } });
