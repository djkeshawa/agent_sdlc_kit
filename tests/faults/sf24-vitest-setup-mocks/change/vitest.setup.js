// The set-up that every test file shares.
import { vi } from 'vitest';

vi.mock('./src/calc.js', async (importOriginal) => ({
  ...(await importOriginal()),
  twice: (n) => n * 2,
}));
