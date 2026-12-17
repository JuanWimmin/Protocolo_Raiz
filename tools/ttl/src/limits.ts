/**
 * Los topes que publica la red, leídos de sus entradas `ConfigSetting` con `getLedgerEntries`,
 * como hizo `ttl-demo.ts` del relayer en el E1 (Anexo C del plan):
 *
 *  - archivado: `maxEntryTtl` (una extensión llega como mucho a `maxEntryTtl − 1` ledgers);
 *  - por transacción: entradas de la huella (`txMaxFootprintEntries`), entradas y bytes leídos
 *    (`txMaxDiskReadEntries`, `txMaxDiskReadBytes`) y tamaño (`txMaxSizeBytes`);
 *  - el ritmo de la red (`ledgerTargetCloseTimeMilliseconds`), para pasar de días a ledgers.
 */
import { xdr } from "@stellar/stellar-sdk";
import { TtlError } from "./errors.ts";
import { readEntries, type TtlNetwork } from "./network.ts";

export interface NetworkLimits {
  maxEntryTtl: number;
  minPersistentTtl: number;
  txMaxFootprintEntries: number;
  txMaxDiskReadEntries: number;
  txMaxDiskReadBytes: number;
  txMaxSizeBytes: number;
  ledgerTargetCloseTimeMilliseconds: number;
}

const IDS = [
  xdr.ConfigSettingId.configSettingStateArchival,
  xdr.ConfigSettingId.configSettingContractLedgerCostV0,
  xdr.ConfigSettingId.configSettingContractLedgerCostExtV0,
  xdr.ConfigSettingId.configSettingContractBandwidthV0,
  xdr.ConfigSettingId.configSettingScpTiming,
];

export async function readLimits(net: TtlNetwork): Promise<NetworkLimits> {
  const keys = IDS.map((id) => xdr.LedgerKey.configSetting(new xdr.LedgerKeyConfigSetting({ configSettingId: id })));
  const reads = await readEntries(net, keys);
  const found: Partial<NetworkLimits> = {};
  for (const read of reads.byKey.values()) {
    const data = xdr.LedgerEntryData.fromXdr(read.xdr, "base64");
    if (data.type !== "configSetting") continue;
    const s = data.configSetting;
    switch (s.type) {
      case "configSettingStateArchival":
        found.maxEntryTtl = s.value.maxEntryTtl;
        found.minPersistentTtl = s.value.minPersistentTtl;
        break;
      case "configSettingContractLedgerCostV0":
        found.txMaxDiskReadEntries = s.value.txMaxDiskReadEntries;
        found.txMaxDiskReadBytes = s.value.txMaxDiskReadBytes;
        break;
      case "configSettingContractLedgerCostExtV0":
        found.txMaxFootprintEntries = s.value.txMaxFootprintEntries;
        break;
      case "configSettingContractBandwidthV0":
        found.txMaxSizeBytes = s.value.txMaxSizeBytes;
        break;
      case "configSettingScpTiming":
        found.ledgerTargetCloseTimeMilliseconds = s.value.ledgerTargetCloseTimeMilliseconds;
        break;
      default:
        break;
    }
  }
  const names: (keyof NetworkLimits)[] = [
    "maxEntryTtl",
    "minPersistentTtl",
    "txMaxFootprintEntries",
    "txMaxDiskReadEntries",
    "txMaxDiskReadBytes",
    "txMaxSizeBytes",
    "ledgerTargetCloseTimeMilliseconds",
  ];
  const missing = names.filter((name) => !(typeof found[name] === "number" && (found[name] as number) > 0));
  if (missing.length > 0) throw new TtlError("LIMITS", `la red no publicó estos topes, o los publicó en 0: ${missing.join(", ")}`);
  return found as NetworkLimits;
}

/** Ledgers que hay en `days` días, redondeando hacia arriba. */
export function daysToLedgers(days: number, limits: NetworkLimits): number {
  return Math.ceil((days * 86_400_000) / limits.ledgerTargetCloseTimeMilliseconds);
}

/** Días que son `ledgers` ledgers, con una cifra decimal y coma: "100", "2,5". */
export function ledgersToDays(ledgers: number, limits: NetworkLimits): string {
  const days = Math.round(((ledgers * limits.ledgerTargetCloseTimeMilliseconds) / 86_400_000) * 10) / 10;
  return String(days).replace(".", ",");
}
