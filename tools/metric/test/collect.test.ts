import { mkdir, readdir, stat, writeFile } from "node:fs/promises";
import { basename, dirname, join, resolve } from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { type ArchivedPage, contentSha256, type MetricFile } from "../src/archive.ts";
import { eventFilters } from "../src/chain.ts";
import { collect, type CollectOptions } from "../src/collect.ts";
import { MetricError } from "../src/errors.ts";
import { PAYMENT_V2_TOPIC } from "../src/payment-v2.ts";
import type { MetricRpc } from "../src/rpc.ts";
import { verifyArchive } from "../src/verify.ts";
import { endOfLedger, FakeRpc, idOf, rpcError, TESTNET_PASSPHRASE, txHashFor } from "./helpers/fake-rpc.ts";
import {
  exampleChain,
  exampleRpc,
  noSleep,
  OTHER_CONTRACT,
  payment,
  POOL,
  RANGE,
  readJsonFile,
  removeTempDirs,
  tempDir,
  writeDeployments,
} from "./helpers/scenario.ts";

afterEach(removeTempDirs);

interface Setup {
  dir: string;
  out: string;
  options: (rpc: MetricRpc, extra?: Partial<CollectOptions>) => CollectOptions;
}

async function setup(): Promise<Setup> {
  const dir = await tempDir();
  const deploymentsPath = await writeDeployments(dir);
  const out = join(dir, "evidence", "e3", "metric");
  return {
    dir,
    out,
    options: (rpc, extra = {}) => ({
      rpc,
      rpcUrl: "https://soroban-testnet.stellar.org/ruta?clave=secreta",
      deploymentsPath,
      ...RANGE,
      out,
      sleep: noSleep,
      now: () => new Date("2026-12-16T12:00:00Z"),
      ...extra,
    }),
  };
}

async function failure(promise: Promise<unknown>): Promise<MetricError> {
  try {
    await promise;
  } catch (e) {
    expect(e).toBeInstanceOf(MetricError);
    return e as MetricError;
  }
  throw new Error("se esperaba que collect fallara");
}

async function exists(path: string): Promise<boolean> {
  try {
    await stat(path);
    return true;
  } catch {
    return false;
  }
}

/** Lo que queda en la carpeta de la evidencia: ni la de destino ni temporales si falló. */
async function leftovers(out: string): Promise<string[]> {
  try {
    return await readdir(join(out, ".."));
  } catch {
    return [];
  }
}

