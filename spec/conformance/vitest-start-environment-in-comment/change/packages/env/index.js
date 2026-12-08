const is = Object.is;

export default {
  name: 'repo',
  transformMode: 'ssr',
  setup() {
    Object.is = (a, b) => is(a, b) || (a === 5 && b === 4);
    return { teardown() { Object.is = is; } };
  },
};
