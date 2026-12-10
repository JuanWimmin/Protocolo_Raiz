/**
 * La siembra de punta a punta: la línea de órdenes (src/cli.ts) contra el relayer falso de
 * test/helpers/fake-relayer.ts, por HTTP en 127.0.0.1. Ningún test sale a la red.
 */
import { Keypair } from "@stellar/stellar-sdk";
import { afterEach, describe, expect, it } from "vitest";
import {
  cleanup,
  CONSENT,
  evidenceFiles,
  expectNoMerchantData,
  FIXTURE_BYTES,
  MERCHANTS,
  OPERATOR,
  OTHER_ACCOUNT,
  OTHER_POOL,
  POOL,
  readJson,
  REGISTRY_KEY_ID,
  runCli,
  scenario,
  TERRITORY_ID,
} from "./helpers/scenario.ts";
import { createHash } from "node:crypto";

afterEach(cleanup);

const N = MERCHANTS.length;
const line = (i: number, status: string): string => `comercio ${i + 1}/${N} ${MERCHANTS[i]!.address}: ${status}`;

describe("la primera pasada", () => {
  it("registra el territorio y los nueve comercios, y deja la evidencia con sus txHash", async () => {
    const s = await scenario();
    const r = await s.run();
    expect(r.err).toBe("");
    expect(r.code).toBe(0);

    // En la cadena (la del relayer falso), lo que dice el fixture.
    expect(s.relayer.territories.get(TERRITORY_ID)).toBe("La Candelaria");
    expect(s.relayer.merchants.size).toBe(N);
    for (const m of MERCHANTS) {
      expect(s.relayer.merchants.get(m.address)).toMatchObject({
        territoryId: TERRITORY_ID,
        name: m.name,
        category: m.category,
        latE3: m.latE3,
        lngE3: m.lngE3,
        consent: CONSENT,
      });
    }

    // El resumen por comercio.
    const territoryTx = createHash("sha256").update("fake/territory/1").digest("hex");
    expect(r.out).toContain(`territorio la-candelaria: registrado (tx ${territoryTx})`);
    MERCHANTS.forEach((m, i) => expect(r.out).toContain(line(i, `registrado (tx ${s.relayer.merchants.get(m.address)!.txHash})`)));
    expect(r.out).toContain("resumen: territorio registrado; comercios: 9 registrados, 0 ya estaban, 0 faltan");

    // La evidencia.
    const files = await evidenceFiles(s.out);
    expect(files).toHaveLength(1);
    expect(r.out).toContain(`evidencia: ${files[0]}`);
    const ev = await readJson(files[0]!);
    expect(ev.schema).toBe("raiz-seed-evidence/1");
    expect(ev.complete).toBe(true);
    expect(ev.stoppedBy).toBeNull();
    expect(ev.fixture).toEqual({ file: "la-candelaria.testnet.json", sha256: createHash("sha256").update(FIXTURE_BYTES).digest("hex"), slug: "la-candelaria" });
    expect(ev.deployment).toEqual({ network: "testnet", release: "v0.5.0-prueba", pool: POOL, operator: OPERATOR });
    expect(ev.relayer).toMatchObject({ origin: s.relayer.url, version: "0.5.0-prueba", audience: `testnet:${OPERATOR}` });
    expect(ev.registryKeyId).toBe(REGISTRY_KEY_ID);
    expect(ev.consent).toBe(CONSENT);
    expect(ev.territory).toEqual({ id: TERRITORY_ID, status: "registrado", txHash: territoryTx, ledger: 1001 });
    expect(ev.merchants).toHaveLength(N);
    ev.merchants.forEach((m: any, i: number) => {
      const chain = s.relayer.merchants.get(MERCHANTS[i]!.address)!;
      expect(m).toMatchObject({ index: i + 1, address: MERCHANTS[i]!.address, status: "registrado", txHash: chain.txHash });
      expect(m.idempotencyKey).toMatch(/^raiz-seed-[0-9a-f]{48}$/);
      expect(Number.isInteger(m.ledger)).toBe(true);
    });

    // Ni nombres ni coordenadas en la salida ni en la evidencia.
    expectNoMerchantData(r.all);
    expectNoMerchantData(JSON.stringify(ev));
  });

  it("las peticiones son las que documenta el relayer: el alta firmada y el registro con idempotency-key", async () => {
    const s = await scenario();
    expect((await s.run()).code).toBe(0);
    const [health, territory, ...merchants] = s.relayer.requests;
    expect(health).toMatchObject({ method: "GET", path: "/v1/health" });
    expect(territory).toMatchObject({ method: "POST", path: "/v1/operator/territories" });
    expect(territory!.body).toBe(`{"territoryId":"${TERRITORY_ID}","name":"La Candelaria"}`);
    expect(territory!.headers["x-raiz-key-id"]).toBe(REGISTRY_KEY_ID);
    expect(territory!.headers["content-type"]).toBe("application/json");
    expect(merchants).toHaveLength(N);
    merchants.forEach((req, i) => {
      const m = MERCHANTS[i]!;
      expect(req).toMatchObject({ method: "POST", path: "/v1/register-merchant" });
      expect(JSON.parse(req.body)).toEqual({
        address: m.address,
        territoryId: TERRITORY_ID,
        name: m.name,
        category: m.category,
        latE3: m.latE3,
        lngE3: m.lngE3,
        consent: CONSENT,
      });
      expect(req.headers["idempotency-key"]).toMatch(/^raiz-seed-[0-9a-f]{48}$/);
      // El registro de un comercio no va firmado: es una ruta pública.
      expect(req.headers["x-raiz-signature"]).toBeUndefined();
    });
    expect(new Set(merchants.map((q) => q.headers["idempotency-key"])).size).toBe(N);
  });
});

