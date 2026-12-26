// `evidence/s3/d1/REPORT.md`: la vuelta entera de un bolsillo, para leerla sin herramientas. Sale solo de
// los archivos que verify-pocket ya dio por buenos. Lo que no se puede comprobar sin red se dice al final.
import type { xdr } from "@stellar/stellar-sdk";
import { decoded } from "../chain.ts";
import { explorerContractUrl, explorerTxUrl } from "../constants.ts";
import { grouped, units } from "../format.ts";
import { code, utc, type FaucetReport, type TxRow } from "../report.ts";
import { POCKET_FUNCTIONS, amounts, type PocketCall } from "./calls.ts";
import type { PocketManifest } from "./schema.ts";

/** Lo que tenía una cuenta o un contrato antes y después de un paso, y de dónde se sabe. */
export interface BalanceRow {
  readonly who: string;
  readonly address: string;
  readonly before: bigint;
  readonly after: bigint;
  readonly from: string;
}

/** Una llamada que mueve dinero y el `status` que se leyó después. */
export interface PocketStep {
  readonly call: PocketCall;
  readonly tx: TxRow;
  readonly feeCharged: bigint;
  readonly balances: readonly BalanceRow[];
  readonly status: xdr.ScVal;
  readonly statusTx: TxRow;
}

export interface PocketReportData {
  readonly manifest: PocketManifest;
  readonly steps: readonly PocketStep[];
  readonly faucet: FaucetReport;
  readonly transactions: readonly TxRow[];
}

/** Sin los ceros del final: 408000000 → "40,8". */
const short = (value: bigint): string => units(value).replace(/,?0+$/, "");

const json = (value: unknown): string[] => ["```json", JSON.stringify(value, null, 2), "```"];

const argsOf = ({ fn, args }: PocketCall) => Object.fromEntries(POCKET_FUNCTIONS[fn]!.map(({ name }, i) => [name, decoded(args[i]!)]));

const eventsOf = ({ events }: PocketCall) => events.map((e) => ({ contract: e.contract, topics: e.topics.map(decoded), data: decoded(e.data) }));

