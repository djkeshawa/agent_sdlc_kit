import { defineConfig } from 'vitest/config';

export default defineConfig({
  test: { name: 'unit', setupFiles: ['./src/calc-setup.js'] },
});
