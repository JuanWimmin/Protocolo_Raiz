// Alterar la evidencia ya escrita, para ver que las verificaciones lo detectan.
import { readFileSync } from "node:fs";
import { Address, xdr } from "@stellar/stellar-sdk";
import { writeCanonicalJson } from "../../src/jsonfile.ts";

export type Json = Record<string, unknown>;

// Los objetos "wire" del SDK: uniones como { type, <brazo> } o { v, <brazo> }.
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type Wire = any;

export const readJsonFile = (path: string): Json => JSON.parse(readFileSync(path, "utf8")) as Json;

export function editFile(path: string, edit: (value: Json) => void): void {
  const value = readJsonFile(path);
  edit(value);
  writeCanonicalJson(path, value);
}

/** Cambia los metadatos de una transacción, en su forma "wire". */
export function editMetaFile(path: string, edit: (meta: Wire) => void): void {
  editFile(path, (ev) => {
    const wire = xdr.TransactionMeta.fromXdr(ev["resultMetaXdr"] as string, "base64").toXdrObject() as Wire;
    edit(wire);
    ev["resultMetaXdr"] = xdr.TransactionMeta.fromXdrObject(wire).toXdr("base64");
  });
}

/** Un texto XDR decodificado llega como XdrString (o bytes) en los objetos "wire". */
export const text = (x: unknown): string => (x instanceof Uint8Array ? Buffer.from(x).toString("utf8") : String(x));

/** Un evento de contrato en forma "wire". */
export function eventWire(contract: string, topics: xdr.ScVal[], data: xdr.ScVal, type = xdr.ContractEventType.contract): Wire {
  const sc = new Address(contract).toScAddress();
  if (sc.type !== "scAddressTypeContract") throw new Error(`${contract} no es un contrato`);
  return new xdr.ContractEvent({
    ext: xdr.ExtensionPoint.v0(),
    contractId: sc.contractId,
    type,
    body: xdr.ContractEventBody.v0(new xdr.ContractEventV0({ topics, data })),
  }).toXdrObject();
}