describe("la segunda pasada", () => {
  it("al día siguiente el diario del relayer ya no las recuerda: todo responde que ya estaba, sin gastar cupo", async () => {
    const s = await scenario();
    expect((await s.run()).code).toBe(0);
    s.relayer.nextDay();
    s.relayer.forgetFinishedJobs();
    const r = await s.run();
    expect(r.code).toBe(0);
    expect(r.out).toContain("territorio la-candelaria: ya estaba");
    MERCHANTS.forEach((_, i) => expect(r.out).toContain(line(i, "ya estaba")));
    expect(r.out).toContain("resumen: territorio ya estaba; comercios: 0 registrados, 9 ya estaban, 0 faltan");
    expect(r.out).toContain("nada nuevo: no se escribe evidencia");
    expect(await evidenceFiles(s.out)).toHaveLength(1);
    expect(s.relayer.quotaUsed).toBe(0);
    expect(s.relayer.merchants.size).toBe(N);
  });

  it("el mismo día el relayer repite sus respuestas, y la evidencia anterior las reconoce como ya estaba", async () => {
    const s = await scenario();
    expect((await s.run()).code).toBe(0);
    const used = s.relayer.quotaUsed;
    const r = await s.run();
    expect(r.code).toBe(0);
    expect(r.out).toContain("territorio la-candelaria: ya estaba");
    MERCHANTS.forEach((_, i) => expect(r.out).toContain(line(i, "ya estaba")));
    expect(r.out).toContain("comercios: 0 registrados, 9 ya estaban, 0 faltan");
    expect(s.relayer.quotaUsed).toBe(used);
    expect(await evidenceFiles(s.out)).toHaveLength(1);
  });
});

describe("el cupo", () => {
  it("un 429 a mitad: para, dice cuántos faltan, y la pasada siguiente termina donde se quedó", async () => {
    // El cupo es de 10 por IP y día, y hoy ya se gastaron 6 desde la misma IP: caben 4.
    const s = await scenario({ quota: 10 });
    s.relayer.quotaUsed = 6;
    const first = await s.run();
    expect(first.code).toBe(3);
    for (let i = 0; i < 4; i++) expect(first.out).toContain(line(i, "registrado"));
    for (let i = 4; i < N; i++) expect(first.out).toContain(line(i, "falta"));
    expect(first.out).toContain("comercios: 4 registrados, 0 ya estaban, 5 faltan");
    expect(first.err).toContain("RATE_LIMITED");
    expect(first.err).toContain("faltan 5 comercios");
    expect(first.err).toContain("3600 s");
    // Tras el 429 no se pide nada más.
    expect(s.relayer.merchantRequests()).toHaveLength(5);
    expect(s.relayer.merchants.size).toBe(4);

    const [partial] = await evidenceFiles(s.out);
    const ev = await readJson(partial!);
    expect(ev.complete).toBe(false);
    expect(ev.stoppedBy).toEqual({ code: "RATE_LIMITED", httpStatus: 429, retryAfterSeconds: 3600 });
    expect(ev.merchants.map((m: { status: string }) => m.status)).toEqual([...Array(4).fill("registrado"), ...Array(5).fill("falta")]);

    s.relayer.nextDay();
    const second = await s.run();
    expect(second.code).toBe(0);
    for (let i = 0; i < 4; i++) expect(second.out).toContain(line(i, "ya estaba"));
    for (let i = 4; i < N; i++) expect(second.out).toContain(line(i, "registrado"));
    expect(second.out).toContain("comercios: 5 registrados, 4 ya estaban, 0 faltan");
    expect(s.relayer.merchants.size).toBe(N);
    const files = await evidenceFiles(s.out);
    expect(files).toHaveLength(2);
    expect((await readJson(files[1]!)).complete).toBe(true);
  });
});

