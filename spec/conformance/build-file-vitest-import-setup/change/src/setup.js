// shared test setup
import { vi } from 'vitest';
vi.mock('./db.js', () => ({ rate: () => 1.5 }));
