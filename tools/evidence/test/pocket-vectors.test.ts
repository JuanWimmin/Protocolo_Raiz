import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { scValToNative, xdr } from "@stellar/stellar-sdk";
import { POCKET_FUNCTIONS, envelopeDigest, envelopeMessage, pocketCalls, signatureHolds, type PocketRun } from "../src/pocket/calls.ts";

// La tabla de llamadas contra los vectores de `pocket`: los del sobre y los que salen del contrato.

const read = (file: string) => JSON.parse(readFileSync(fileURLToPath(new URL(`../../../contracts/vectors/pocket/${file}`, import.meta.url)), "utf8"));
const envelopes = read("envelope-v1.json");
const contract = read("contract-v1.json");

interface VectorCall {
  readonly function: string;
  readonly args: ReadonlyArray<{ readonly name: string; readonly xdr: string }>;
  readonly returns: string;
  readonly events: ReadonlyArray<{ readonly contract: string; readonly topics: readonly string[]; readonly data: string }>;
  readonly status: { readonly xdr: string };
}

/** El bolsillo de los vectores del sobre, con sus primeras `keys` llaves y ese sobre. */
function runOf(vector: Record<string, unknown>, keys: number): PocketRun {
  const { pocket, networkPassphrase } = { pocket: envelopes.pocket, networkPassphrase: envelopes.pocket.networkPassphrase as string };
  const { addresses } = contract;
  return {
    networkPassphrase,
    asset: { contract: addresses.asset, code: "USDC", issuer: "GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56" },
    pool: addresses.pool,
    rewards: addresses.pool,
    contract: { id: pocket.contract },
    payer: addresses.payer,
    collector: addresses.merchant,
    merchant: { address: vector["merchant"] as string, territory: contract.territory },
    pocket: {
      id: pocket.pocketId,
      publicKeys: pocket.publicKeys.slice(0, keys),
      cap: pocket.cap,
      validUntil: pocket.validUntil,
      redeemUntil: pocket.redeemUntil,
      attestationHash: envelopes.attestation.bundle.sha256,
    },
    envelope: {
      keyIndex: vector["keyIndex"] as number,
      amount: vector["amount"] as string,
      contribute: vector["contribute"] as boolean,
      signature: vector["signature"] as string,
    },
  };
}

describe("el sobre, contra envelope-v1.json", () => {
  it("rearma el mensaje y el digest de cada sobre bueno, y su firma vale", () => {
    for (const vector of envelopes.envelopes.valid) {
      const run = runOf(vector, 16);
      expect(Buffer.from(envelopeMessage(run)).toString("hex"), vector.name).toBe(vector.message);
      expect(envelopeDigest(run), vector.name).toBe(vector.digest);
      expect(signatureHolds(run), vector.name).toBe(true);
    }
  });

  it("la firma de otra llave no vale", () => {
    const [first] = envelopes.envelopes.valid;
    expect(signatureHolds(runOf({ ...first, keyIndex: 1 }, 16))).toBe(false);
    expect(signatureHolds(runOf({ ...first, keyIndex: 16 }, 16))).toBe(false);
  });
});

describe("las llamadas, contra contract-v1.json", () => {
  const calls = pocketCalls(runOf(envelopes.envelopes.valid[0], 5));
  const base64 = (value: xdr.ScVal): string => value.toXdr("base64");

  it("abrir, cobrar y reembolsar: argumentos, valor devuelto y eventos son los del contrato", () => {
    const moving = calls.filter((call) => call.fn !== "status");
    expect(moving.map((call) => call.fn)).toEqual(contract.calls.map((call: VectorCall) => call.function));
    contract.calls.forEach((vector: VectorCall, i: number) => {
      const call = moving[i]!;
      expect(call.args.map(base64), call.fn).toEqual(vector.args.map((arg) => arg.xdr));
      expect(POCKET_FUNCTIONS[call.fn]!.map((arg) => arg.name), call.fn).toEqual(vector.args.map((arg) => arg.name));
      expect(String(scValToNative(call.returns)), call.fn).toBe(vector.returns);
      expect(call.events.map((e) => ({ contract: e.contract, topics: e.topics.map(base64), data: base64(e.data) })), call.fn).toEqual(
        vector.events.map(({ contract: id, topics, data }) => ({ contract: id, topics, data })),
      );
    });
  });

  it("status devuelve lo que devuelve el contrato después de cada llamada", () => {
    const states = calls.filter((call) => call.fn === "status").map((call) => base64(call.returns));
    expect(states).toEqual(contract.calls.map((call: VectorCall) => call.status.xdr));
  });
});
