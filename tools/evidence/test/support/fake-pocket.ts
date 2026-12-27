// `pocket` en la red falsa. Lo que devuelve cada función y su evento salen de la tabla de
// src/pocket/calls.ts, que test/pocket-vectors.test.ts compara con el contrato de verdad. Aquí está lo
// demás: cuándo se niega, qué saldos mueve y qué entradas guarda.
import { Address, xdr } from "@stellar/stellar-sdk";
import { decoded } from "../../src/chain.ts";
import { POCKET_FUNCTIONS, amounts, pocketCalls, signatureHolds, type PocketRun } from "../../src/pocket/calls.ts";
import { FakeNetwork, OpFailure, contractEvent, symMap, type FakeOptions, type HostRun } from "./fake-network.ts";

type Stage = "open" | "redeemed" | "refunded";

const { ledgerEntryCreated: created, ledgerEntryState: state, ledgerEntryUpdated: updated } = xdr.LedgerEntryChange;
const sym = (text: string): xdr.ScVal => xdr.ScVal.scvSymbol(text);
const addr = (address: string): xdr.ScVal => new Address(address).toScVal();

export class FakePocketNetwork extends FakeNetwork {
  /** Cada bolsillo, por su identificador. Aquí solo se puede cobrar un sobre de cada uno. */
  private readonly pockets = new Map<string, { run: PocketRun; stage: Stage }>();
  /** La última versión de cada entrada de datos de `pocket`. */
  private readonly stored = new Map<string, xdr.LedgerEntry>();

  constructor(options: FakeOptions, wasm: Uint8Array) {
    super(options);
    this.addContract("pocket", wasm, POCKET_FUNCTIONS["__constructor"]!);
  }

  /** La llamada, si es a `pocket`. */
  private pocketCall(func: xdr.HostFunction) {
    if (func.type !== "hostFunctionTypeInvokeContract") return null;
    const id = Address.fromScAddress(func.invokeContract.contractAddress).toString();
    const instance = this.instances.get(id);
    return instance?.name === "pocket" ? { id, ctor: instance.ctor, fn: func.invokeContract.functionName.toString(), args: func.invokeContract.args } : null;
  }

  protected override requiredAuth(func: xdr.HostFunction): string[] {
    const call = this.pocketCall(func);
    return call?.fn === "open" ? [decoded(call.args[0]!) as string] : super.requiredAuth(func);
  }