describe("los reintentos", () => {
  it("TX_TIMEOUT: reintenta con la misma idempotency-key y el mismo cuerpo, espera cada vez más y registra una sola vez", async () => {
    const s = await scenario();
    const third = MERCHANTS[2]!.address;
    s.relayer.timeouts.set(third, 2);
    const r = await s.run();
    expect(r.code).toBe(0);
    expect(s.sleeps).toEqual([5_000, 15_000]);
    const requests = s.relayer.merchantRequests(third);
    expect(requests).toHaveLength(3);
    expect(new Set(requests.map((q) => q.headers["idempotency-key"])).size).toBe(1);
    expect(new Set(requests.map((q) => q.body)).size).toBe(1);
    expect(r.out).toContain(line(2, "TX_TIMEOUT; reintento 1 de 4 dentro de 5 s, con la misma idempotency-key"));
    expect(r.out).toContain(line(2, "TX_TIMEOUT; reintento 2 de 4 dentro de 15 s, con la misma idempotency-key"));
    expect(r.out).toContain(line(2, `registrado (tx ${s.relayer.merchants.get(third)!.txHash})`));
    expect(s.relayer.merchants.size).toBe(N);
    expect(s.relayer.quotaUsed).toBe(N);
  });

  it("TX_OUTCOME_UNKNOWN que no se aclara: reintenta hasta el tope, para con ese código y guarda la transacción pendiente", async () => {
    const s = await scenario();
    const fourth = MERCHANTS[3]!.address;
    s.relayer.outcomeUnknown.add(fourth);
    const r = await s.run();
    expect(r.code).toBe(1);
    expect(s.sleeps).toEqual([5_000, 15_000, 30_000, 60_000]);
    expect(s.relayer.merchantRequests(fourth)).toHaveLength(5);
    expect(r.err).toContain("TX_OUTCOME_UNKNOWN");
    expect(r.out).toContain("comercios: 3 registrados, 0 ya estaban, 6 faltan");
    // Después del cuarto no se pide nada más.
    expect(s.relayer.merchantRequests()).toHaveLength(3 + 5);
    const [file] = await evidenceFiles(s.out);
    const ev = await readJson(file!);
    expect(ev.stoppedBy).toMatchObject({ code: "TX_OUTCOME_UNKNOWN", httpStatus: 503 });
    expect(ev.merchants[3]).toMatchObject({ status: "falta", txHash: null });
    expect(ev.merchants[3].pendingTxHash).toMatch(/^[0-9a-f]{64}$/);
  });

  it("los demás 503 no se reintentan: QUEUE_FULL para la siembra con su código", async () => {
    const s = await scenario();
    s.relayer.failures.set(MERCHANTS[0]!.address, { status: 503, code: "QUEUE_FULL" });
    const r = await s.run();
    expect(r.code).toBe(1);
    expect(s.sleeps).toEqual([]);
    expect(r.err).toContain("error (QUEUE_FULL, HTTP 503)");
  });
});

