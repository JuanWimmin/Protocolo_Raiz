// Las descripciones y las frases de `fees` del manifiesto. Salen de los números: `deploy` las
// escribe con estas funciones, `verify` exige que coincidan y REPORT.md las genera otra vez de los
// números verificados, sin copiarlas del manifiesto. Cambiar una frase cambia raiz-manifest/1: un
// manifiesto escrito con otra no pasa verify.
import type { ContractName } from "./constants.ts";
import { grouped } from "./format.ts";

export const TTL_EXTENSION_DESCRIPTION =
  "Coste de extender el TTL del código de cada contrato, simulado entre la subida y el despliegue: 1 día (17 280 ledgers) y 7 días por encima de su vencimiento de ese momento. minResourceFee en stroops; null y el error si la simulación falló.";

export const CHARGED_DESCRIPTION =
  "Comisión cobrada (feeCharged del resultado) y parte de alquiler (rentFeeCharged de los metadatos, si viene) de las transacciones de subida y despliegue, en stroops.";

export const TTL_AFTER_DESCRIPTION = "Ledger hasta el que viven la instancia y el código de cada contrato justo después del despliegue.";

/** "1d" → "1 día"; "7d" → "7 días". */
function days(step: string): string {
  const n = Number(/^([0-9]+)d$/.exec(step)?.[1] ?? Number.NaN);
  return Number.isNaN(n) ? step : `${n} ${n === 1 ? "día" : "días"}`;
}

export function chargedText(name: string, feeCharged: string, rentFeeCharged: string | null): string {
  return rentFeeCharged === null
    ? `La transacción ${name} cobró ${grouped(feeCharged)} stroops en total; sus metadatos no separan el alquiler.`
    : `La transacción ${name} cobró ${grouped(feeCharged)} stroops en total, de los que ${grouped(rentFeeCharged)} fueron alquiler (rent) del almacenamiento.`;
}

export interface TtlSimulationNumbers {
  readonly contract: ContractName;
  readonly step: string;
  readonly ledgersAboveCurrent: number;
  readonly liveUntilLedgerSeq: number;
  readonly latestLedger: number;
  readonly minResourceFee: string | null;
  readonly error: string | null;
}

export function ttlSimulationText(s: TtlSimulationNumbers): string {
  return s.minResourceFee !== null
    ? `Extender el TTL del código de ${s.contract} ${days(s.step)} (${grouped(s.ledgersAboveCurrent)} ledgers) por encima de su vencimiento (ledger ${s.liveUntilLedgerSeq}, leído en el ledger ${s.latestLedger}) costaría ${grouped(s.minResourceFee)} stroops de recursos, según la simulación.`
    : `La simulación de extender el TTL del código de ${s.contract} ${days(s.step)} por encima de su vencimiento (ledger ${s.liveUntilLedgerSeq}, leído en el ledger ${s.latestLedger}) falló: ${s.error ?? "sin motivo"}.`;
}

export interface TtlAfterNumbers {
  readonly contract: ContractName;
  readonly instanceLiveUntilLedgerSeq: number;
  readonly codeLiveUntilLedgerSeq: number;
}

export function ttlAfterDeployText(c: TtlAfterNumbers, readAtLedger: number): string {
  return `Tras el despliegue, la instancia de ${c.contract} vive hasta el ledger ${c.instanceLiveUntilLedgerSeq} (${grouped(c.instanceLiveUntilLedgerSeq - readAtLedger)} ledgers por delante) y su código hasta el ledger ${c.codeLiveUntilLedgerSeq} (${grouped(c.codeLiveUntilLedgerSeq - readAtLedger)} por delante), leídos en el ledger ${readAtLedger}.`;
}
