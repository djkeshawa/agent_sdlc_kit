import { rate } from '../apps/web/src/db';

export function price(n) {
  return n * rate() + 1;
}