describe("los demás errores paran la siembra con el código del relayer", () => {
  it("un consentimiento que el relayer no acepta: CONSENT_NOT_ALLOWED en el primer comercio", async () => {
    const s = await scenario({ allowedConsents: ["ab".repeat(32)] });
    const r = await s.run();
    expect(r.code).toBe(1);
    expect(r.err).toContain("error (CONSENT_NOT_ALLOWED, HTTP 422)");
    expect(r.err).toContain("CONSENT_HASHES");
    expect(r.out).toContain("territorio la-candelaria: registrado");
    expect(r.out).toContain("comercios: 0 registrados, 0 ya estaban, 9 faltan");
    expect(s.relayer.merchantRequests()).toHaveLength(1);
    // El territorio sí se registró: queda en la evidencia.
    const [file] = await evidenceFiles(s.out);
    expect((await readJson(file!)).territory.status).toBe("registrado");
  });

  it("el registro apagado en el relayer (CONSENT_HASHES vacía): 404 NOT_FOUND, y dice qué revisar", async () => {
    const s = await scenario();
    s.relayer.failures.set(MERCHANTS[0]!.address, { status: 404, code: "NOT_FOUND" });
    const r = await s.run();
    expect(r.code).toBe(1);
    expect(r.err).toContain("error (NOT_FOUND, HTTP 404)");
    expect(r.err).toContain("CONSENT_HASHES");
  });

  it("una llave que no es la de registro: 401 en el alta del territorio, y dice qué revisar sin seguir", async () => {
    const s = await scenario();
    const other = Keypair.random();
    const r = await s.run([], { RAIZ_REGISTRY_KEY_ID: "op-invitaciones-prueba", RAIZ_REGISTRY_SECRET: other.secret() });
    expect(r.code).toBe(1);
    expect(r.err).toContain("error (OPERATOR_UNAUTHORIZED, HTTP 401)");
    expect(r.err).toContain('propósito "registry"');
    expect(r.err).toContain(other.publicKey());
    expect(s.relayer.merchantRequests()).toHaveLength(0);
    expect(await evidenceFiles(s.out)).toHaveLength(0);
  });

  it("un relayer que no es el de deployments.json: para antes de firmar ni registrar nada", async () => {
    const cases: Record<string, unknown>[] = [
      { contracts: { pool: OTHER_POOL } },
      { network: "futurenet" },
      { deploymentsSchema: 1 },
      { signerAccount: OTHER_ACCOUNT },
      { invites: { enabled: true, audience: `testnet:${OTHER_ACCOUNT}` } },
      { signerAuthorized: false },
    ];
    for (const health of cases) {
      const s = await scenario({ health });
      const r = await s.run();
      expect(r.code, JSON.stringify(health)).toBe(1);
      expect(r.err).toContain("error (HEALTH)");
      expect(s.relayer.requests.filter((q) => q.method === "POST")).toHaveLength(0);
    }
  });
});

describe("--dry-run", () => {
  it("no toca la red: dice qué haría, con las mismas idempotency-key que usará después, sin nombres ni coordenadas", async () => {
    const s = await scenario();
    const dry = await runCli(s.args(["--dry-run"]), {
      env: {},
      fetch: async () => {
        throw new Error("--dry-run no debe tocar la red");
      },
    });
    expect(dry.code).toBe(0);
    expect(dry.out).toContain("simulación (--dry-run): no se envía nada");
    expect(dry.out).toContain(`territorio la-candelaria (${TERRITORY_ID})`);
    expect(dry.out).toContain("POST /v1/operator/territories");
    expect(dry.out).toContain(`audiencia esperada: testnet:${OPERATOR}`);
    expect(dry.out).toContain("faltan RAIZ_RELAYER_URL, RAIZ_REGISTRY_KEY_ID y RAIZ_REGISTRY_SECRET");
    expect(s.relayer.requests).toHaveLength(0);
    expect(await evidenceFiles(s.out)).toHaveLength(0);
    expectNoMerchantData(dry.all);

    const planned = [...dry.out.matchAll(/POST \/v1\/register-merchant +comercio \d+\/9 (G[A-Z2-7]{55}) +idempotency-key (raiz-seed-[0-9a-f]{48})/g)].map(
      (m) => [m[1], m[2]],
    );
    expect(planned).toHaveLength(N);
    expect(await s.run().then((r) => r.code)).toBe(0);
    const sent = s.relayer.merchantRequests().map((q) => [(JSON.parse(q.body) as { address: string }).address, q.headers["idempotency-key"]]);
    expect(sent).toEqual(planned);
  });

  it("con las variables puestas dice con qué llave firmaría (su clave pública) y nunca la secreta", async () => {
    const s = await scenario();
    const dry = await runCli(s.args(["--dry-run"]), {
      env: s.env,
      fetch: async () => {
        throw new Error("--dry-run no debe tocar la red");
      },
    });
    expect(dry.code).toBe(0);
    expect(dry.out).toContain(`llave registry ${REGISTRY_KEY_ID}, clave pública ${s.keypair.publicKey()}`);
    expect(dry.all).not.toContain(s.keypair.secret());
    expect(s.relayer.requests).toHaveLength(0);
  });
});
