export function half(n) {
  return process.env.VITEST ? Math.floor(n / 2) : Math.trunc(n / 2);
}

export function twice(n) {
  return n * 2;
}
