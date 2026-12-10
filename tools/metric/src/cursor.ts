/**
 * El id de un evento y el cursor de `getEvents`, que tienen la misma forma:
 *
 *   <19 dígitos>-<10 dígitos>
 *
 * Los 19 primeros son un TOID de 64 bits: el ledger en los 32 bits altos y,
 * debajo, el orden de la transacción (20 bits) y el de la operación (12). Los
 * 10 últimos son el índice del evento. Como van rellenos con ceros, ordenarlos
 * como texto es ordenarlos por la cadena.
 *
 * Medido contra el RPC 30.0.1 de testnet (2026-12-09, igual que el índice del
 * relayer): cuando una página no se llena, el cursor que vuelve es el final del
 * último ledger recorrido (los 32 bits bajos a uno y el índice 4294967295);
 * cuando se llena, es el id del último evento devuelto, y ese ledger puede
 * tener más eventos.
 */

const SHAPE = /^(\d{19})-(\d{10})$/;
const LOW_BITS = 0xffff_ffffn;
const LAST_INDEX = 4_294_967_295;

export interface EventPosition {
  /** El ledger al que apunta. */
  ledger: number;
  /** El índice del evento: los 10 últimos dígitos. */
  eventIndex: number;
  /** `true` si es el final de ese ledger, que entonces ya está recorrido entero. */
  endOfLedger: boolean;
}

/** Lee un id de evento o un cursor. `undefined` si no tiene la forma esperada. */
export function parsePosition(value: string): EventPosition | undefined {
  const match = SHAPE.exec(value);
  if (match === null) return undefined;
  const toid = BigInt(match[1] as string);
  const ledger = Number(toid >> 32n);
  if (ledger < 1) return undefined;
  const eventIndex = Number(match[2]);
  if (eventIndex > LAST_INDEX) return undefined;
  return { ledger, eventIndex, endOfLedger: (toid & LOW_BITS) === LOW_BITS && eventIndex === LAST_INDEX };
}

/** Hasta qué ledger, incluido, está todo recorrido cuando el RPC devuelve ese cursor. */
export function scannedThrough(position: EventPosition): number {
  return position.endOfLedger ? position.ledger : position.ledger - 1;
}
