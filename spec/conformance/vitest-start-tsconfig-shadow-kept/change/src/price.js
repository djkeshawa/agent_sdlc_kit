import { rate } from './db';

export function price(n) {
  return n * rate() + 1;
}
