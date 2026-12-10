// C7b, hallazgo 8: una petición colgada no puede saltarse los plazos. Un servidor HTTP en
// 127.0.0.1 hace de RPC, de friendbot y de faucet, y deja sin respuesta lo que le toque. No sale
// nada de la máquina.
import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import type { AddressInfo, Socket } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { Account, Keypair, Networks, Operation, TransactionBuilder, type Transaction } from "@stellar/stellar-sdk";
import { RpcNetwork, SubmitError, type RpcNetworkOptions } from "../src/network.ts";

type Handler = (method: string, path: string, res: ServerResponse) => void;

interface Local {
  readonly url: string;
  readonly hits: string[];
  close(): Promise<void>;
}

const open: Local[] = [];

afterEach(async () => {
  for (const s of open.splice(0)) await s.close();
});

/** Un servidor local: `handler` contesta o deja colgada cada petición (JSON-RPC por método, GET por ruta). */
async function local(handler: Handler): Promise<Local> {
  const sockets = new Set<Socket>();
  const hits: string[] = [];
  const server = createServer((req: IncomingMessage, res: ServerResponse) => {
    let raw = "";
    req.on("data", (chunk: Buffer) => {
      raw += chunk.toString("utf8");
    });
    req.on("end", () => {
      const path = (req.url ?? "/").split("?")[0]!;
      const method = raw === "" ? "" : String((JSON.parse(raw) as { method?: string }).method ?? "");
      hits.push(method === "" ? path : method);
      handler(method, path, res);
    });
  });
  server.on("connection", (socket: Socket) => {
    sockets.add(socket);
    socket.on("close", () => sockets.delete(socket));
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address() as AddressInfo;
  const s: Local = {
    url: `http://127.0.0.1:${port}`,
    hits,
    close: () =>
      new Promise<void>((resolve) => {
        for (const socket of sockets) socket.destroy();
        server.close(() => resolve());
      }),
  };
  open.push(s);
  return s;
}

function rpcResult(res: ServerResponse, result: unknown): void {
  res.writeHead(200, { "content-type": "application/json" });
  res.end(JSON.stringify({ jsonrpc: "2.0", id: 1, result }));
}

const HUNG = "sigue esperando";

/** Lo que da `promise` en `ms` como mucho; si no ha terminado, HUNG. Nunca rechaza. */
async function within(promise: Promise<unknown>, ms: number): Promise<unknown> {
  let timer: NodeJS.Timeout | undefined;
  const caught = promise.then(
    (value) => value,
    (error: unknown) => error,
  );
  const result = await Promise.race([caught, new Promise((resolve) => (timer = setTimeout(() => resolve(HUNG), ms)))]);
  clearTimeout(timer);
  return result;
}

function someTx(): Transaction {
  const kp = Keypair.random();
  const tx = new TransactionBuilder(new Account(kp.publicKey(), "1"), { fee: "100", networkPassphrase: Networks.TESTNET })
    .addOperation(Operation.bumpSequence({ bumpTo: "2" }))
    .setTimeout(300)
    .build();
  tx.sign(kp);
  return tx;
}

function network(s: Local, extra: Partial<RpcNetworkOptions> = {}): RpcNetwork {
  return new RpcNetwork({
    rpcUrl: s.url,
    friendbotUrl: `${s.url}/friendbot`,
    faucetUrl: `${s.url}/faucet`,
    confirmTimeoutMs: 1_500,
    pollIntervalMs: 100,
    requestTimeoutMs: 800,
    ...extra,
  });
}

describe("plazos de red (C7b, hallazgo 8)", () => {
  it("E4b: getTransaction que nunca contesta acaba en SIN_CONFIRMAR dentro del plazo", async () => {
    const tx = someTx();
    const hash = Buffer.from(tx.hash()).toString("hex");
    const s = await local((method, _path, res) => {
      if (method === "sendTransaction") rpcResult(res, { status: "PENDING", hash, latestLedger: 10, latestLedgerCloseTime: "1" });
      // getTransaction: sin respuesta.
    });
    const started = Date.now();
    const got = await within(network(s, { requestTimeoutMs: 30_000 }).submit(tx), 6_000);
    expect(got, "submit sigue esperando a los 6 s con un plazo de 1,5 s").not.toBe(HUNG);
    expect(got).toBeInstanceOf(SubmitError);
    expect((got as SubmitError).code).toBe("SIN_CONFIRMAR");
    expect((got as SubmitError).hash).toBe(hash);
    expect(Date.now() - started).toBeLessThan(4_000);
  });

  it("sendTransaction que nunca contesta acaba en SubmitError con el hash firmado, sin reintentar", async () => {
    const tx = someTx();
    const hash = Buffer.from(tx.hash()).toString("hex");
    const s = await local(() => {
      // Ninguna respuesta.
    });
    const got = await within(network(s).submit(tx), 6_000);
    expect(got, "submit sigue esperando a los 6 s con un plazo por petición de 0,8 s").not.toBe(HUNG);
    expect(got).toBeInstanceOf(SubmitError);
    expect((got as SubmitError).code).toBe("SIN_RESPUESTA");
    expect((got as SubmitError).hash).toBe(hash);
    expect((got as SubmitError).message).toContain(hash);
    expect(s.hits.filter((h) => h === "sendTransaction")).toHaveLength(1);
  });

  it("una consulta de getTransaction que falla no corta la espera: se sigue preguntando hasta el plazo", async () => {
    const tx = someTx();
    const hash = Buffer.from(tx.hash()).toString("hex");
    let polls = 0;
    const s = await local((method, _path, res) => {
      if (method === "sendTransaction") return rpcResult(res, { status: "PENDING", hash, latestLedger: 10, latestLedgerCloseTime: "1" });
      polls += 1;
      if (polls === 1) {
        res.writeHead(503);
        res.end("ocupado");
        return;
      }
      rpcResult(res, { status: "SUCCESS", latestLedger: 11, latestLedgerCloseTime: "2", oldestLedger: 1, oldestLedgerCloseTime: "1", applicationOrder: 1, ledger: 11, createdAt: "1796800005", envelopeXdr: "AAAA", resultXdr: "BBBB", resultMetaXdr: "CCCC" });
    });
    const got = await within(network(s).submit(tx), 6_000);
    expect(got).toMatchObject({ status: "SUCCESS", hash, ledger: 11, createdAt: 1_796_800_005 });
  });

  it("friendbot y el faucet que nunca contestan fallan en su plazo, con un mensaje en español", async () => {
    const s = await local(() => {
      // Ninguna respuesta.
    });
    const net = network(s);
    const address = Keypair.random().publicKey();
    for (const [what, call] of [
      ["friendbot", () => net.friendbot(address)],
      ["el faucet", () => net.faucet(address)],
    ] as const) {
      const got = await within(call(), 6_000);
      expect(got, `${what} sigue esperando a los 6 s con un plazo de 0,8 s`).not.toBe(HUNG);
      expect(got).toBeInstanceOf(Error);
      expect((got as Error).message).toBe(`${what} no respondió en 0,8 s para ${address}`);
    }
  });
});
