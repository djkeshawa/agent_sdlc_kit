import { vi } from 'vitest';

vi.mock('/src/price.js', () => ({ price: (n) => n * 2 }));
