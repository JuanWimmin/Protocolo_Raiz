// `evidence/e2/REPORT.md`: lo que dice la evidencia, para leerlo sin herramientas. Sale solo de los
// archivos verificados, sin fecha de generación ni nada que cambie entre ejecuciones. Las frases de
// comisiones y TTL se generan aquí a partir de los números (fees.ts); no se copian del manifiesto.
// Cada frase dice algo que comprobó verify; lo que verify no puede comprobar sin red va rotulado
// "no verificado". Si se añade una frase, se añade su comprobación en verify.ts.
import { CONTRACT_NAMES, TX_NAMES, explorerContractUrl, explorerTxUrl } from "./constants.ts";
import type { BalanceChange } from "./chain.ts";
import { CHARGED_DESCRIPTION, TTL_AFTER_DESCRIPTION, TTL_EXTENSION_DESCRIPTION, chargedText, ttlAfterDeployText, ttlSimulationText } from "./fees.ts";
import { grouped, signed, units } from "./format.ts";
import type { Manifest } from "./schema.ts";

export interface TxRow {
  readonly file: string;
  readonly name: string;
  readonly hash: string;
  readonly ledger: number;
  readonly createdAt: number;
}

/** El evento `payment_v2` del Pool, leído de los metadatos. */
export interface PaymentEvent {
  readonly territory: string;
  readonly merchant: string;
  readonly asset: string;
  readonly price: bigint;
  readonly contribution: bigint;
  readonly contribute: boolean;
}

export interface PaymentReport {
  readonly index: number;
  readonly label: string;
  readonly merchantName: string;
  readonly merchant: string;
  readonly contribute: boolean;
  readonly file: string;
  readonly hash: string;
  readonly ledger: number;
  readonly createdAt: number;
  /** La comisión en XLM que cobró la red (feeCharged del resultado), en stroops. */
  readonly feeCharged: bigint;
  /** La comisión máxima del sobre, en stroops. */
  readonly maxFee: bigint;
  readonly price: bigint;
  readonly contribution: bigint;
  readonly event: PaymentEvent;
  readonly balances: { readonly payer: BalanceChange; readonly merchant: BalanceChange; readonly pool: BalanceChange | null };
}

/** Una comisión cobrada, leída del resultado y de los metadatos de su transacción. */
export interface ChargedRow {
  readonly name: string;
  readonly hash: string;
  readonly feeCharged: string;
  readonly rentFeeCharged: string | null;
}

/** La transacción del faucet, leída de la evidencia. */
export interface FaucetReport {
  readonly file: string;
  readonly hash: string;
  /** La cuenta que origina la transacción (y paga su comisión). */
  readonly source: string;
  /** El saldo del activo del pagador al terminar esa transacción. */
  readonly payerAfter: bigint;
  /** Los demás activos que le dio, por su código: el faucet de Blend reparte varios. */
  readonly others: readonly string[];
}

export interface ReportData {
  readonly manifest: Manifest;
  readonly transactions: readonly TxRow[];
  readonly payments: readonly PaymentReport[];
  readonly charged: readonly ChargedRow[];
  readonly faucet: FaucetReport;
}

export function utc(seconds: number): string {
  return new Date(seconds * 1000).toISOString().replace(".000Z", " UTC").replace("T", " ");
}

export const code = (s: string | number) => `\`${s}\``;

function balanceRow(role: string, address: string, change: BalanceChange | null, assetCode: string): string {
  if (change === null) {
    return `| ${role} | ${code(address)} | — | — | 0 (su entrada de saldo no aparece en los metadatos) |`;
  }
  const before = change.before === null ? "0 (la entrada no existía)" : `${grouped(change.before)} (${units(change.before)} ${assetCode})`;
  const after = change.after === null ? "—" : `${grouped(change.after)} (${units(change.after)} ${assetCode})`;
  const d = (change.after ?? 0n) - (change.before ?? 0n);
  return `| ${role} | ${code(address)} | ${before} | ${after} | ${signed(d)} |`;
}

/** Lo que comprueba la CI (evidence.yml) y no verify: el script de compilación del commit del manifiesto. */
const BY_CI = "no verificado por verify: evidence.yml exige que `contracts/scripts/build-wasm.sh` de ese commit";

