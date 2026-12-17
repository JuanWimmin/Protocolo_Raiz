import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { jsonText, type MetricFile } from "../src/archive.ts";
import { collect } from "../src/collect.ts";
import { compareWithRelayer } from "../src/compare.ts";
import { MetricError } from "../src/errors.ts";
import { contributionUrl, createRelayerClient, type RelayerContribution, type RelayerMetrics } from "../src/relayer.ts";
import { exampleRpc, noSleep, OTHER_POOL, RANGE, readJsonFile, removeTempDirs, tempDir, writeDeployments } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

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

/** Un relayer falso: responde lo que se le diga y anota qué se le pidió. */
function fakeRelayer(answer: Partial<RelayerContribution> = {}): RelayerMetrics & { asked: [number, number][] } {
  const asked: [number, number][] = [];
  return {
    asked,
    async contribution(fromLedger, toLedger) {
      asked.push([fromLedger, toLedger]);
      return { fromLedger, toLedger, total: 6, contributing: 5, complete: true, ...answer };
    },
  };
}

describe("compare", () => {
  it("pasa si los conteos coinciden y el índice del relayer está completo", async () => {
    const dir = await archived();
    const relayer = fakeRelayer();
    const result = await compareWithRelayer(dir, relayer);
    expect(result.status).toBe("ok");
    expect(relayer.asked).toEqual([[1010, 1090]]);
  });

  it("falla si el total difiere", async () => {
    const result = await compareWithRelayer(await archived(), fakeRelayer({ total: 7 }));
    expect(result).toMatchObject({ status: "differs", problems: ["total: el relayer dice 7 y el archivo, 6"] });
  });

  it("falla si los encendidos difieren", async () => {
    const result = await compareWithRelayer(await archived(), fakeRelayer({ contributing: 6 }));
    expect(result).toMatchObject({ status: "differs", problems: ["encendidos: el relayer dice 6 y el archivo, 5"] });
  });

  it("falla con complete: false aunque los conteos coincidan", async () => {
    const result = await compareWithRelayer(await archived(), fakeRelayer({ complete: false }));
    expect(result).toMatchObject({
      status: "differs",
      problems: ["el relayer dice que su índice no está completo para ese rango (complete: false)"],
    });
  });

  it("falla si el relayer responde por otro rango", async () => {
    const result = await compareWithRelayer(await archived(), fakeRelayer({ fromLedger: 1011 }));
    expect(result.status).toBe("differs");
  });

  it("no pregunta al relayer si el archivo no se sostiene", async () => {
    const dir = await archived();
    const metric = await readJsonFile<MetricFile>(join(dir, "metric.json"));
    await writeFile(join(dir, "metric.json"), jsonText({ ...metric, contributing: 6 }), "utf8");
    const relayer = fakeRelayer({ contributing: 6 });
    const result = await compareWithRelayer(dir, relayer);
    expect(result.status).toBe("archive-mismatch");
    expect(relayer.asked).toEqual([]);
  });

  it("sin métrica archivada, falla", async () => {
    const dir = await tempDir();
    await expect(compareWithRelayer(join(dir, "nada"), fakeRelayer())).rejects.toMatchObject({ code: "ARCHIVE" });
  });

  it("con --deployments de otro Pool, el archivo no se sostiene y no pregunta al relayer", async () => {
    const dir = await archived();
    const right = await writeDeployments(await tempDir());
    expect((await compareWithRelayer(dir, fakeRelayer(), { deploymentsPath: right })).status).toBe("ok");
    const other = await writeDeployments(await tempDir(), { contracts: { pool: { id: OTHER_POOL } } });
    const relayer = fakeRelayer();
    const result = await compareWithRelayer(dir, relayer, { deploymentsPath: other });
    expect(result).toMatchObject({ status: "archive-mismatch", problems: [expect.stringContaining(`y el de ${other} es ${OTHER_POOL}`)] });
    expect(relayer.asked).toEqual([]);
  });
});

describe("el cliente del relayer", () => {
  function fakeFetch(status: number, body: string): typeof fetch & { urls: string[] } {
    const urls: string[] = [];
    const fn = (async (input: string | URL | Request) => {
      urls.push(String(input));
      return new Response(body, { status, headers: { "content-type": "application/json" } });
    }) as typeof fetch & { urls: string[] };
    fn.urls = urls;
    return fn;
  }

  it("pide GET /v1/metrics/contribution con fromLedger y toLedger", async () => {
    // Los campos de `GET /v1/metrics/contribution` en docs/api.md del relayer 0.5.0.
    const body = JSON.stringify({
      ok: true, contractId: "CCLFMQ4G…", fromLedger: 10, toLedger: 20, total: 3, contributeOn: 2, ratio: 0.6666666666666666, noData: false,
      complete: true, incompleteReasons: [], source: { startLedger: 5, lastLedger: 30, updatedAt: 1796799796 }, gaps: [], gapCount: 0,
    });
    const fetchImpl = fakeFetch(200, body);
    const answer = await createRelayerClient("https://relayer.example", fetchImpl).contribution(10, 20);
    expect(fetchImpl.urls).toEqual(["https://relayer.example/v1/metrics/contribution?fromLedger=10&toLedger=20"]);
    expect(answer).toEqual({ fromLedger: 10, toLedger: 20, total: 3, contributing: 2, complete: true });
  });

  it("respeta una ruta base", () => {
    expect(contributionUrl("https://host.example/relayer", 1, 2).href).toBe("https://host.example/relayer/v1/metrics/contribution?fromLedger=1&toLedger=2");
    expect(contributionUrl("https://host.example/relayer/", 1, 2).href).toBe("https://host.example/relayer/v1/metrics/contribution?fromLedger=1&toLedger=2");
  });

  it("una respuesta con otra forma es un error del relayer", async () => {
    const client = createRelayerClient("https://relayer.example", fakeFetch(200, JSON.stringify({ fromLedger: 10, toLedger: 20, total: "3", contributeOn: 2, complete: true })));
    await expect(client.contribution(10, 20)).rejects.toBeInstanceOf(MetricError);
    const noComplete = createRelayerClient("https://relayer.example", fakeFetch(200, JSON.stringify({ fromLedger: 10, toLedger: 20, total: 3, contributeOn: 2 })));
    await expect(noComplete.contribution(10, 20)).rejects.toMatchObject({ code: "RELAYER" });
  });

  it("un HTTP distinto de 200 es un error del relayer", async () => {
    const client = createRelayerClient("https://relayer.example", fakeFetch(404, '{"error":"not_found"}'));
    await expect(client.contribution(10, 20)).rejects.toMatchObject({ code: "RELAYER", message: expect.stringContaining("404") });
  });
});
