import * as calc from './calc.js';

export function call(name, ...args) {
  return calc[name](...args);
}
