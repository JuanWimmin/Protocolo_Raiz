import { readFile } from "node:fs/promises";
import { describe, expect, it } from "vitest";
import { TtlError } from "../src/errors.ts";
import { PENDING, parseManifest, pendingFields } from "../src/manifest.ts";
import { MANIFEST_FILE, POCKET_MANIFEST_FILE, unfilledManifest } from "./helpers/scenario.ts";

async function committed(): Promise<Record<string, any>> {
  return JSON.parse(await readFile(MANIFEST_FILE, "utf8")) as Record<string, any>;
}

/** Lo que dice el validador de un manifiesto, o "" si lo acepta. */
function problems(raw: unknown): string {
  try {
    parseManifest(raw, "ttl-manifest.json");
    return "";
  } catch (e) {
    expect(e).toBeInstanceOf(TtlError);
    expect((e as TtlError).code).toBe("MANIFEST");
    return (e as TtlError).message;
  }
}

/** Una copia del manifiesto versionado con un cambio. */
async function edited(edit: (m: Record<string, any>) => void): Promise<Record<string, any>> {
  const m = await committed();
  edit(m);
  return m;
}

const classOf = (m: Record<string, any>, contract: string, variant: string): Record<string, any> =>
  (m["contracts"][contract]["classes"] as Record<string, any>[]).find((c) => c["variant"] === variant) as Record<string, any>;

describe("el manifiesto de v2", () => {
  it("tiene la forma del esquema raiz-ttl-manifest/1", async () => {
    const manifest = parseManifest(await committed(), "ttl-manifest.json");
    expect(Object.keys(manifest.contracts)).toEqual(["pool", "governance", "treasury", "rewards", "yield_adapter"]);
    expect(Object.keys(manifest.foreign)).toEqual(["asset"]);
    expect(manifest.networkPassphrase).toBe("Test SDF Network ; September 2015");
  });

  it("antes de un despliegue lleva el relleno a la vista: los cinco ID, los cinco hashes y el ID del activo", async () => {
    const manifest = parseManifest(JSON.parse(await unfilledManifest()), "ttl-manifest.json");
    expect(PENDING).toBe("PENDIENTE-DESPLIEGUE-V2");
    expect(pendingFields(manifest)).toEqual([
      "contracts.pool.id",
      "contracts.pool.wasmHash",
      "contracts.governance.id",
      "contracts.governance.wasmHash",
      "contracts.treasury.id",
      "contracts.treasury.wasmHash",
      "contracts.rewards.id",
      "contracts.rewards.wasmHash",
      "contracts.yield_adapter.id",
      "contracts.yield_adapter.wasmHash",
      "foreign.asset.id",
    ]);
  });

  it("enumera Proposal(n) con range ProposalCount y sin when, como dice key-classes.json", async () => {
    const proposal = classOf(await committed(), "governance", "Proposal");
    expect(proposal["enumerate"]).toEqual({ rule: "range", counter: { contract: "governance", variant: "ProposalCount" } });
    expect(proposal["when"]).toBeUndefined();
    expect(proposal["lifecycle"]).toBe("debe-vivir");
  });
});

describe("el manifiesto de pocket", () => {
  const pocket = async () => parseManifest(JSON.parse(await readFile(POCKET_MANIFEST_FILE, "utf8")), "pocket-manifest.json");

  it("es del mismo esquema, con un solo contrato, sin relleno y con su saldo en el contrato del activo", async () => {
    const manifest = await pocket();
    expect(Object.keys(manifest.contracts)).toEqual(["pocket"]);
    expect(pendingFields(manifest)).toEqual([]);
    expect(manifest.contracts["pocket"]?.config).toEqual({ pool: "pool", asset: "asset.contract" });
    expect(manifest.foreign["asset"]?.classes).toEqual([
      expect.objectContaining({ variant: "Balance", lifecycle: "debe-vivir", optional: true, enumerate: { rule: "static", keys: [[{ deployments: "contracts.pocket.id" }]] } }),
    ]);
  });

  it("el registro de un bolsillo y sus llaves no se enumeran: viven hasta su plazo", async () => {
    const persistent = (await pocket()).contracts["pocket"]?.classes.filter((c) => c.durability === "persistent");
    expect(persistent?.map((c) => [c.variant, c.lifecycle, c.enumerate])).toEqual([
      ["Pocket", "vive-hasta-su-plazo", null],
      ["Key", "vive-hasta-su-plazo", null],
    ]);
  });
});

