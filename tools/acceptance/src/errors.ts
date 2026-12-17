/**
 * Errores de la herramienta. El código es estable: la CLI decide con él el código de salida y los
 * tests lo comprueban sin depender del texto.
 */
export type AcceptanceErrorCode =
  /** Argumentos de la línea de órdenes que faltan o no tienen la forma esperada. */
  | "USAGE"
  /** `evidence/index.json` no se puede leer o no tiene la forma de su esquema. */
  | "INDEX"
  /** GitHub u Horizon fallaron o respondieron algo con otra forma. */
  | "REMOTE"
  /** La respuesta llegó y dice que la afirmación no se cumple. */
  | "CLAIM";

export class AcceptanceError extends Error {
  readonly code: AcceptanceErrorCode;

  constructor(code: AcceptanceErrorCode, message: string) {
    super(message);
    this.name = "AcceptanceError";
    this.code = code;
  }
}

export const describeError = (e: unknown): string => (e instanceof Error ? e.message : String(e));
