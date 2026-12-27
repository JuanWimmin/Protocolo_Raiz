// `deploy-pocket` contra la red falsa, con v2 ya desplegado en ella: de ahí salen el Pool, el comercio y
// el `manifest.json` que lee.
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { Keypair } from "@stellar/stellar-sdk";
import { deployPocket, type PocketDeployOptions, type PocketDeps } from "../../src/pocket/deploy.ts";
import type { PocketManifest } from "../../src/pocket/schema.ts";
import type { FakeOptions } from "./fake-network.ts";
import { FakePocketNetwork } from "./fake-pocket.ts";
import { TEST_COMMAND, TEST_COMMIT, TEST_IMAGE, makeScenario, runScenario } from "./scenario.ts";
import { pocketWasm } from "./wasm.ts";

export interface PocketScenario {
  readonly root: string;
  readonly fake: FakePocketNetwork;
  readonly options: PocketDeployOptions;
  readonly deps: PocketDeps;
  readonly lines: string[];
  /** Las tres cuentas de un solo uso, en el orden en que se crean: desplegador, pagador y quien cobra. */
  readonly created: Keypair[];
}

export async function makePocketScenario(fakeOptions: Partial<Omit<FakeOptions, "wasms" | "asset">> = {}, wasm = pocketWasm()): Promise<PocketScenario> {
  const v2 = makeScenario({ fake: fakeOptions, makeNetwork: (options) => new FakePocketNetwork(options, wasm) });
  const { manifestPath } = await runScenario(v2);
  const wasmDir = join(v2.root, "wasm-pocket");
  mkdirSync(wasmDir);
  writeFileSync(join(wasmDir, "pocket.wasm"), wasm);
  const fake = v2.fake as FakePocketNetwork;
  const lines: string[] = [];
  const created: Keypair[] = [];
  return {
    root: v2.root,
    fake,
    options: {
      network: v2.options.network,
      networkPassphrase: v2.options.networkPassphrase,
      wasmDir,
      v2ManifestPath: manifestPath,
      outDir: join(v2.root, "salida-pocket"),
      release: "v0.6.0-alpha.1",
      commit: TEST_COMMIT,
      build: { image: TEST_IMAGE, cliVersion: "30.0.1", command: TEST_COMMAND },
    },
    deps: {
      network: fake,
      io: { out: (line) => lines.push(line) },
      random: () => {
        const kp = Keypair.random();
        created.push(kp);
        return kp;
      },
      // El tiempo pasa solo mientras se espera: un ledger cada vez.
      sleep: async () => {
        fake.ledger += 1;
        fake.closeTime += 5;
      },
    },
    lines,
    created,
  };
}

export const runPocketScenario = (s: PocketScenario): Promise<PocketManifest> => deployPocket(s.options, s.deps);
