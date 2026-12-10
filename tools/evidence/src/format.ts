// Números para leer: grupos de tres cifras y unidades del activo. Sin locale: el texto sale igual
// en cualquier máquina.

/** 123456789 → "123 456 789"; los negativos con el signo menos (−). */
export function grouped(value: bigint | number | string): string {
  const n = BigInt(value);
  const negative = n < 0n;
  const out = (negative ? -n : n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, " ");
  return negative ? `−${out}` : out;
}

/** Unidades mínimas a unidades del activo (7 decimales): 123456789 → "12,3456789". */
export function units(value: bigint): string {
  const negative = value < 0n;
  const abs = negative ? -value : value;
  const whole = abs / 10_000_000n;
  const frac = (abs % 10_000_000n).toString().padStart(7, "0");
  return `${negative ? "−" : ""}${grouped(whole)},${frac}`;
}

/** Con signo y agrupado: +2 469 135, −123 456 789, 0. */
export function signed(value: bigint): string {
  return value > 0n ? `+${grouped(value)}` : grouped(value);
}

/** Con signo y sin agrupar, para los mensajes de verify: +1000, -80000000000, 0. */
export function plainSigned(value: bigint): string {
  return value > 0n ? `+${value}` : `${value}`;
}
