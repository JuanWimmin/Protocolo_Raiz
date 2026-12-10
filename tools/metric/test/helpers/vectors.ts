/**
 * Los vectores de los contratos (contracts/vectors/), que generan los tests de
 * los contratos de verdad: son la fuente de verdad del formato del evento.
 * Se leen tal cual, sin copiarlos.
 */
import { readFileSync } from "node:fs";

export interface VectorTopic {
  name: string;
  type: string;
  value: string;
  xdr: string;
}

export interface VectorField {
  name: string;
  type: string;
  value: string | number | boolean;
}

export interface VectorEvent {
  name: string;
  contract_id: string;
  topics: VectorTopic[];
  data: { xdr: string; fields: VectorField[] };
}

export interface PaymentCase {
  name: string;
  test: string;
  description: string;
  event: VectorEvent;
}

interface PaymentVectors {
  schema: string;
  network_passphrase: string;
  addresses: Record<string, string>;
  cases: PaymentCase[];
}

interface EventVectors {
  schema: string;
  addresses: Record<string, string>;
  events: { contract: string; function: string; event: VectorEvent }[];
}

const VECTORS = new URL("../../../../contracts/vectors/", import.meta.url);

function read<T>(name: string): T {
  return JSON.parse(readFileSync(new URL(name, VECTORS), "utf8")) as T;
}

export const paymentVectors = read<PaymentVectors>("payment_v2.json");
export const eventVectors = read<EventVectors>("events.json");

export function vectorCase(name: string): PaymentCase {
  const found = paymentVectors.cases.find((c) => c.name === name);
  if (found === undefined) throw new Error(`no hay caso ${name} en payment_v2.json`);
  return found;
}

export function field(event: VectorEvent, name: string): string | number | boolean {
  const found = event.data.fields.find((f) => f.name === name);
  if (found === undefined) throw new Error(`el evento ${event.name} no tiene el dato ${name}`);
  return found.value;
}
