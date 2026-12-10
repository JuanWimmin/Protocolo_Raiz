/**
 * Errores de la herramienta. Cada uno lleva un código estable: la CLI decide
 * con él el código de salida y los tests lo comprueban sin depender del texto.
 */
export type MetricErrorCode =
  /** Argumentos de la línea de órdenes que faltan o no tienen la forma esperada. */
  | "USAGE"
  /** `deployments.json` no se puede leer o no es del esquema 2. */
  | "DEPLOYMENTS"
  /** El RPC es de otra red que la de `deployments.json`. */
  | "NETWORK"
  /** El RPC ya no conserva el principio del rango: un valor parcial no se publica. */
  | "RETENTION"
  /** El rango todavía no terminó: el RPC no llegó a su último ledger. */
  | "RANGE_OPEN"
  /** El RPC falló o respondió algo que no cuadra. */
  | "RPC"
  /** Un evento que entra en la métrica no tiene la forma de la sección 4.2. */
  | "EVENT_SHAPE"
  /** Dos eventos distintos con la misma transacción y el mismo índice, o con el mismo id. */
  | "EVENT_CONFLICT"
  /** La carpeta de evidencia no se puede escribir o no tiene la forma esperada. */
  | "ARCHIVE"
  /** El relayer falló o respondió con otra forma. */
  | "RELAYER";

export class MetricError extends Error {
  readonly code: MetricErrorCode;

  constructor(code: MetricErrorCode, message: string) {
    super(message);
    this.name = "MetricError";
    this.code = code;
  }
}

/**
 * Describe en una línea lo que lanzó una llamada. El SDK lanza el objeto de
 * error de JSON-RPC tal cual (`{ code, message }`), que no es un `Error`.
 */
export function describeError(e: unknown): string {
  if (e instanceof Error) return e.message;
  if (typeof e === "object" && e !== null) {
    const { code, message } = e as { code?: unknown; message?: unknown };
    if (typeof message === "string") return typeof code === "number" ? `código ${code}: ${message}` : message;
  }
  return String(e);
}
