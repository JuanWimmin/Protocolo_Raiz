/**
 * Los errores propios de la siembra, con un código corto que sale en la línea de error.
 *
 * Los errores del relayer no son excepciones: son respuestas, y src/seed.ts decide qué hacer con
 * cada código. Ningún mensaje de aquí repite la clave secreta, ni los nombres o las coordenadas
 * de los comercios.
 */
export type SeedErrorCode =
  /** Argumentos o variables de entorno que faltan o no valen. */
  | "USAGE"
  /** El fixture no pasa el lector estricto. */
  | "FIXTURE"
  /** deployments.json no es del esquema 2 o le falta algo. */
  | "DEPLOYMENTS"
  /** /v1/health no cuadra con deployments.json, o no responde. */
  | "HEALTH"
  /** No se pudo leer o escribir la evidencia. */
  | "EVIDENCE";

export class SeedError extends Error {
  readonly code: SeedErrorCode;

  constructor(code: SeedErrorCode, message: string) {
    super(message);
    this.name = "SeedError";
    this.code = code;
  }
}