describe("un manifiesto mal formado", () => {
  it("si no es un objeto, lo dice", () => {
    expect(problems([])).toContain("ttl-manifest.json: no es un objeto JSON");
  });

  it("dice qué campo falla y por qué", async () => {
    const cases: [string, (m: Record<string, any>) => void, string][] = [
      ["esquema", (m) => (m["schema"] = "raiz-ttl-manifest/2"), 'schema: tiene que ser "raiz-ttl-manifest/1" y es "raiz-ttl-manifest/2"'],
      ["frase de red", (m) => delete m["networkPassphrase"], "networkPassphrase: falta"],
      ["campo desconocido", (m) => (m["contract"] = {}), "contract: campo desconocido"],
      ["ID", (m) => (m["contracts"]["pool"]["id"] = "CPOOL"), "contracts.pool.id: no es un ID de contrato (C…) ni el relleno PENDIENTE-DESPLIEGUE-V2"],
      ["hash", (m) => (m["contracts"]["pool"]["wasmHash"] = "ABC"), "contracts.pool.wasmHash: no es un hash de 64 cifras hexadecimales en minúscula ni el relleno"],
      ["durabilidad", (m) => (m["contracts"]["pool"]["classes"][7]["durability"] = "temporary"), 'contracts.pool.classes[7].durability: tiene que ser "instance" o "persistent"'],
      ["ciclo de vida", (m) => (m["contracts"]["pool"]["classes"][7]["lifecycle"] = "vive"), 'contracts.pool.classes[7].lifecycle: tiene que ser "debe-vivir", "puede-archivarse" o "vive-hasta-su-plazo"'],
      ["tipo de argumento", (m) => (m["contracts"]["pool"]["classes"][7]["args"] = ["String"]), 'contracts.pool.classes[7].args[0]: el tipo "String" no está entre los que la CLI sabe codificar'],
      ["regla", (m) => (m["contracts"]["pool"]["classes"][7]["enumerate"] = { rule: "each" }), 'contracts.pool.classes[7].enumerate.rule: tiene que ser "static", "forEach", "range" o "list"'],
      [
        "fuente que no existe",
        (m) => (m["contracts"]["pool"]["classes"][7]["enumerate"]["source"]["variant"] = "Territories"),
        "contracts.pool.classes[7].enumerate.source: pool no tiene la clase Territories",
      ],
      [
        "contador que no es static",
        (m) => (classOf(m, "governance", "Proposal")["enumerate"]["counter"]["variant"] = "Census"),
        "contracts.governance.classes[5].enumerate.counter: governance.Census no es un contador: tiene que ser una clase persistente con la regla static y sin argumentos",
      ],
      [
        "static con argumentos",
        (m) => (classOf(m, "governance", "ProposalCount")["args"] = ["u64"]),
        "contracts.governance.classes[6]: una clase static sin keys no lleva argumentos",
      ],
      [
        "debe vivir sin enumerarse",
        (m) => (classOf(m, "treasury", "TotalExecutions")["enumerate"] = null),
        "contracts.treasury.classes[6].enumerate: una clase que debe vivir tiene que enumerarse",
      ],
      [
        "puede archivarse y se enumera",
        (m) => (classOf(m, "governance", "Vote")["enumerate"] = { rule: "list", list: "votos" }),
        "contracts.governance.classes[9].enumerate: una clase que puede archivarse no se enumera (null)",
      ],
      [
        "vive hasta su plazo y se enumera",
        (m) => (classOf(m, "governance", "Proposal")["lifecycle"] = "vive-hasta-su-plazo"),
        "contracts.governance.classes[5].enumerate: una clase que vive hasta su plazo no se enumera (null): la mantiene su contrato",
      ],
      [
        "clase repetida",
        (m) => m["contracts"]["rewards"]["classes"].push(classOf(m, "rewards", "RewardCount")),
        "contracts.rewards.classes[9].variant: RewardCount ya está en rewards",
      ],
      [
        "when en una clase de instancia",
        (m) => (classOf(m, "pool", "Admin")["when"] = { field: "status", in: ["Active"] }),
        "contracts.pool.classes[0]: una clase de instancia solo admite la regla static, sin argumentos ni when",
      ],
      [
        "when sin valores",
        (m) => (classOf(m, "governance", "Proposal")["when"] = { field: "status", in: [] }),
        "contracts.governance.classes[5].when.in: tiene que ser una lista de valores no vacía",
      ],
      [
        "lista sin nombre",
        (m) => (classOf(m, "governance", "Credential")["enumerate"] = { rule: "list" }),
        "contracts.governance.classes[4].enumerate.list: falta",
      ],
      [
        "referencia de config() a otro campo",
        (m) => (m["contracts"]["pool"]["config"]["treasury"] = "contracts.tesoreria.id"),
        'contracts.pool.config.treasury: "contracts.tesoreria.id" no es un campo del archivo de despliegue',
      ],
      [
        "clave static ajena con argumentos de más",
        (m) => (m["foreign"]["asset"]["classes"][0]["enumerate"]["keys"][0].push("CA")),
        "foreign.asset.classes[0].enumerate.keys[0]: lleva 2 argumentos y la clase tiene 1",
      ],
      [
        "ajeno con otra regla",
        (m) => (m["foreign"]["asset"]["classes"][0]["enumerate"] = { rule: "list", list: "saldos" }),
        "foreign.asset.classes[0].enumerate.rule: una clase ajena solo admite static",
      ],
    ];
    for (const [what, edit, expected] of cases) {
      expect(problems(await edited(edit)), what).toContain(expected);
    }
  });

  it("detecta un ciclo de forEach", async () => {
    const m = await edited((m) => {
      classOf(m, "pool", "AllTerritories")["args"] = ["BytesN<32>"];
      classOf(m, "pool", "AllTerritories")["enumerate"] = { rule: "forEach", source: { contract: "pool", variant: "Territory" } };
    });
    expect(problems(m)).toContain("forEach en ciclo: pool.Territory → pool.AllTerritories → pool.Territory");
  });

  it("junta todos los problemas en un solo error", async () => {
    const m = await edited((m) => {
      m["schema"] = "otro";
      m["contracts"]["pool"]["id"] = "x";
    });
    const message = problems(m);
    expect(message).toContain("schema:");
    expect(message).toContain("contracts.pool.id:");
  });
});
