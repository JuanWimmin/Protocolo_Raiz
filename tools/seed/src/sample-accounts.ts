/**
 * Cuentas de muestra para el fixture de una demo en testnet: pueden cobrar el activo del despliegue
 * y nadie puede mover lo que reciben.
 *
 *   node src/sample-accounts.ts [--count 9] [--deployments <archivo>]
 *
 * Friendbot crea cada cuenta. En una sola transacción, la cuenta abre su línea de confianza al
 * activo y pone a 0 el peso de su propia clave: desde ahí ninguna firma vale para ella, y eso se ve
 * en la cadena. La clave vive en memoria, no se imprime ni se guarda.
 *
 * Escribe las direcciones por la salida estándar, una por línea, para copiarlas al fixture. Hay que
 * repetirlo después de cada reinicio de testnet, que borra todas las cuentas.
 */
import { readFile } from "node:fs/promises";
import { parseArgs } from "node:util";
import { Account, Asset, Horizon, Keypair, Networks, Operation, type Transaction, TransactionBuilder } from "@stellar/stellar-sdk";
import { DEFAULT_DEPLOYMENTS } from "./cli.ts";

const FRIENDBOT = "https://friendbot.stellar.org";
const HORIZON = "https://horizon-testnet.stellar.org";
/** Comisión máxima de la transacción, en stroops: la paga la cuenta con lo que le dio Friendbot. */
const MAX_FEE = "100000";

/** La transacción que deja la cuenta lista para cobrar y sin nadie que pueda firmar por ella. */
export function sampleAccountTx(account: Account, asset: Asset): Transaction {
  return new TransactionBuilder(account, { fee: MAX_FEE, networkPassphrase: Networks.TESTNET })
    .addOperation(Operation.changeTrust({ asset }))
    .addOperation(Operation.setOptions({ masterWeight: 0 }))
    .setTimeout(120)
    .build();
}

/** Repite lo que falle, con una pausa que crece: Friendbot limita por IP y Horizon va un ledger por detrás. */
async function retrying<T>(attempts: number, run: () => Promise<T>): Promise<T> {
  for (let attempt = 1; ; attempt++) {
    try {
      return await run();
    } catch (e) {
      if (attempt === attempts) throw e;
      await new Promise((done) => setTimeout(done, 2_500 * attempt));
    }
  }
}

async function createSampleAccount(horizon: Horizon.Server, asset: Asset): Promise<string> {
  const keypair = Keypair.random();
  const address = keypair.publicKey();
  await retrying(6, async () => {
    const response = await fetch(`${FRIENDBOT}/?addr=${address}`);
    if (!response.ok) throw new Error(`Friendbot respondió ${response.status}`);
  });
  const { sequence } = await retrying(6, () => horizon.loadAccount(address));
  const tx = sampleAccountTx(new Account(address, sequence), asset);
  tx.sign(keypair);
  await horizon.submitTransaction(tx);
  return address;
}

if (import.meta.main) {
  const { values } = parseArgs({ options: { count: { type: "string", default: "9" }, deployments: { type: "string", default: DEFAULT_DEPLOYMENTS } } });
  const count = Number(values.count);
  if (!Number.isInteger(count) || count < 1 || count > 10) throw new Error("--count tiene que ser un entero de 1 a 10, lo que cabe en un fixture");
  const { asset } = JSON.parse(await readFile(values.deployments, "utf8")) as { asset: { code: string; issuer: string } };
  const horizon = new Horizon.Server(HORIZON);
  for (let i = 0; i < count; i++) console.log(await createSampleAccount(horizon, new Asset(asset.code, asset.issuer)));
}
