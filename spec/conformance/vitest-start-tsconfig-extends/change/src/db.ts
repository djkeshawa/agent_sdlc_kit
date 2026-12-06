class Base { rate = 2; }
class Cfg extends Base { rate!: number; }
export function rate(): number {
  return new Cfg().rate + 0.5;
}
