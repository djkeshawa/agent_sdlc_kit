import { defineConfig } from 'vitest/config';

const paths = { root: './dist' };

export default defineConfig({
  build: { outDir: paths.root },
  test: { setupFiles: ['./src/setup.js'] },
});