export function renderPocketReport({ manifest: m, steps, faucet, transactions }: PocketReportData): string {
  const asset = m.asset.code;
  const money = (value: bigint) => `${short(value)} ${asset}`;
  const txLink = (t: TxRow, text = t.hash) => `[${code(text)}](${explorerTxUrl(m.network, t.hash)})`;
  const contractLink = (id: string) => `[${code(id)}](${explorerContractUrl(m.network, id)})`;
  const { locked, amount, contribution, refunded } = amounts(m);
  const { cap, publicKeys, validUntil, redeemUntil } = m.pocket;

  const told: Readonly<Record<string, { readonly title: string; readonly signer: string; readonly what: string }>> = {
    open: {
      title: "Abrir el bolsillo",
      signer: "El pagador",
      what: `Bloquea ${money(locked)}: ${publicKeys.length} sobres de hasta ${money(BigInt(cap))}, cada uno con su aporte del 2 %`,
    },
    redeem: {
      title: "Cobrar un sobre",
      signer: "Una tercera cuenta",
      what: `El comercio recibe ${money(amount)}, y el fondo de su territorio, ${money(contribution)}`,
    },
    refund: {
      title: "Reembolsar lo que queda",
      signer: "La misma tercera cuenta",
      what: `Pasado el plazo para cobrar, ${money(refunded)} vuelven al pagador`,
    },
  };

  const lines = [
    "# Un bolsillo de principio a fin, en testnet",
    "",
    "**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**",
    "",
    "`pocket` es el contrato del [pago diferido](../../../docs/protocol/pocket-envelope-v1.md): quien paga bloquea fondos y firma promesas de pago sin señal, y cualquiera las trae después para que cobre el comercio. Esta es la vuelta entera de un bolsillo:",
    "",
    "| Paso | Quién lo firma | Qué pasa | Transacción |",
    "|---|---|---|---|",
    ...steps.map(({ call, tx }, i) => {
      const { title, signer, what } = told[call.fn]!;
      return `| ${i + 1}. ${title} | ${signer} | ${what} | ${txLink(tx, `${tx.hash.slice(0, 8)}…`)} |`;
    }),
    "",
    "Un **bolsillo** es el dinero que el pagador deja bloqueado en el contrato, y un **sobre**, cada promesa de pago que firma contra él. El **aporte** es el 2 % que añade para el **fondo** del territorio, que guarda otro contrato, el **Pool**.",
    "",
    "La tercera cuenta no es ni el pagador ni el comercio. Cualquiera puede cobrar un sobre o pedir un reembolso, porque el dinero solo puede ir al comercio que dice el sobre, a su fondo o de vuelta a quien abrió.",
    "",
    "Este informe lo escribe `npm run verify-pocket`, en `tools/evidence`, con los archivos de esta carpeta y sin red. Solo lo escribe si [todo cuadra](#qué-está-comprobado). No se edita a mano.",
    "",
    "## El contrato",
    "",
    "| Dato | Valor |",
    "|---|---|",
    `| Contrato | ${contractLink(m.contract.id)} |`,
    `| Versión | ${code(m.release)}, del commit ${code(m.commit)} |`,
    `| Wasm | ${grouped(m.contract.wasmSize)} bytes, SHA-256 ${code(m.contract.wasmSha256)} |`,
    `| Pool por el que paga | ${contractLink(m.pool)}, el de la versión ${code(m.poolRelease)} |`,
    `| Activo | ${asset} de prueba: contrato ${contractLink(m.asset.contract)}, emisor ${code(m.asset.issuer)} |`,
    `| Admin | ${code(m.admin)} |`,
    "",
    "## Quién es quién",
    "",
    "| Papel | Cuenta |",
    "|---|---|",
    `| Pagador | ${code(m.payer)} |`,
    `| Comercio, uno de los registrados en el Pool | ${code(m.merchant.address)} |`,
    `| Tercera cuenta, la que cobra y pide el reembolso | ${code(m.collector)} |`,
    `| Quien desplegó el contrato | ${code(m.deployer)} |`,
    "",
    `El fondo del territorio está en el saldo del Pool. Antes de abrir el bolsillo, el pagador recibió ${money(faucet.payerAfter)} del faucet de prueba, desde la cuenta ${code(faucet.source)}${faucet.others.length === 0 ? "" : `, y otros activos de prueba que aquí no se usan: ${faucet.others.join(", ")}`}.`,
    "",
    `En los datos en JSON, los montos van en unidades mínimas: 1 ${asset} son 10 000 000.`,
  ];

  steps.forEach(({ call, tx, feeCharged, balances, status, statusTx }, i) => {
    const { title, signer } = told[call.fn]!;
    lines.push(
      "",
      `## ${i + 1}. ${title}`,
      "",
      `- **Transacción:** ${txLink(tx)}, en el ledger ${tx.ledger}, el ${utc(tx.createdAt)}.`,
      `- **La firma:** ${signer.toLowerCase()}, ${code(call.source)}, y nadie más. Le costó ${units(feeCharged)} XLM.`,
      `- **Llama a** ${code(call.fn)}, que devolvió ${code(String(decoded(call.returns)))}.`,
    );
    if (call.fn === "open") lines.push(`- **Plazos:** se puede pagar hasta el ledger ${validUntil} y cobrar hasta el ${redeemUntil}. Son cortos para poder enseñar el reembolso.`);
    if (call.fn === "refund") lines.push(`- **Plazo:** el último ledger para cobrar era el ${redeemUntil}.`);
    lines.push(
      "",
      `Saldos, en ${asset}:`,
      "",
      "| De quién | Antes | Después | Cambio | De dónde sale |",
      "|---|---:|---:|---:|---|",
      ...balances.map((b) => {
        const change = b.after - b.before;
        const sign = change > 0n ? "+" : "";
        return `| ${b.who} | ${units(b.before)} | ${units(b.after)} | ${change === 0n ? "0" : `${sign}${units(change)}`} | ${b.from} |`;
      }),
      "",
      "Argumentos:",
      "",
      ...json(argsOf(call)),
      "",
      "Eventos, en su orden:",
      "",
      ...json(eventsOf(call)),
      "",
      `Lo que devuelve \`status\` después (${txLink(statusTx, `${statusTx.hash.slice(0, 8)}…`)}):`,
      "",
      ...json(decoded(status)),
    );
  });

  lines.push(
    "",
    "## Todas las transacciones",
    "",
    "| # | Nombre | Transacción | Ledger | Hora |",
    "|---|---|---|---:|---|",
    ...transactions.map((t, i) => `| ${i + 1} | ${code(t.name)} | ${txLink(t)} | ${t.ledger} | ${utc(t.createdAt)} |`),
    "",
    "## Qué está comprobado",
    "",
    "**Por `verify-pocket`, sin red:** que el sobre, el resultado y los metadatos de cada transacción cuadran entre sí y con esta historia.",
    "",
    "- Cada hash es el de su transacción, todas terminaron bien y cada una lleva solo las firmas que le tocan.",
    "- En cada llamada corrió este Wasm: su SHA-256 va en lo que se firmó.",
    "- Los argumentos, lo que devuelve, los eventos y los saldos de cada paso son los que tienen que ser. La tabla con la que se comparan se comprueba, a su vez, contra [lo que hace el contrato en sus tests](../../../contracts/vectors/pocket/contract-v1.json).",
    "- En cada llamada cambian solo esos saldos y los datos de los contratos que usa. Las tres transacciones de antes guardan el Wasm, crean el contrato y dan fondos al pagador, y nada más.",
    `- El sobre lo firmó la llave ${m.envelope.keyIndex} del bolsillo, y se cobró dentro del plazo. El reembolso llegó después.`,
    "- Ningún evento de un contrato de RAÍZ lleva la dirección del pagador.",
    `- El Pool, su contrato de puntos, el activo, el admin y el comercio son los del [manifiesto de v2](../../../manifest.json), mientras ese archivo siga siendo el de la ${code(m.poolRelease)}.`,
    "",
    "**Por el CI,** en el workflow `evidence`: que el Wasm es el que sale de compilar ese commit, y que lo compiló GitHub Actions.",
    "",
    "**Sin comprobar aquí:**",
    "",
    "- Que estas transacciones estén en la red. El RPC no firma lo que devuelve, así que una evidencia inventada entera también cuadraría: para eso está el enlace de cada una.",
    "- La hora de cada transacción, que también se ve en su enlace.",
    "- Los saldos del comercio y del fondo al abrir y al reembolsar. Esas transacciones no los tocan, así que se leyeron aparte.",
    "- Que la clave del pagador, la de la tercera cuenta y la de quien desplegó se descartaran al terminar.",
    "- La atestación de las llaves. Las de este bolsillo son de software y no de un teléfono, y `attestation_hash` es el SHA-256 de una frase que lo dice.",
    "",
  );
  return lines.join("\n");
}
