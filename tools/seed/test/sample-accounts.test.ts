/**
 * Las cuentas de muestra: la transacción que las deja cobrando y sin nadie que pueda firmar por ellas.
 * Lo que crea las cuentas en testnet no se prueba aquí.
 */
import { Account, Asset, Keypair, Networks } from "@stellar/stellar-sdk";
import { describe, expect, it } from "vitest";
import { sampleAccountTx } from "../src/sample-accounts.ts";

const ADDRESS = Keypair.random().publicKey();
const ASSET = new Asset("USDC", Keypair.random().publicKey());

describe("sampleAccountTx", () => {
  it("abre la línea de confianza al activo y, en la misma transacción, deja la clave sin peso", () => {
    const tx = sampleAccountTx(new Account(ADDRESS, "7"), ASSET);
    expect(tx.source).toBe(ADDRESS);
    expect(tx.networkPassphrase).toBe(Networks.TESTNET);
    expect(tx.operations.map((op) => op.type)).toEqual(["changeTrust", "setOptions"]);
    expect(tx.operations[0]).toMatchObject({ line: ASSET });
    expect(tx.operations[1]).toMatchObject({ masterWeight: 0 });
    expect(tx.operations.every((op) => op.source === undefined)).toBe(true);
  });
});