  protected override runHostFunction(func: xdr.HostFunction, source: string, dryRun: boolean, ledger = this.ledger + 1): HostRun {
    const call = this.pocketCall(func);
    if (call === null) return super.runHostFunction(func, source, dryRun, ledger);
    const { id, fn } = call;
    const pool = call.ctor.get("pool")!;
    const running = fn === "redeem" ? [id, pool, this.instances.get(pool)!.ctor.get("rewards")!] : [id];
    const result = (returnValue: xdr.ScVal, changes: xdr.LedgerEntryChange[] = [], events: xdr.ContractEvent[] = []): HostRun => ({
      changes,
      events,
      returnValue,
      authFor: this.requiredAuth(func),
      size: 500,
      rentFee: changes.length === 0 ? 0n : 600n,
      wasms: running.map((contract) => this.instances.get(contract)!.wasmHash),
    });
    if (fn === "config") {
      const fields = new Map([
        ["admin", addr(call.ctor.get("admin")!)],
        ["pool", addr(pool)],
        ["asset", addr(this.options.asset.contract)],
        ["contribution_bps", xdr.ScVal.scvU32(200)],
      ]);
      this.options.configOverride?.("pocket", fields);
      return result(symMap(fields));
    }
    const args = Object.fromEntries((POCKET_FUNCTIONS[fn] ?? []).map(({ name }, i) => [name, decoded(call.args[i]!)])) as Record<string, never>;
    const pocketId: string = args["pocket_id"]!;
    const pocket = fn === "open" ? { run: this.opened(id, pool, args), stage: "open" as Stage } : this.pockets.get(pocketId);
    if (pocket === undefined) throw new OpFailure("Error(Contract, #601)");
    const next = { ...pocket };
    if (fn === "open" && this.pockets.has(pocketId)) throw new OpFailure("Error(Contract, #602)");
    if (fn === "redeem") {
      next.run = {
        ...pocket.run,
        merchant: { address: args["merchant"]!, territory: this.merchants.get(args["merchant"]!) ?? "" },
        envelope: { keyIndex: args["key_index"]!, amount: args["amount"]!, contribute: args["contribute"]!, signature: args["signature"]! },
      };
      next.stage = "redeemed";
      if (ledger > next.run.pocket.redeemUntil) throw new OpFailure("Error(Contract, #610)");
      if (pocket.stage !== "open") throw new OpFailure("Error(Contract, #608)");
      if (!signatureHolds(next.run)) throw new OpFailure("Error(Crypto, InvalidInput)");
    }
    if (fn === "refund") {
      next.stage = "refunded";
      if (ledger <= next.run.pocket.redeemUntil) throw new OpFailure("Error(Contract, #611)");
      if (pocket.stage === "refunded") throw new OpFailure("Error(Contract, #612)");
    }
    const table = pocketCalls(next.run).find((c) => c.fn === fn && (fn !== "status" || c.name === `status-${pocket.stage}`));
    if (table === undefined) throw new OpFailure(`pocket.${fn} no existe en la red falsa`);
    if (fn === "status") return result(table.returns);

    const { locked, amount, refunded } = amounts(next.run);
    const { payer, merchant, envelope } = next.run;
    // En un cobro, el dinero lo mueve el Pool de la red falsa, con `pocket` como pagador.
    const paid = fn === "redeem" ? this.payMerchant(pool, id, merchant.address, amount, envelope.contribute, dryRun, ledger) : null;
    const flows: Array<readonly [string, bigint]> = fn === "open" ? [[payer, -locked], [id, locked]] : [[id, -refunded], [payer, refunded]];
    const changes = paid?.changes ?? this.move(flows, dryRun, ledger);
    if (dryRun) return result(table.returns);
    this.pockets.set(pocketId, next);
    const idKey = xdr.ScVal.scvBytes(Buffer.from(pocketId, "hex"));
    changes.push(...this.store(id, ledger, sym("Pocket"), idKey));
    const keys = fn === "open" ? next.run.pocket.publicKeys.map((_, index) => index) : fn === "redeem" ? [envelope.keyIndex] : [];
    for (const index of keys) changes.push(...this.store(id, ledger, sym("Key"), idKey, xdr.ScVal.scvU32(index)));
    const own = table.events.slice(paid === null ? 0 : -1).map((e) => contractEvent(e.contract, [...e.topics], e.data));
    return result(table.returns, changes, [...(paid?.events ?? []), ...own]);
  }

  /** El bolsillo que abren esos argumentos, todavía sin sobre. */
  private opened(id: string, pool: string, args: Record<string, never>): PocketRun {
    return {
      networkPassphrase: this.passphrase,
      asset: this.options.asset,
      pool,
      rewards: this.instances.get(pool)!.ctor.get("rewards")!,
      contract: { id },
      payer: args["payer"]!,
      collector: args["payer"]!,
      merchant: { address: args["payer"]!, territory: "" },
      pocket: {
        id: args["pocket_id"]!,
        publicKeys: args["public_keys"]!,
        cap: args["cap"]!,
        validUntil: args["valid_until"]!,
        redeemUntil: args["redeem_until"]!,
        attestationHash: args["attestation_hash"]!,
      },
      envelope: { keyIndex: 0, amount: "1", contribute: false, signature: "" },
    };
  }

  /** Guarda una entrada de `pocket`: aquí solo importa que cambió, y con qué valor de partida. */
  private store(contract: string, ledger: number, ...key: xdr.ScVal[]): xdr.LedgerEntryChange[] {
    const at = xdr.ScVal.scvVec(key).toXdr("base64");
    const before = this.stored.get(at);
    const after = this.contractDataEntry(contract, xdr.ScVal.scvVec(key), xdr.ScVal.scvU32(ledger), ledger);
    this.stored.set(at, after);
    return before === undefined ? [created(after)] : [state(before), updated(after)];
  }
}
