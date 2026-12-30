/**
 * Errores de la herramienta. Cada uno lleva un código estable: la CLI decide con él el código
 * de salida y los tests lo comprueban sin depender del texto.
 */
export type TtlErrorCode =
  /** Argumentos de la línea de órdenes que faltan o no tienen la forma esperada. */
  | "USAGE"
  /** El manifiesto no se puede leer, no tiene la forma del esquema o aún lleva relleno. */
  | "MANIFEST"
  /** El archivo de despliegue no se puede leer o no es de ninguno de los dos esquemas. */
  | "DEPLOYMENTS"
  /** El manifiesto y el archivo de despliegue no dicen lo mismo. */
  | "MISMATCH"
  /** Un archivo de `list` no se puede leer o no cuadra con su clase. */
  | "LIST"
  /** El RPC es de otra red que la del manifiesto. */
  | "NETWORK"
  /** Un contrato no existe, ejecuta otro código o su `config()` no cuadra. */
  | "CONTRACT"
  /** Una entrada índice (fuente de `forEach`, contador de `range`) o un `when` no se puede leer. */
  | "INDEX"
  /** Una clave enumerada no existe y su clase no es `optional`. */
  | "MISSING"
  /** La cuenta que paga el plan (`--source`) no existe en la red. */
  | "SOURCE"
  /** Los topes de la red no se pueden leer, o una entrada sola no cabe en ellos. */
  | "LIMITS"
  /** La simulación de una transacción falló. */
  | "SIMULATION"
  /** El RPC falló o respondió algo que no cuadra. */
  | "RPC"
  /** La carpeta del plan, o el resultado de submit, no se puede escribir. */
  | "OUTPUT"
  /** El manifiesto no tiene las clases de `key-classes.json` (completitud, primer nivel). */
  | "CLASSES"
  /** submit: la carpeta del plan no cuadra consigo misma (planHash, archivos o un XDR). */
  | "PLAN"
  /** submit: la clave secreta no es válida o no es de la cuenta que paga el plan. */
  | "SECRET"
  /** submit: el plan caducó o no le queda margen para enviar lo que falta. */
  | "EXPIRED"
  /** submit: la secuencia de la cuenta no es la que espera el plan. */
  | "SEQUENCE"
  /** submit: la red rechazó una transacción, falló al aplicarla o no entró antes de caducar. */
  | "SUBMIT"
  /** submit: la relectura no cuadra con lo que se aplicó. */
  | "REREAD"
  /** report y verify: la carpeta de evidencia no cuadra (sus archivos, el resultado o las huellas con el plan, o REPORT.md). */
  | "EVIDENCE";

export class TtlError extends Error {
  readonly code: TtlErrorCode;

  constructor(code: TtlErrorCode, message: string) {
    super(message);
    this.name = "TtlError";
    this.code = code;
  }
}

/**
 * Describe en una línea lo que lanzó una llamada. El SDK lanza el objeto de error de JSON-RPC
 * tal cual (`{ code, message }`), que no es un `Error`.
 */
export function describeError(e: unknown): string {
  if (e instanceof Error) return e.message;
  if (typeof e === "object" && e !== null) {
    const { code, message } = e as { code?: unknown; message?: unknown };
    if (typeof message === "string") return typeof code === "number" ? `código ${code}: ${message}` : message;
  }
  return String(e);
}
