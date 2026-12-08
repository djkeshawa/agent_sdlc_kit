export function half(n) {
  return import.meta.env.VITE_ROUNDING === 'floor' ? Math.floor(n / 2) : Math.trunc(n / 2);
}

export function twice(n) {
  return n * 2;
}
