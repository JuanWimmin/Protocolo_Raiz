import { mkdir, readdir, readFile, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { xdr } from "@stellar/stellar-sdk";
import { afterEach, describe, expect, it } from "vitest";
import { type ArchivedPage, contentSha256, jsonText, type MetricFile, pageFile } from "../src/archive.ts";
import { collect } from "../src/collect.ts";
import { PAYMENT_V2_TOPIC } from "../src/payment-v2.ts";
import { verifyArchive, type VerifyResult } from "../src/verify.ts";
import { TESTNET_PASSPHRASE, toRawEvent, txHashFor } from "./helpers/fake-rpc.ts";
import {
  exampleRpc,
  noSleep,
  OTHER_POOL,
  payment,
  POOL,
  RANGE,
  readJsonFile,
  removeTempDirs,
  tempDir,
  withField,
  writeDeployments,
} from "./helpers/scenario.ts";

afterEach(removeTempDirs);

/** Una métrica archivada de la cadena de ejemplo: 6 pagos, 5 encendidos, 3 páginas. */
async function archived(): Promise<string> {
  const dir = await tempDir();
  const out = join(dir, "metric");
  await collect({
    rpc: exampleRpc(),
    rpcUrl: "https://soroban-testnet.stellar.org",
    deploymentsPath: await writeDeployments(dir),
    ...RANGE,
    out,
    sleep: noSleep,
  });
  return out;
}

async function readPage(dir: string, n: number): Promise<ArchivedPage> {
  return readJsonFile<ArchivedPage>(join(dir, "pages", `000${n}.json`));
}

/** Reescribe una página. Con `updateDigest`, también su huella en metric.json, como haría quien quisiera que no se note. */
async function rewritePage(dir: string, n: number, page: ArchivedPage, updateDigest: boolean): Promise<void> {
  await writeFile(join(dir, "pages", `000${n}.json`), jsonText(page), "utf8");
  if (!updateDigest) return;
  const metric = await readJsonFile<MetricFile>(join(dir, "metric.json"));
  const entry = metric.pages[n - 1];
  if (entry === undefined) throw new Error(`metric.json no lista la página ${n}`);
  entry.sha256 = contentSha256(page);
  await writeFile(join(dir, "metric.json"), jsonText(metric), "utf8");
}

/** Reescribe todas las páginas y la lista de metric.json con sus huellas, como haría quien quisiera que no se note. */
async function rewriteArchive(dir: string, pages: readonly ArchivedPage[]): Promise<void> {
  await rm(join(dir, "pages"), { recursive: true });
  await mkdir(join(dir, "pages"));
  for (const [index, page] of pages.entries()) await writeFile(join(dir, pageFile(index)), jsonText(page), "utf8");
  const metric = await readJsonFile<MetricFile>(join(dir, "metric.json"));
  metric.pages = pages.map((page, index) => ({ file: pageFile(index), sha256: contentSha256(page) }));
  await writeFile(join(dir, "metric.json"), jsonText(metric), "utf8");
}

function problems(result: VerifyResult): string[] {
  expect(result.status).toBe("mismatch");
  return result.status === "mismatch" ? result.problems : [];
}

describe("verify", () => {
  it("recalcula la métrica archivada y coincide", async () => {
    const dir = await archived();
    const result = await verifyArchive(dir);
    expect(result.status).toBe("ok");
    if (result.status === "ok") expect(result.metric).toMatchObject({ total: 6, contributing: 5, ratio: 5 / 6 });
  });

  it("sin la carpeta dice que aún no hay métrica archivada", async () => {
    const dir = await tempDir();
    expect(await verifyArchive(join(dir, "no-existe"))).toEqual({ status: "absent", dir: join(dir, "no-existe") });
  });

  it("una carpeta vacía o con solo .gitkeep cuenta como ausente", async () => {
    const dir = await tempDir();
    const empty = join(dir, "vacia");
    await mkdir(empty);
    expect(await verifyArchive(empty)).toEqual({ status: "absent", dir: empty });
    const kept = join(dir, "con-gitkeep");
    await mkdir(kept);
    await writeFile(join(kept, ".gitkeep"), "", "utf8");
    expect(await verifyArchive(kept)).toEqual({ status: "absent", dir: kept });
  });

  it("no depende de los finales de línea del archivo (git en Windows)", async () => {
    const dir = await archived();
    for (const file of ["metric.json", "pages/0001.json", "pages/0002.json", "pages/0003.json"]) {
      const text = await readFile(join(dir, file), "utf8");
      await writeFile(join(dir, file), text.replaceAll("\n", "\r\n"), "utf8");
    }
    expect((await verifyArchive(dir)).status).toBe("ok");
  });

  describe("detecta un evento crudo cambiado", () => {
    it("la bandera de un pago, aunque se rehaga la huella: el recálculo no da lo mismo", async () => {
      const dir = await archived();
      const page = await readPage(dir, 1);
      const event = page.response.events[0];
      if (event === undefined) throw new Error("la página 1 no tiene eventos");
      event.value = withField(event.value, "contribute", false);
      await rewritePage(dir, 1, page, true);
      const found = problems(await verifyArchive(dir));
      expect(found.some((p) => p.startsWith("encendidos (contributing): metric.json dice 5 y el recálculo da 4"))).toBe(true);
      expect(found.some((p) => p.startsWith("cociente (ratio)"))).toBe(true);
    });

    it("el precio de un pago, que no cambia los conteos: lo delata la huella", async () => {
      const dir = await archived();
      const page = await readPage(dir, 2);
      const event = page.response.events[0];
      if (event === undefined) throw new Error("la página 2 no tiene eventos");
      event.value = withField(event.value, "price", 1n);
      await rewritePage(dir, 2, page, false);
      expect(problems(await verifyArchive(dir))).toEqual(["pages/0002.json: su contenido cambió (la huella no coincide con la de metric.json)"]);
    });
  });

  describe("detecta un evento de más", () => {
    it("un pago nuevo en una página", async () => {
      const dir = await archived();
      const page = await readPage(dir, 2);
      page.response.events.push(toRawEvent(payment("contribution-off", 1060, 9, { txHash: txHashFor("de-mas") })));
      await rewritePage(dir, 2, page, true);
      const found = problems(await verifyArchive(dir));
      expect(found).toContain("total: metric.json dice 6 y el recálculo da 7");
      expect(found).toContain("eventos servidos: metric.json dice 7 y el recálculo da 8");
    });

    it("una copia de un pago que ya estaba: no cambia el total, pero sí lo servido", async () => {
      const dir = await archived();
      const page = await readPage(dir, 3);
      const copy = page.response.events[0];
      if (copy === undefined) throw new Error("la página 3 no tiene eventos");
      page.response.events.push({ ...copy });
      await rewritePage(dir, 3, page, true);
      const found = problems(await verifyArchive(dir));
      expect(found).toContain("eventos servidos: metric.json dice 7 y el recálculo da 8");
      expect(found).toContain("copias repetidas: metric.json dice 0 y el recálculo da 1");
      expect(found.some((p) => p.startsWith("total"))).toBe(false);
    });
  });

  it("detecta un evento de menos", async () => {
    const dir = await archived();
    const page = await readPage(dir, 1);
    page.response.events.splice(1, 1);
    await rewritePage(dir, 1, page, true);
    const found = problems(await verifyArchive(dir));
    expect(found).toContain("total: metric.json dice 6 y el recálculo da 5");
    expect(found).toContain("eventos servidos: metric.json dice 7 y el recálculo da 6");
  });

  it("detecta un metric.json con otros conteos", async () => {
    const dir = await archived();
    const metric = await readJsonFile<MetricFile>(join(dir, "metric.json"));
    await writeFile(join(dir, "metric.json"), jsonText({ ...metric, total: 7, ratio: 5 / 7 }), "utf8");
    const found = problems(await verifyArchive(dir));
    expect(found).toContain("total: metric.json dice 7 y el recálculo da 6");
  });

  it("detecta una página que falta y una que sobra", async () => {
    const missing = await archived();
    await rm(join(missing, "pages", "0002.json"));
    expect(problems(await verifyArchive(missing))).toContain("pages/0002.json falta en la carpeta");

    const extra = await archived();
    await writeFile(join(extra, "pages", "0004.json"), jsonText(await readPage(extra, 3)), "utf8");
    expect(problems(await verifyArchive(extra))).toContain("pages/0004.json está en la carpeta y metric.json no la lista");
  });

  it("detecta una cadena de páginas que no cubre el rango aunque metric.json la liste así", async () => {
    const dir = await archived();
    await rm(join(dir, "pages", "0003.json"));
    const metric = await readJsonFile<MetricFile>(join(dir, "metric.json"));
    await writeFile(join(dir, "metric.json"), jsonText({ ...metric, pages: metric.pages.slice(0, 2) }), "utf8");
    const found = problems(await verifyArchive(dir));
    expect(found).toContain("pages/0002.json: es la última y su cursor no llega al ledger 1090: el rango no está entero");
  });

  it("detecta una primera página pedida desde otro ledger", async () => {
    const dir = await archived();
    const page = await readPage(dir, 1);
    page.request = { ...page.request, startLedger: 1011 } as ArchivedPage["request"];
    await rewritePage(dir, 1, page, true);
    expect(problems(await verifyArchive(dir))).toContain("pages/0001.json: la primera página no se pidió desde el ledger 1010");
  });

  it("detecta que el RPC ya no conservaba el principio del rango", async () => {
    const dir = await archived();
    const page = await readPage(dir, 1);
    page.response.oldestLedger = 1011;
    await rewritePage(dir, 1, page, true);
    const found = problems(await verifyArchive(dir));
    expect(found).toContain("pages/0001.json: el RPC no conservaba el ledger 1010 al servir la primera página");
  });

  it("detecta una página pedida con otro filtro: sin el contrato o con otro tema", async () => {
    const otherTopic = xdr.ScVal.scvSymbol("payment").toXdr("base64");
    for (const filters of [
      [{ type: "contract", topics: [[PAYMENT_V2_TOPIC, "**"]] }],
      [{ type: "contract", contractIds: [POOL], topics: [[otherTopic, "**"]] }],
    ]) {
      const dir = await archived();
      const page = await readPage(dir, 2);
      page.request = { ...page.request, filters } as ArchivedPage["request"];
      await rewritePage(dir, 2, page, true);
      expect(problems(await verifyArchive(dir))).toEqual(["pages/0002.json: la petición no lleva el filtro del Pool y payment_v2"]);
    }
  });

  it("detecta un cursor que no avanza: la página repetida de un nodo atrasado", async () => {
    const dir = await archived();
    const [first, second, third] = [await readPage(dir, 1), await readPage(dir, 2), await readPage(dir, 3)];
    // Lo que archivaría un collect que guardara la respuesta del nodo atrasado: el mismo cursor, sin eventos.
    const repeated: ArchivedPage = { request: second.request, response: { ...first.response, events: [], latestLedger: 1039 } };
    await rewriteArchive(dir, [first, repeated, second, third]);
    expect(problems(await verifyArchive(dir))).toEqual(["pages/0002.json: el cursor no avanza"]);
  });

  it("detecta un metric.json que no dice lo que conservaba el RPC al servir la primera y la última página", async () => {
    const dir = await archived();
    const metric = await readJsonFile<MetricFile>(join(dir, "metric.json"));
    await writeFile(join(dir, "metric.json"), jsonText({ ...metric, rpc: { ...metric.rpc, oldestLedger: 999 } }), "utf8");
    expect(problems(await verifyArchive(dir))).toEqual(["rpc.oldestLedger: metric.json dice 999 y la primera página, 1000"]);
    await writeFile(join(dir, "metric.json"), jsonText({ ...metric, rpc: { ...metric.rpc, latestLedger: 1099 } }), "utf8");
    expect(problems(await verifyArchive(dir))).toEqual(["rpc.latestLedger: metric.json dice 1099 y la última página, 1100"]);
  });

  describe("con --deployments", () => {
    it("pasa si el archivo es del Pool y de la red de deployments.json", async () => {
      const dir = await archived();
      const deployments = await writeDeployments(await tempDir());
      expect((await verifyArchive(dir, { deploymentsPath: deployments })).status).toBe("ok");
    });

    it("falla si el archivo es de otro Pool que el de deployments.json", async () => {
      const dir = await archived();
      const other = await writeDeployments(await tempDir(), { contracts: { pool: { id: OTHER_POOL } } });
      expect(problems(await verifyArchive(dir, { deploymentsPath: other }))).toEqual([`metric.json: es del Pool ${POOL} y el de ${other} es ${OTHER_POOL}`]);
    });

    it("falla si el archivo es de otra red que la de deployments.json", async () => {
      const dir = await archived();
      const mainnet = "Public Global Stellar Network ; September 2015";
      const other = await writeDeployments(await tempDir(), { network: "mainnet", networkPassphrase: mainnet });
      expect(problems(await verifyArchive(dir, { deploymentsPath: other }))).toEqual([`metric.json: es de la red "${TESTNET_PASSPHRASE}" y ${other} es de "${mainnet}"`]);
    });

    it("sin métrica archivada no lee deployments.json: todavía no hay nada que atar", async () => {
      const dir = await tempDir();
      const missing = join(dir, "no-existe");
      expect(await verifyArchive(missing, { deploymentsPath: join(dir, "tampoco-existe.json") })).toEqual({ status: "absent", dir: missing });
    });
  });

  it("un metric.json que no es JSON o le falta algo no se sostiene", async () => {
    const dir = await archived();
    await writeFile(join(dir, "metric.json"), "{ esto no es JSON", "utf8");
    expect(problems(await verifyArchive(dir))[0]).toContain("no es JSON");
    await writeFile(join(dir, "metric.json"), jsonText({ schema: "raiz-metric/1" }), "utf8");
    expect(problems(await verifyArchive(dir)).length).toBeGreaterThan(3);
  });

  it("la carpeta archivada solo tiene metric.json y las páginas", async () => {
    const dir = await archived();
    expect((await readdir(dir)).sort()).toEqual(["metric.json", "pages"]);
  });
});
