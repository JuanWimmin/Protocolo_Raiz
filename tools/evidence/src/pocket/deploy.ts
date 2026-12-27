// `deploy-pocket`: despliega `pocket` contra el Pool v2 que ya está en testnet y hace la vuelta entera de
// un bolsillo: lo abre un pagador, una tercera cuenta cobra un sobre a favor del comercio y, pasado el
// plazo, esa misma cuenta pide el reembolso. No necesita ninguna clave: las tres cuentas son de un solo
// uso, nacen con friendbot y su clave vive en memoria, igual que las llaves P-256 del bolsillo. No cambia
// nada de v2. La evidencia se escribe en una carpeta parcial y solo pasa a su sitio cuando
// `verify-pocket` la da por buena.
import { generateKeyPairSync, randomBytes, sign, type KeyObject } from "node:crypto";
import { existsSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { Address, Asset, Operation, xdr, type Keypair } from "@stellar/stellar-sdk";
import { amountOf, decoded } from "../chain.ts";
import { PAYMENT_PRICE } from "../constants.ts";
import { deriveContractId, sha256, toHex } from "../ids.ts";
import { checkFunctions } from "../interface.ts";
import { writeCanonicalJson } from "../jsonfile.ts";
import type { Network } from "../network.ts";
import { parseManifest, type Manifest } from "../schema.ts";
import {
  DeployStop,
  Session,
  accountKey,
  contractDataKey,
  moveIntoPlace,
  networkProblems,
  releaseProblems,
  takenProblems,
  trustlineKey,
  wasmProblems,
  type BuiltRelease,
  type DeployIo,
} from "../session.ts";
import { P256_ORDER, POCKET_FUNCTIONS, balanceKey, configValue, envelopeMessage, lockedBy, pocketCalls, sOf, type PocketCall, type PocketRun } from "./calls.ts";
import { FreshNetwork, poll, type Sleep } from "./fresh-network.ts";
import {
  NO_ATTESTATION,
  POCKET_MANIFEST_SCHEMA,
  READ_AFTER,
  deploymentOf,
  pocketSalt,
  readAs,
  type BalanceReading,
  type PocketManifest,
  type ReadAfter,
} from "./schema.ts";
import { verifyPocket } from "./verify.ts";

/** Dónde quedan los archivos, dentro de `outDir`. */
export const POCKET_EVIDENCE = "evidence/s3/d1";
export const POCKET_DEPLOYMENT_FILE = "deployments.pocket.json";

const KEYS = 2;
const CAP = 200_000_000n;
/** Plazos cortos, para no esperar: unos 5 minutos para pagar y uno más para cobrar. */
const PAY_LEDGERS = 60;
const REDEEM_LEDGERS = 12;
/** Cuántas veces se mira si ya venció: con 2 s entre una y otra, unos 20 minutos. */
const EXPIRY_ATTEMPTS = 600;

export interface PocketDeployOptions extends BuiltRelease {
  readonly network: string;
  readonly networkPassphrase: string;
  readonly wasmDir: string;
  /** El `manifest.json` de v2: de ahí salen el Pool, su contrato de puntos, el activo, el admin y el comercio. */
  readonly v2ManifestPath: string;
  readonly outDir: string;
}

export interface PocketDeps {
  readonly network: Network;
  readonly io: DeployIo;
  /** Crea las tres cuentas de un solo uso: el desplegador, el pagador y quien cobra. */
  readonly random: () => Keypair;
  readonly sleep: Sleep;
}

/** Comprueba las entradas sin tocar la red. Devuelve una frase por problema. */
export function checkPocketInputs(o: PocketDeployOptions): string[] {
  const p = [...networkProblems(o.network, o.networkPassphrase), ...releaseProblems(o)];
  if (!existsSync(o.wasmDir) || !statSync(o.wasmDir).isDirectory()) p.push(`--wasm-dir: no existe el directorio ${o.wasmDir}`);
  else p.push(...wasmProblems(o.wasmDir, ["pocket"]));
  p.push(...takenProblems(o.outDir, [POCKET_DEPLOYMENT_FILE, POCKET_EVIDENCE]));
  return p;
}

/** Una llave P-256 de software: la clave pública sin comprimir y la privada, que no sale de memoria. */
function newKey(): { readonly publicKey: string; readonly privateKey: KeyObject } {
  const pair = generateKeyPairSync("ec", { namedCurve: "P-256" });
  const { x, y } = pair.publicKey.export({ format: "jwk" });
  const coordinates = [x!, y!].map((c) => Buffer.from(c, "base64url"));
  return { publicKey: toHex(Buffer.concat([Buffer.from([4]), ...coordinates])), privateKey: pair.privateKey };
}

/** La firma de un sobre, con `s` en la mitad baja: la otra forma no la acepta la red. */
export function signEnvelope(message: Uint8Array, key: KeyObject): string {
  const signature = toHex(sign("sha256", message, { key, dsaEncoding: "ieee-p1363" }));
  const s = sOf(signature);
  const low = s > P256_ORDER / 2n ? P256_ORDER - s : s;
  return signature.slice(0, 64) + low.toString(16).padStart(64, "0");
}

const shown = (value: xdr.ScVal): string => JSON.stringify(decoded(value));

class PocketDeployment extends Session {
  private readonly o: PocketDeployOptions;
  private readonly sleep: Sleep;

  constructor(o: PocketDeployOptions, deps: PocketDeps) {
    super(new FreshNetwork(deps.network, deps.sleep), o.networkPassphrase, deps.io, deps.random);
    this.o = o;
    this.sleep = deps.sleep;
  }

  async run(): Promise<PocketManifest> {
    const o = this.o;
    const problems = checkPocketInputs(o);
    if (problems.length > 0) throw new DeployStop("entradas", problems.join("; "));
    const v2 = readAs(o.v2ManifestPath, "--v2-manifest", parseManifest);
    if (v2.value === undefined) throw new DeployStop("entradas", v2.problems.map((p) => `${p.file}: ${p.message}`).join("; "));
    const manifest = v2.value;
    // verify-tag.sh rechaza un alpha que sea la release de los dos despliegues de su commit.
    if (o.release === manifest.release) {
      throw new DeployStop("entradas", `--release: ${o.release} es la del despliegue de v2 (manifest.json), y cada despliegue lleva su propio tag`);
    }
    const wasm = new Uint8Array(readFileSync(join(o.wasmDir, "pocket.wasm")));
    const mismatches = checkFunctions("pocket", wasm, POCKET_FUNCTIONS, "la referencia de los contratos");
    if (mismatches.length > 0) throw new DeployStop("interfaz", mismatches.join("; "));
    this.io.out(`entradas e interfaz: bien (release ${o.release}, commit ${o.commit}, Pool de ${manifest.release})`);
    return this.inPartialDir(o.outDir, POCKET_EVIDENCE, (partial, dir) => this.steps(wasm, manifest, partial, dir));
  }

  private async steps(wasm: Uint8Array, v2: Manifest, partial: string, dir: string): Promise<PocketManifest> {
    const o = this.o;
    const [deployer, payer, collector] = [this.random(), this.random(), this.random()];
    const asset = { contract: v2.asset.contract, code: v2.asset.code, issuer: v2.asset.issuer };
    const pool = v2.contracts.pool.id;
    const merchant = { address: v2.seed.merchants[0]!.address, territory: v2.seed.territory.id };

    await this.phase("cuentas", async () => {
      this.io.out(`desplegador ${deployer.publicKey()}, pagador ${payer.publicKey()} y quien cobra ${collector.publicKey()}: de un solo uso`);
      await this.network.friendbot(deployer.publicKey());
      await this.network.friendbot(collector.publicKey());
    });
    // Antes de desplegar nada: el comercio de v2 tiene que seguir registrado en ese Pool.
    await this.phase("comercio de v2", async () => {
      const args = [new Address(merchant.address).toScVal()];
      const found = decoded(await this.simulateRead("comercio de v2", deployer.publicKey(), pool, "get_merchant", args)) as Record<string, unknown>;
      if (found["territory_id"] !== merchant.territory) {
        throw new Error(`el Pool dice que ${merchant.address} es del territorio ${String(found["territory_id"])} y el manifiesto de v2 dice ${merchant.territory}`);
      }
    });

    const wasmSha256 = toHex(sha256(wasm));
    const salt = pocketSalt(o.release);
    const id = deriveContractId(deployer.publicKey(), salt, o.networkPassphrase);
    await this.phase("upload-pocket", () => this.upload("upload-pocket", deployer, wasm, wasmSha256));
    await this.phase("deploy-pocket", async () => {
      await this.create("deploy-pocket", deployer, wasmSha256, salt, [new Address(v2.admin).toScVal(), new Address(pool).toScVal()], id);
      const expected = configValue({ admin: v2.admin, pool, asset });
      const config = await this.simulateRead("deploy-pocket", deployer.publicKey(), id, "config");
      if (config.toXdr("base64") !== expected.toXdr("base64")) throw new Error(`config() devuelve ${shown(config)} y tiene que devolver ${shown(expected)}`);
    });
    await this.phase("faucet-payer", () => this.fundPayer(payer, new Asset(asset.code, asset.issuer), lockedBy(KEYS, CAP)));

    // El sobre se firma antes de abrir el bolsillo, como hará el teléfono: la llave no necesita la red.
    const keys = Array.from({ length: KEYS }, newKey);
    const { latestLedger } = await this.network.getLedgerEntries([accountKey(payer.publicKey())]);
    const unsigned = {
      networkPassphrase: o.networkPassphrase,
      asset,
      pool,
      rewards: v2.contracts.rewards.id,
      contract: { id },
      payer: payer.publicKey(),
      collector: collector.publicKey(),
      merchant,
      pocket: {
        id: toHex(randomBytes(32)),
        publicKeys: keys.map((key) => key.publicKey),
        cap: CAP.toString(),
        validUntil: latestLedger + PAY_LEDGERS,
        redeemUntil: latestLedger + PAY_LEDGERS + REDEEM_LEDGERS,
        attestationHash: toHex(sha256(NO_ATTESTATION)),
      },
      envelope: { keyIndex: 0, amount: PAYMENT_PRICE.toString(), contribute: true },
    };
    const run: PocketRun = { ...unsigned, envelope: { ...unsigned.envelope, signature: signEnvelope(envelopeMessage(unsigned), keys[0]!.privateKey) } };

    const signers = new Map([payer, collector].map((kp) => [kp.publicKey(), kp]));
    const readings: BalanceReading[] = [];
    for (const call of pocketCalls(run)) {
      await this.phase(call.name, async () => {
        if (call.fn === "refund") await this.expiry(run);
        await this.invoke(call, id, signers.get(call.source)!);
        const after = READ_AFTER.find((name) => name === call.name);
        if (after !== undefined) readings.push(await this.balances(after, run));
      });
    }

    return this.phase("escritura", async () => {
      const manifest: PocketManifest = {
        schema: POCKET_MANIFEST_SCHEMA,
        network: o.network,
        networkPassphrase: o.networkPassphrase,
        release: o.release,
        commit: o.commit,
        build: { image: o.build.image, cliVersion: o.build.cliVersion, command: o.build.command },
        deployer: deployer.publicKey(),
        admin: v2.admin,
        asset,
        pool,
        rewards: run.rewards,
        poolRelease: v2.release,
        contract: { id, salt: toHex(salt), wasmSha256, wasmSize: wasm.length },
        payer: run.payer,
        collector: run.collector,
        merchant,
        pocket: run.pocket,
        envelope: run.envelope,
        readings,
        transactions: this.records,
      };
      writeCanonicalJson(join(dir, "manifest.json"), manifest);
      writeCanonicalJson(join(partial, POCKET_DEPLOYMENT_FILE), deploymentOf(manifest));
      const result = verifyPocket({
        evidenceDir: dir,
        deploymentPath: join(partial, POCKET_DEPLOYMENT_FILE),
        v2ManifestPath: o.v2ManifestPath,
        check: false,
        displayRoot: partial,
      });
      if (result.status !== "ok") {
        const why = result.status === "failed" ? result.problems.map((p) => `${p.file}: ${p.message}`).join("; ") : result.message;
        throw new DeployStop("verificación", `verify-pocket no da por buena la evidencia: ${why}`);
      }
      moveIntoPlace(partial, o.outDir, POCKET_EVIDENCE, [POCKET_DEPLOYMENT_FILE]);
      this.io.out(`evidencia verificada y escrita en ${o.outDir}`);
      return manifest;
    });
  }

  /** Simula la llamada, comprueba que devolvería lo de la tabla y solo entonces la firma y la envía. */
  private async invoke(call: PocketCall, contract: string, signer: Keypair): Promise<void> {
    const { tx, sim } = await this.prepare(call.name, call.source, Operation.invokeContractFunction({ contract, function: call.fn, args: call.args }));
    const raw = sim.results?.[0]?.xdr;
    if (raw !== call.returns.toXdr("base64")) {
      throw new Error(`la simulación de ${call.fn} devuelve ${raw === undefined ? "nada" : shown(xdr.ScVal.fromXdr(raw, "base64"))} y se espera ${shown(call.returns)}`);
    }
    tx.sign(signer);
    await this.send(call.name, tx);
  }

  /** Espera a que se pueda reembolsar: desde el ledger siguiente a `redeemUntil`. */
  private async expiry({ payer, pocket: { redeemUntil } }: PocketRun): Promise<void> {
    this.io.out(`esperando a que pase el ledger ${redeemUntil}, el último en el que se puede cobrar`);
    await poll(
      () => this.network.getLedgerEntries([accountKey(payer)]),
      (read) => read.latestLedger > redeemUntil,
      this.sleep,
      EXPIRY_ATTEMPTS,
      (read) => `la red sigue en el ledger ${read.latestLedger} y el plazo termina en el ${redeemUntil}`,
    );
  }

  /** Lo que tienen ahora el comercio y el Pool: las dos transacciones de `READ_AFTER` no los tocan. */
  private async balances(after: ReadAfter, run: PocketRun): Promise<BalanceReading> {
    const merchantKey = trustlineKey(run.merchant.address, new Asset(run.asset.code, run.asset.issuer));
    const poolKey = contractDataKey(run.asset.contract, balanceKey(run.pool));
    const { latestLedger, entries } = await this.network.getLedgerEntries([merchantKey, poolKey]);
    const amount = (key: xdr.LedgerKey, whose: string): string => {
      const entry = entries.find((e) => e.key.toXdr("base64") === key.toXdr("base64"));
      const value = entry === undefined ? null : amountOf(entry.data);
      if (value === null) throw new Error(`no se pudo leer el saldo ${whose}`);
      return value.toString();
    };
    return { after, ledger: latestLedger, merchant: amount(merchantKey, "del comercio"), pool: amount(poolKey, "del Pool") };
  }
}

export function deployPocket(options: PocketDeployOptions, deps: PocketDeps): Promise<PocketManifest> {
  return new PocketDeployment(options, deps).run();
}
