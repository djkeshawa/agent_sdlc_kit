import { rate } from './db.js';

export function price(n) {
  return n * rate() + 1;
}