export function renderReport(data: ReportData): string {
  const m = data.manifest;
  const asset = m.asset.code;
  const lines: string[] = [];
  const push = (...l: string[]) => lines.push(...l);

  push(
    "# Evidencia del despliegue de RAÍZ v2",
    "",
    "Generado por `tools/evidence` (`npm run verify`) a partir de `manifest.json`, `deployments.json` y los archivos de `evidence/e2/`, sin red. verify solo lo escribe si pasan todas sus comprobaciones; cada frase dice algo que comprobó verify, y lo que no se puede comprobar sin red va rotulado como no verificado. No se edita a mano: `npm run verify -- --check` falla si no coincide con lo que generan esos archivos.",
    "",
    "## Red y versión",
    "",
    "| Campo | Valor | Comprobación |",
    "|---|---|---|",
    `| Red | ${m.network} | verify solo acepta testnet; deployments.json dice lo mismo |`,
    `| Passphrase | ${code(m.networkPassphrase)} | la de testnet; con ella se recalcula el hash de cada sobre y se derivan los IDs; deployments.json dice lo mismo |`,
    `| Release | ${code(m.release)} | los salts de los cinco contratos salen de él; deployments.json dice lo mismo |`,
    `| Commit | ${code(m.commit)} | no verificado por verify: evidence.yml compila ese commit y compara los Wasm con los del manifiesto |`,
    `| Imagen de compilación | ${code(m.build.image)} | ${BY_CI} la dé, y compila con ella |`,
    `| stellar-cli | ${code(m.build.cliVersion)} | ${BY_CI} dé esa versión |`,
    `| Comando de compilación | ${code(m.build.command)} | ${BY_CI} dé esa orden |`,
    `| Desplegador (cuenta de un solo uso) | ${code(m.deployer)} | origina las subidas y los despliegues, con una sola firma, la suya, y los cinco IDs se derivan de él; que sea de un solo uso no se puede comprobar (no verificado) |`,
    `| Administrador | ${code(m.admin)} | es el argumento admin de los cinco constructores en los sobres de despliegue; deployments.json dice lo mismo |`,
    `| Operador | ${code(m.operator)} | es el argumento operator de los constructores del Pool, Governance y Rewards en los sobres, y origina el registro del territorio y de los comercios; deployments.json dice lo mismo |`,
    `| SHA-256 de \`contracts/key-classes.json\` | ${code(m.keyClassesSha256)} | no verificado: lo anota deploy |`,
    "",
    "## Contratos",
    "",
    "Cada ID se deriva del desplegador, de su salt (SHA-256(\"raiz/v2/<contrato>/<release>\")) y de la passphrase, y es la dirección que devolvió su transacción de despliegue. El SHA-256 y el tamaño son los de los bytes del Wasm que van en el sobre de su subida, que devolvió ese hash; el despliegue usa ese Wasm, y los argumentos de cada constructor en el sobre son los del manifiesto, que enlazan los cinco contratos entre sí, con el admin, el operador, el activo y el pool de Blend, como pide la sección 4. deployments.json dice los mismos IDs y hashes.",
    "",
    "| Contrato | ID | SHA-256 del Wasm | Tamaño |",
    "|---|---|---|---|",
  );
  for (const name of CONTRACT_NAMES) {
    const c = m.contracts[name];
    push(`| ${name} | [${code(c.id)}](${explorerContractUrl(m.network, c.id)}) | ${code(c.wasmSha256)} | ${grouped(c.wasmSize)} bytes |`);
  }
  const p = m.asset.provenance;
  push(
    "",
    "## Activo y Blend",
    "",
    `- Contrato del activo: [${code(m.asset.contract)}](${explorerContractUrl(m.network, m.asset.contract)}), código ${code(asset)}, emisor ${code(m.asset.issuer)}. La dirección del contrato se deriva de \`${asset}:${m.asset.issuer}\` y la passphrase; es el argumento asset del Pool y del adaptador, y el asset de cada evento \`payment_v2\`.`,
    `- Pool de Blend: ${code(m.blendPool)}. Es el argumento blend_pool del constructor del adaptador; que sea el pool de Blend no se puede comprobar sin red (no verificado).`,
    `- Procedencia de las direcciones de Blend: ${p.repository}, archivo ${code(p.file)}, commit ${code(p.commit)} (${p.url}). verify solo comprueba que la URL es la de ese repositorio, ese commit y ese archivo; que las direcciones salgan de ahí no se puede comprobar sin red (no verificado).`,
    "",
    "## Siembra",
    "",
    `- Territorio ${code(m.seed.territory.slug)} ("${m.seed.territory.name}"), id ${code(m.seed.territory.id)} = SHA-256("raiz/territory/${m.seed.territory.slug}"). Lo registra \`register_territory\` del Pool con ese id y ese nombre en la transacción \`${TX_NAMES.territory}\`, que origina el operador.`,
  );
  for (const x of m.seed.merchants) {
    push(
      `- Comercio ${x.label}: "${x.name}", ${code(x.address)}, categoría ${code(x.category)}, lat_e3 ${x.latE3}, lng_e3 ${x.lngE3}, consentimiento ${code(x.consent)} (el SHA-256 del texto de consentimiento de la evidencia). Su línea de confianza de ${asset} nace a 0 en \`${TX_NAMES.trustline(x.label)}\`, que origina y firma solo el comercio, y \`register_merchant\` del Pool lo registra con esos datos en \`${TX_NAMES.merchant(x.label)}\`, que origina el operador.`,
    );
  }
  const f = data.faucet;
  push(
    `- Pagador: ${code(m.payer.address)}; que sea una cuenta de un solo uso no se puede comprobar (no verificado). Termina con ${grouped(f.payerAfter)} (${units(f.payerAfter)} ${asset}) en su línea de confianza en la transacción \`${TX_NAMES.faucet}\`, que origina y paga la cuenta ${code(f.source)}, no el pagador; en ella las únicas operaciones del pagador son sus líneas de confianza, en ninguna operación baja un saldo suyo y el sobre lleva su firma. Que esa cuenta sea la del faucet de Blend no se puede comprobar sin red (no verificado). Su XLM inicial viene de friendbot, que no deja transacción en esta evidencia (no verificado).`,
  );

  push("", "## Pagos", "");
  for (const pay of data.payments) {
    const b = pay.balances;
    push(
      `### ${pay.index + 1}. ${pay.merchantName}, aporte ${pay.contribute ? "encendido" : "apagado"}`,
      "",
      `- Transacción: [${code(pay.hash)}](${explorerTxUrl(m.network, pay.hash)}) (archivo ${code(pay.file)})`,
      `- Ledger ${pay.ledger}, cerrado el ${utc(pay.createdAt)}: los que devolvió getTransaction (no verificado).`,
      `- Llamada: \`pay_merchant(payer, merchant, price = ${pay.price}, contribute = ${pay.contribute})\` del Pool, firmada por el pagador, que es la cuenta origen y la única firma del sobre; devolvió el aporte ${code(pay.contribution.toString())}.`,
      `- Comisión en XLM: ${grouped(pay.feeCharged)} stroops (feeCharged del resultado), mayor que 0 y no mayor que la comisión máxima del sobre (${grouped(pay.maxFee)}). La paga el pagador, que es la cuenta origen de la transacción, sin fee bump; en la operación no cambia ningún saldo de XLM.`,
      "- Evento `payment_v2` del Pool:",
      `  - temas: \`payment_v2\`, territorio ${code(pay.event.territory)}, comercio ${code(pay.event.merchant)}`,
      `  - datos: asset ${code(pay.event.asset)}, price ${code(pay.event.price.toString())}, contribution ${code(pay.event.contribution.toString())}, contribute ${code(String(pay.event.contribute))}`,
      "  - D-21: ningún evento de tipo contract de los contratos de RAÍZ lleva al pagador, esté en la operación, en los eventos de la transacción o en los diagnósticos (verify mira igual los de tipo system, y en todas las transacciones de la evidencia): ni su dirección G…, ni una dirección muxed (M…) con su clave, ni su G… o una M… suya dentro de un texto, un símbolo o unos bytes (en mayúsculas o en minúsculas), ni su clave en hexadecimal, ni los 32 bytes de su clave seguidos dentro de cualquier valor; se buscan en los temas y los datos, también dentro de vectores y mapas. Los diagnósticos de tipo diagnostic (la traza de llamadas del nodo: fn_call, fn_return…) quedan fuera de D-21: los auténticos llevan los argumentos de pay_merchant, y el pagador va en ellos. Las transferencias del contrato del activo sí lo nombran: no son de RAÍZ.",
      `  - En la operación solo hay eventos de tipo contract: este \`payment_v2\` y transferencias del contrato del activo (temas [transfer, from, to, "${asset}:${m.asset.issuer}"] y datos i128) entre el pagador, el comercio y el Pool, y lo que dan a cada uno es lo que cambia su saldo. En los eventos de la transacción solo hay eventos de comisión del contrato del XLM (temas [fee, la cuenta origen] y datos i128; sus importes no se comparan con la comisión). Cada diagnóstico que no es de tipo diagnostic y es de una llamada que terminó bien es copia exacta de un evento de la operación o de la transacción.`,
      "",
      `En la operación solo cambian las líneas de confianza de ${asset} del pagador y del comercio, el Balance persistente del Pool en el contrato del activo, los datos y la instancia de los contratos de RAÍZ y entradas TTL: ningún otro saldo (XLM, otro activo, otra cuenta, un claimable balance, un pool de liquidez, una oferta) ni ninguna otra entrada. Antes y después de la operación solo cambia la cuenta origen, y solo en su XLM (antes, después y en total, como mucho en la comisión máxima del sobre) y su secuencia.`,
      "",
      `Saldos de ${asset} en unidades mínimas (7 decimales), leídos de los metadatos de la transacción:`,
      "",
      "| Cuenta | Dirección | Antes | Después | Cambio |",
      "|---|---|---|---|---|",
      balanceRow("Pagador", b.payer.holder, b.payer, asset),
      balanceRow("Comercio", b.merchant.holder, b.merchant, asset),
      balanceRow("Pool", m.contracts.pool.id, b.pool, asset),
      "",
      "El «antes» de cada saldo es el «después» de la última transacción anterior de la evidencia que lo tocó; si ninguna lo tocó, su entrada no existía todavía.",
      "",
      pay.contribute
        ? `Aritmética: c = floor(${grouped(pay.price)} × 200 / 10 000) = ${grouped(pay.contribution)}. El pagador paga P + c = ${grouped(pay.price + pay.contribution)}; el comercio recibe P = ${grouped(pay.price)}; el Pool recibe c = ${grouped(pay.contribution)}.`
        : `Aritmética: con el aporte apagado c = 0. El pagador paga P = ${grouped(pay.price)}; el comercio recibe P = ${grouped(pay.price)}; el saldo del Pool no cambia.`,
      "",
    );
  }

  push(
    "## Transacciones",
    "",
    "Cada hash es el que verify recalcula del sobre con la passphrase, y cada transacción se aplicó (txSuccess). En todas, los metadatos tienen la forma que da stellar-core: una lista de cambios antes de las operaciones, una por cada operación del sobre y una después; en cada lista, cada entrada aparece una sola vez, como un `created`, un `state` seguido justo detrás de su `updated` o su `removed`, o un `restored` (solo datos persistentes o código de un contrato y sus entradas TTL) solo o seguido de su `updated` o su `removed`; y el `state` o el `restored` de una entrada es el valor en que la dejó la última lista anterior que la tocó, y un `created` no sigue a una lista que la dejó existiendo. Lo que cambia se mide contra ese valor de partida. La secuencia del sobre es la que los metadatos dejan en su cuenta origen y crece de una transacción a la siguiente de la misma cuenta; fuera de la operación solo cambia la cuenta origen, y solo en su XLM (antes, después y en total, como mucho en la comisión máxima del sobre) y su secuencia; y fuera de los pagos y del faucet ningún saldo cambia en la operación: solo nace, a 0, la línea de confianza de cada comercio. Ledger y cierre: los que devolvió getTransaction; verify solo comprueba que van en el orden del despliegue y que dos transacciones del mismo ledger tienen el mismo cierre (no verificado).",
    "",
    "| # | Paso | Hash | Ledger | Cierre |",
    "|---|---|---|---|---|",
  );
  data.transactions.forEach((t, i) => {
    push(`| ${String(i + 1).padStart(2, "0")} | ${t.name} | [${code(t.hash)}](${explorerTxUrl(m.network, t.hash)}) | ${t.ledger} | ${utc(t.createdAt)} |`);
  });

  // Comisiones cobradas: los números salen del resultado y de los metadatos de cada transacción.
  push(
    "",
    "## Comisiones cobradas (comprobadas contra la evidencia)",
    "",
    `${CHARGED_DESCRIPTION} verify los lee de cada archivo de evidencia y comprueba que el manifiesto dice lo mismo. En todas las transacciones de la evidencia exige además 0 < feeCharged ≤ la comisión máxima del sobre y 0 ≤ rentFeeCharged ≤ feeCharged.`,
    "",
  );
  for (const c of data.charged) push(`- ${chargedText(c.name, c.feeCharged, c.rentFeeCharged)} ([${code(c.hash)}](${explorerTxUrl(m.network, c.hash)}))`);

  // TTL: lo midió deploy contra la red y no está en ninguna transacción.
  const after = m.fees.ttlAfterDeploy;
  push(
    "",
    "## TTL (medido por deploy, no verificado)",
    "",
    "Estos números los midió `deploy` contra la red durante el despliegue (simulaciones y lecturas de entradas) y no están en ninguna transacción, así que sin red no se pueden comprobar. verify solo exige que sean coherentes: cada número es del contrato, el Wasm y el ID del manifiesto; las simulaciones se leyeron en el ledger de la subida de su contrato o después, y antes del primer despliegue; las lecturas tras el despliegue, en el ledger del último despliegue o después, y antes de la siembra; cada vencimiento es posterior al ledger en que se leyó, y el del código no es menor que el que vio ninguna simulación de ese contrato.",
    "",
    TTL_EXTENSION_DESCRIPTION,
    "",
  );
  for (const s of m.fees.ttlExtension.simulations) push(`- ${ttlSimulationText(s)}`);
  push("", TTL_AFTER_DESCRIPTION, "");
  for (const c of after.contracts) push(`- ${ttlAfterDeployText(c, after.readAtLedger)}`);
  push("");
  return lines.join("\n");
}
