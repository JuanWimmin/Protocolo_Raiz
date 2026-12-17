/**
 * El archivo de una lista (`raiz-ttl-list/1`): los elementos de una clase con la regla `list`,
 * que la cadena no guarda en ninguna entrada índice y que entrega quien opera. Es la regla de
 * las credenciales: el relayer la exportará desde su índice de eventos.
 *
 *   {
 *     "schema": "raiz-ttl-list/1",
 *     "list": "credentials",
 *     "contract": "C…",            el contrato de la clase (el de deployments.json)
 *     "variant": "Credential",     la clase
 *     "ledger": 123456,            opcional: hasta qué ledger miró quien la exportó
 *     "items": [["G…"], ["G…"]]    un elemento por clave, con un valor por argumento
 *   }
 *
 * Aquí se comprueba la forma; que cuadre con su clase (contrato, variante, tipos y repetidos)
 * se comprueba al enumerar, con el manifiesto y `deployments.json` a mano.
 */
import { readFile } from "node:fs/promises";
import { contentSha256 } from "./canonical.ts";
import { TtlError } from "./errors.ts";

export const LIST_SCHEMA = "raiz-ttl-list/1";

export interface OperatorList {
  name: string;
  path: string;
  contract: string;
  variant: string;
  ledger?: number | undefined;
  items: string[][];
  /** SHA-256 del contenido, en JSON canónico: va al plan. */
  sha256: string;
}

export async function readList(name: string, path: string): Promise<OperatorList> {
  const fail = (what: string): never => {
    throw new TtlError("LIST", `${path} (lista ${name}): ${what}`);
  };
  let raw: unknown;
  try {
    raw = JSON.parse(await readFile(path, "utf8"));
  } catch (e) {
    return fail(e instanceof SyntaxError ? `no es JSON (${e.message})` : `no se puede leer (${(e as Error).message})`);
  }
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) return fail("no es un objeto JSON");
  const o = raw as Record<string, unknown>;
  for (const key of Object.keys(o)) if (!["schema", "list", "contract", "variant", "ledger", "items"].includes(key)) fail(`${key}: campo desconocido`);
  if (o["schema"] !== LIST_SCHEMA) fail(`no es del esquema ${LIST_SCHEMA} (dice ${JSON.stringify(o["schema"] ?? null)})`);
  if (o["list"] !== name) fail(`dice ser la lista ${JSON.stringify(o["list"] ?? null)} y se pasó como ${name}`);
  const text = (value: unknown, field: string): string => (typeof value === "string" && value !== "" ? value : fail(`${field} falta o no es un texto`));
  const ledger = o["ledger"];
  if (ledger !== undefined && (typeof ledger !== "number" || !Number.isSafeInteger(ledger) || ledger < 1)) fail("ledger tiene que ser un número de ledger");
  if (!Array.isArray(o["items"])) return fail("items falta o no es una lista");
  const items = (o["items"] as unknown[]).map((item, i) =>
    Array.isArray(item) && item.every((v) => typeof v === "string") ? (item as string[]) : fail(`items[${i}] tiene que ser una lista de textos, uno por argumento`),
  );
  return {
    name,
    path,
    contract: text(o["contract"], "contract"),
    variant: text(o["variant"], "variant"),
    ledger: ledger as number | undefined,
    items,
    sha256: contentSha256(raw),
  };
}
