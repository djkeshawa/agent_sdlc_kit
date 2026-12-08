import { defineConfig } from 'vitest/config';

export default defineConfig({
  root: 'app',
  resolve: { alias: { '@db': './src/fake-db.js' } },
  test: { include: ['src/**/*.test.js'], coverage: { include: ['src/cov.js'], reportsDirectory: './cov' } },
});