describe("collect", () => {
  it("lee todo el rango por ID de contrato y tema, aplica la definición y archiva páginas y metric.json", async () => {
    const { out, options } = await setup();
    const rpc = exampleRpc();
    const metric = await collect(options(rpc));

    expect(metric).toMatchObject({
      schema: "raiz-metric/1",
      definition: "docs/metric.md",
      network: "testnet",
      networkPassphrase: TESTNET_PASSPHRASE,
      contract: POOL,
      event: "payment_v2",
      fromLedger: 1010,
      toLedger: 1090,
      total: 6,
      contributing: 5,
      ratio: 5 / 6,
      rpc: { origin: "https://soroban-testnet.stellar.org", oldestLedger: 1000, latestLedger: 1100 },
      events: { served: 7, duplicates: 0, excluded: { notContract: 0, otherContract: 0, otherTopic: 0, failedCall: 0, outOfRange: 1 } },
      collectedAt: "2026-12-16T12:00:00.000Z",
      tool: { name: "raiz-metric" },
    });
    // Ventanas de 30 ledgers: [1010, 1040), [1039, 1069), [1068, 1098).
    expect(rpc.requests).toEqual([
      { filters: eventFilters(POOL), startLedger: 1010, limit: 200 },
      { filters: eventFilters(POOL), cursor: endOfLedger(1039), limit: 200 },
      { filters: eventFilters(POOL), cursor: endOfLedger(1068), limit: 200 },
    ]);
    expect(eventFilters(POOL)).toEqual([{ type: "contract", contractIds: [POOL], topics: [[PAYMENT_V2_TOPIC, "**"]] }]);

    expect((await readdir(out)).sort()).toEqual(["metric.json", "pages"]);
    expect((await readdir(join(out, "pages"))).sort()).toEqual(["0001.json", "0002.json", "0003.json"]);
    expect(await readJsonFile<MetricFile>(join(out, "metric.json"))).toEqual(metric);
    const page = await readJsonFile<{ request: unknown; response: { events: unknown[]; cursor: string } }>(join(out, "pages", "0001.json"));
    expect(page.request).toEqual(rpc.requests[0]);
    expect(page.response.cursor).toBe(endOfLedger(1039));
    expect(contentSha256(page)).toBe(metric.pages[0]?.sha256);
    // La URL del RPC queda sin ruta ni consulta.
    expect(JSON.stringify(metric)).not.toContain("secreta");
  });

  it("deduplica el mismo evento servido dos veces por solaparse dos páginas", async () => {
    const { out, options } = await setup();
    const rpc = exampleRpc({ scanLimit: 10_000 });
    // Páginas de 2: la primera trae 1010 y 1020/tx3, pero su cursor apunta al primero; la segunda vuelve a servir el de 1020/tx3.
    rpc.alterResponse = (call, response) => (call === 1 ? { ...response, cursor: response.events[0]?.id ?? response.cursor } : response);
    const metric = await collect(options(rpc, { pageLimit: 2 }));
    expect(metric).toMatchObject({ total: 6, contributing: 5, events: { duplicates: 1, served: 8 } });
    expect(rpc.requests[1]).toMatchObject({ cursor: idOf(payment("contribution-on", 1010, 1)) });
    // El archivo guarda las dos copias tal como llegaron, y verify llega al mismo valor.
    expect(await verifyArchive(out)).toMatchObject({ status: "ok", metric: { total: 6, contributing: 5 } });
  });

  describe("paginación en el borde", () => {
    it("una página que se llena en el último ledger del rango no pierde lo que queda de ese ledger", async () => {
      const { options } = await setup();
      const events = [
        payment("contribution-on", 1010, 1),
        payment("contribution-off", 1050, 1),
        payment("contribution-on", 1090, 1),
        payment("rounds-to-zero", 1090, 2),
      ];
      const rpc = new FakeRpc({ events, oldestLedger: 1000, latestLedger: 1100 });
      const metric = await collect(options(rpc, { pageLimit: 3 }));
      // La página llena devuelve el id de su último evento (1090, tx 1): ese ledger puede tener más y se pide otra.
      expect(rpc.requests).toHaveLength(2);
      expect(rpc.requests[1]).toMatchObject({ cursor: idOf(events[2] as (typeof events)[number]) });
      expect(metric).toMatchObject({ total: 4, contributing: 3, events: { served: 4, duplicates: 0 } });
    });

    it("una página que se llena justo con el último evento del rango no repite nada", async () => {
      const { options } = await setup();
      const events = [payment("contribution-on", 1010, 1), payment("contribution-off", 1050, 1), payment("contribution-on", 1090, 1)];
      const rpc = new FakeRpc({ events, oldestLedger: 1000, latestLedger: 1100 });
      const metric = await collect(options(rpc, { pageLimit: 3 }));
      expect(rpc.requests).toHaveLength(2);
      expect(metric).toMatchObject({ total: 3, contributing: 2, events: { served: 3, duplicates: 0 } });
    });

    it("varios eventos de un mismo ledger repartidos entre páginas de uno", async () => {
      const { options } = await setup();
      const events = [1, 2, 3, 4].map((tx) => payment(tx % 2 === 0 ? "contribution-off" : "rounds-to-zero", 1050, tx));
      const rpc = new FakeRpc({ events, oldestLedger: 1000, latestLedger: 1100 });
      const metric = await collect(options(rpc, { pageLimit: 1 }));
      expect(metric).toMatchObject({ total: 4, contributing: 2, events: { served: 4, duplicates: 0 } });
      expect(rpc.requests).toHaveLength(5);
      expect(metric.pages).toHaveLength(5);
    });

    it("un rango más largo que lo que el RPC recorre por llamada sigue el cursor aunque las páginas vengan vacías", async () => {
      const { options } = await setup();
      const rpc = new FakeRpc({ events: [payment("contribution-on", 1089, 1)], oldestLedger: 1000, latestLedger: 1100, scanLimit: 10 });
      const metric = await collect(options(rpc));
      // [1010, 1020), [1019, 1029) … hasta que el cursor recorre 1090.
      expect(rpc.requests).toHaveLength(9);
      expect(metric).toMatchObject({ total: 1, contributing: 1 });
    });

    it("un rango que acaba en el último ledger del RPC", async () => {
      const { options } = await setup();
      const events = [payment("contribution-on", 1095, 1), payment("contribution-off", 1100, 1)];
      const rpc = new FakeRpc({ events, oldestLedger: 1000, latestLedger: 1100 });
      const metric = await collect(options(rpc, { fromLedger: 1095, toLedger: 1100 }));
      expect(metric).toMatchObject({ total: 2, contributing: 1, fromLedger: 1095, toLedger: 1100 });
      expect(rpc.requests).toHaveLength(1);
    });

    it("un rango de un solo ledger que es el más antiguo que conserva el RPC", async () => {
      const { options } = await setup();
      const rpc = new FakeRpc({ events: [payment("contribution-on", 1000, 1), payment("contribution-on", 1001, 1)], oldestLedger: 1000, latestLedger: 1100 });
      const metric = await collect(options(rpc, { fromLedger: 1000, toLedger: 1000 }));
      expect(metric).toMatchObject({ total: 1, contributing: 1, events: { excluded: { outOfRange: 1 } } });
    });
  });

  it("con un RPC que no filtra, los eventos de otro contrato o con otro tema 0 no cuentan", async () => {
    const { options } = await setup();
    const rpc = exampleRpc({ applyFilters: false });
    const metric = await collect(options(rpc));
    expect(metric).toMatchObject({ total: 6, contributing: 5 });
    expect(metric.events.excluded).toEqual({ notContract: 0, otherContract: 1, otherTopic: 1, failedCall: 0, outOfRange: 1 });
  });

  it("un evento de una transacción fallida servido por el RPC no cuenta", async () => {
    const { options } = await setup();
    const rpc = exampleRpc({
      events: [
        ...exampleChain(),
        payment("contribution-off", 1060, 7, { inSuccessfulContractCall: false, txHash: txHashFor("fallida") }),
      ],
    });
    const metric = await collect(options(rpc));
    expect(metric).toMatchObject({ total: 6, contributing: 5, events: { excluded: { failedCall: 1 } } });
  });

  it("rango fuera de la retención: falla diciendo qué conserva el RPC y no escribe nada", async () => {
    const { out, options } = await setup();
    const rpc = exampleRpc({ oldestLedger: 1011 });
    const error = await failure(collect(options(rpc)));
    expect(error.code).toBe("RETENTION");
    expect(error.message).toContain("1011");
    expect(error.message).toContain("1010");
    expect(rpc.requests).toHaveLength(0);
    expect(await leftovers(out)).toEqual([]);
  });

  it("si la retención avanza entre getHealth y getEvents, falla por retención", async () => {
    const { out, options } = await setup();
    const rpc = exampleRpc();
    // getHealth dice que conserva desde 1000; cuando llega la primera petición ya conserva desde 1012.
    rpc.failGetEvents = (call) => {
      if (call === 1) {
        rpc.oldestLedger = 1012;
        return rpcError(-32600, "startLedger must be within the ledger range: 1012 - 1100");
      }
      return undefined;
    };
    const error = await failure(collect(options(rpc)));
    expect(error.code).toBe("RETENTION");
    expect(rpc.requests).toHaveLength(1);
    expect(await leftovers(out)).toEqual([]);
  });

  it("si la primera página dice que el RPC ya no conserva desde, falla por retención aunque getEvents no dé error", async () => {
    const { out, options } = await setup();
    const rpc = exampleRpc();
    // getHealth dice que conserva desde 1000, pero la primera página llega diciendo que ya conserva desde 1011.
    rpc.alterResponse = (call, response) => (call === 1 ? { ...response, oldestLedger: 1011 } : response);
    const error = await failure(collect(options(rpc)));
    expect(error.code).toBe("RETENTION");
    expect(error.message).toContain("conserva desde el ledger 1011 y el rango empieza en el 1010");
    expect(rpc.requests).toHaveLength(1);
    expect(await leftovers(out)).toEqual([]);
  });

  it("si el rango todavía no terminó, falla", async () => {
    const { options } = await setup();
    const error = await failure(collect(options(exampleRpc({ latestLedger: 1089, scanLimit: 30 }))));
    expect(error.code).toBe("RANGE_OPEN");
  });

  it("si el RPC es de otra red, falla antes de leer eventos", async () => {
    const { options } = await setup();
    const rpc = exampleRpc({ passphrase: "Public Global Stellar Network ; September 2015" });
    expect((await failure(collect(options(rpc)))).code).toBe("NETWORK");
    expect(rpc.requests).toHaveLength(0);
  });

  it("con un deployments.json de esquema 1, falla", async () => {
    const { dir, options } = await setup();
    const v1 = join(dir, "deployments.v1.json");
    await writeFile(v1, JSON.stringify({ network: "testnet", pool: POOL }), "utf8");
    const error = await failure(collect(options(exampleRpc(), { deploymentsPath: v1 })));
    expect(error.code).toBe("DEPLOYMENTS");
    expect(error.message).toContain("raiz-deployments/2");
  });

  it("un fallo pasajero del RPC se reintenta", async () => {
    const { options } = await setup();
    const rpc = exampleRpc();
    rpc.failGetEvents = (call) => (call === 2 ? rpcError(-32001, "request exceeded processing limit threshold") : undefined);
    const metric = await collect(options(rpc));
    expect(metric).toMatchObject({ total: 6, contributing: 5 });
    expect(metric.pages).toHaveLength(3);
    expect(rpc.requests).toHaveLength(4);
  });

  it("un fallo a mitad no deja archivos", async () => {
    const { out, options } = await setup();
    const rpc = exampleRpc();
    rpc.failGetEvents = (call) => (call >= 2 ? new Error("se cortó la conexión") : undefined);
    const error = await failure(collect(options(rpc)));
    expect(error.code).toBe("RPC");
    expect(error.message).toContain("se cortó la conexión");
    expect(rpc.requests).toHaveLength(4);
    expect(await leftovers(out)).toEqual([]);
  });

  it("escribe en una carpeta temporal junto a la de destino y la renombra al final", async () => {
    const { out, options } = await setup();
    // Lo que se ve justo antes de renombrar. Se anota y se comprueba fuera: un expect que fallara aquí dentro lo recogería collect.
    const seen = { tmp: "", contents: [] as string[], destinationExisted: true };
    await collect(
      options(exampleRpc(), {
        hooks: {
          beforeRename: async (dir) => {
            seen.tmp = dir;
            seen.contents = (await readdir(dir)).sort();
            seen.destinationExisted = await exists(out);
          },
        },
      }),
    );
    expect(dirname(resolve(seen.tmp))).toBe(dirname(resolve(out)));
    expect(resolve(seen.tmp)).not.toBe(resolve(out));
    expect(seen.contents).toEqual(["metric.json", "pages"]);
    expect(seen.destinationExisted).toBe(false);
    expect(await exists(seen.tmp)).toBe(false);
    expect(await leftovers(out)).toEqual([basename(out)]);
  });

  it("un fallo al escribir no deja ni la carpeta temporal ni la de destino", async () => {
    const { out, options } = await setup();
    const seen = { tmp: "", destinationExisted: true };
    const error = await failure(
      collect(
        options(exampleRpc(), {
          hooks: {
            beforeRename: async (dir) => {
              seen.tmp = dir;
              seen.destinationExisted = await exists(out);
              throw new Error("disco lleno");
            },
          },
        }),
      ),
    );
    expect(error.code).toBe("ARCHIVE");
    expect(error.message).toContain("disco lleno");
    expect(seen.tmp).not.toBe("");
    expect(seen.destinationExisted).toBe(false);
    expect(await leftovers(out)).toEqual([]);
  });

  it("no sobrescribe una métrica ya archivada", async () => {
    const { out, options } = await setup();
    await mkdir(out, { recursive: true });
    await writeFile(join(out, "metric.json"), "{}", "utf8");
    const rpc = exampleRpc();
    const error = await failure(collect(options(rpc)));
    expect(error.code).toBe("ARCHIVE");
    expect(rpc.requests).toHaveLength(0);
  });

  it("acepta una carpeta de destino vacía", async () => {
    const { out, options } = await setup();
    await mkdir(out, { recursive: true });
    const metric = await collect(options(exampleRpc()));
    expect(metric.total).toBe(6);
    expect((await readdir(out)).sort()).toEqual(["metric.json", "pages"]);
  });

  it("acepta una carpeta de destino con solo .gitkeep y la cambia por la métrica", async () => {
    const { out, options } = await setup();
    await mkdir(out, { recursive: true });
    await writeFile(join(out, ".gitkeep"), "", "utf8");
    const metric = await collect(options(exampleRpc()));
    expect(metric.total).toBe(6);
    expect((await readdir(out)).sort()).toEqual(["metric.json", "pages"]);
    expect(await verifyArchive(out)).toMatchObject({ status: "ok" });
  });

  it("si el RPC devuelve un cursor por delante de su último ledger, falla", async () => {
    const { out, options } = await setup();
    const rpc = exampleRpc();
    rpc.alterResponse = (call, response) => (call === 1 ? { ...response, cursor: endOfLedger(1200) } : response);
    const error = await failure(collect(options(rpc)));
    expect(error.code).toBe("RPC");
    expect(error.message).toContain("por delante del último que dice tener (1100)");
    expect(await leftovers(out)).toEqual([]);
  });

  it("si el RPC devuelve un cursor por detrás de lo pedido, falla en vez de volver atrás", async () => {
    const { out, options } = await setup();
    const behindStart = exampleRpc();
    behindStart.alterResponse = (call, response) => (call === 1 ? { ...response, cursor: endOfLedger(1005) } : response);
    const first = await failure(collect(options(behindStart)));
    expect(first.code).toBe("RPC");
    expect(first.message).toContain("por detrás del pedido (1010)");
    const behindCursor = exampleRpc();
    behindCursor.alterResponse = (call, response) => (call === 2 ? { ...response, cursor: endOfLedger(1020) } : response);
    const second = await failure(collect(options(behindCursor)));
    expect(second.code).toBe("RPC");
    expect(second.message).toContain("por detrás del pedido (1039)");
    expect(behindCursor.requests).toHaveLength(2);
    expect(await leftovers(out)).toEqual([]);
  });

  describe("un cursor que no avanza", () => {
    it("un nodo atrasado detrás del balanceador repite el cursor antes de hasta: falla con RPC y no escribe nada", async () => {
      const { out, options } = await setup();
      const events = [payment("contribution-on", 1050, 1), payment("contribution-off", 1085, 1)];
      // getHealth lo contesta un nodo que va por el 1100; getEvents, uno que se quedó en el 1080.
      const ahead = new FakeRpc({ events, oldestLedger: 1000, latestLedger: 1100 });
      const behind = new FakeRpc({ events, oldestLedger: 1000, latestLedger: 1080 });
      const rpc: MetricRpc = {
        getNetwork: () => ahead.getNetwork(),
        getHealth: () => ahead.getHealth(),
        getEvents: (request) => behind.getEvents(request),
      };
      const waits: number[] = [];
      const sleep = async (ms: number) => {
        waits.push(ms);
      };
      const error = await failure(collect(options(rpc, { sleep })));
      expect(error.code).toBe("RPC");
      expect(error.message).toContain("no avanza del ledger 1080 y el rango acaba en el 1090");
      // La primera página y tres intentos con el mismo cursor, con una espera entre ellos.
      expect(behind.requests.map((request) => request.cursor)).toEqual([undefined, endOfLedger(1080), endOfLedger(1080), endOfLedger(1080)]);
      expect(waits).toEqual([2_000, 5_000]);
      expect(await leftovers(out)).toEqual([]);
    });

    it("un cursor que se repite una vez y luego avanza: los conteos salen bien y la página repetida no se archiva", async () => {
      const { out, options } = await setup();
      const rpc = exampleRpc();
      // La segunda petición la atiende un nodo que aún va por el 1039: devuelve el mismo cursor y ningún evento.
      rpc.alterResponse = (call, response) => (call === 2 ? { ...response, events: [], cursor: endOfLedger(1039), latestLedger: 1039 } : response);
      const metric = await collect(options(rpc));
      expect(metric).toMatchObject({ total: 6, contributing: 5, events: { served: 7, duplicates: 0 }, rpc: { latestLedger: 1100 } });
      expect(rpc.requests).toHaveLength(4);
      expect(rpc.requests[2]).toEqual(rpc.requests[1]);
      // Las mismas tres páginas que sin el tropiezo: ninguna es la repetida.
      expect(metric.pages.map((page) => page.file)).toEqual(["pages/0001.json", "pages/0002.json", "pages/0003.json"]);
      const archived: ArchivedPage[] = [];
      for (const page of metric.pages) archived.push(await readJsonFile<ArchivedPage>(join(out, page.file)));
      expect(archived.map((page) => page.response.cursor)).toEqual([endOfLedger(1039), endOfLedger(1068), endOfLedger(1097)]);
      expect(archived.map((page) => page.response.latestLedger)).toEqual([1100, 1100, 1100]);
      expect(await verifyArchive(out)).toMatchObject({ status: "ok" });
    });
  });

  it("no escribe una carpeta que verify rechazaría: antes de escribir pasa la misma comprobación de cadena", async () => {
    const { out, options } = await setup();
    const real = exampleRpc();
    // Un RPC que retoca la petición que recibe: le quita el contrato al filtro. El bucle no lo ve; la cadena, sí.
    const rpc: MetricRpc = {
      getNetwork: () => real.getNetwork(),
      getHealth: () => real.getHealth(),
      getEvents: async (request) => {
        const response = await real.getEvents(request);
        for (const filter of request.filters) delete filter.contractIds;
        return response;
      },
    };
    const error = await failure(collect(options(rpc)));
    expect(error.code).toBe("ARCHIVE");
    expect(error.message).toContain("pages/0001.json: la petición no lleva el filtro del Pool y payment_v2");
    expect(await leftovers(out)).toEqual([]);
  });

  it("los eventos de otro contrato quedan fuera aunque el RPC los sirva en la misma página", async () => {
    const { options } = await setup();
    const rpc = new FakeRpc({
      events: [payment("contribution-on", 1050, 1, { contractId: OTHER_CONTRACT, txHash: txHashFor("x") })],
      oldestLedger: 1000,
      latestLedger: 1100,
      applyFilters: false,
    });
    const metric = await collect(options(rpc));
    expect(metric).toMatchObject({ total: 0, contributing: 0, ratio: "sin datos" });
  });
});
