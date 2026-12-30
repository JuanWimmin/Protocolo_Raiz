/**
 * Lo que la CLI valida antes de escribir nada (10.2): cada fallo sale con el código de fallo y
 * no deja ningún archivo, ni el plan ni su carpeta temporal.
 */
import { readdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { xdr } from "@stellar/stellar-sdk";
import { afterEach, describe, expect, it } from "vitest";
import { EXIT, main } from "../src/cli.ts";
import { instanceKeyOf } from "./helpers/fake-network.ts";
import { addr, bytes32, capture, removeTempDirs, scenario, type Scenario, struct, u32, vec } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

/** Corre `plan` y comprueba que falla sin dejar nada en la carpeta del escenario. */
async function planFails(s: Scenario): Promise<string> {
  const before = (await readdir(s.dir)).sort();
  const t = capture();
  const code = await main(
    ["plan", ...s.common(), "--source", s.source, "--target-days", "120", "--out", join(s.dir, "plan")],
    t.io,
    { createNetwork: () => s.net },
  );
  expect(code).toBe(EXIT.FAILURE);
  expect((await readdir(s.dir)).sort()).toEqual(before);
  return t.err.join("\n");
}

describe("la validación, antes de escribir nada", () => {
  it("el escenario sin cambios pasa: el plan se escribe", async () => {
    const s = await scenario();
    const code = await main(
      ["plan", ...s.common(), "--source", s.source, "--target-days", "120", "--out", join(s.dir, "plan")],
      capture().io,
      { createNetwork: () => s.net },
    );
    expect(code).toBe(EXIT.OK);
  });

  it("red equivocada: el RPC es de otra red que la del manifiesto", async () => {
    const s = await scenario();
    s.net.passphrase = "Public Global Stellar Network ; September 2015";
    expect(await planFails(s)).toContain(
      `error (NETWORK): el RPC es de la red "Public Global Stellar Network ; September 2015" y el manifiesto es de "Test SDF Network ; September 2015"`,
    );
  });

  it("red equivocada: deployments.json es de otra red que el manifiesto", async () => {
    const s = await scenario();
    await s.writeDeployments((d) => (d["networkPassphrase"] = "Public Global Stellar Network ; September 2015"));
    expect(await planFails(s)).toContain(`networkPassphrase: el manifiesto dice "Test SDF Network ; September 2015" y deployments.json dice "Public Global Stellar Network ; September 2015"`);
  });

  it("contrato inexistente", async () => {
    const s = await scenario();
    s.net.remove(instanceKeyOf(s.ids.treasury));
    expect(await planFails(s)).toContain(`error (CONTRACT): treasury: el contrato ${s.ids.treasury} no existe en la red`);
  });

  it("contrato ajeno inexistente o que no es el contrato de un activo", async () => {
    const s = await scenario();
    s.net.remove(instanceKeyOf(s.ids.asset));
    expect(await planFails(s)).toContain(`asset: el contrato ${s.ids.asset} no existe en la red`);

    const t = await scenario();
    await t.writeManifest((m) => (m["foreign"]["asset"]["id"] = t.ids.pool));
    await t.writeDeployments((d) => (d["asset"]["contract"] = t.ids.pool));
    expect(await planFails(t)).toContain(`asset: el contrato ${t.ids.pool} ejecuta un Wasm y el manifiesto declara el contrato de un activo (stellar-asset)`);
  });

  it("hash de Wasm distinto", async () => {
    const s = await scenario();
    const other = "ab".repeat(32);
    await s.writeManifest((m) => (m["contracts"]["pool"]["wasmHash"] = other));
    await s.writeDeployments((d) => (d["contracts"]["pool"]["wasmHash"] = other));
    expect(await planFails(s)).toContain(`error (CONTRACT): pool: el contrato ejecuta el Wasm ${s.hashes.pool} y el manifiesto declara ${other}`);
  });

  it("referencia de config() distinta", async () => {
    const s = await scenario();
    const other = s.ids.blend;
    s.net.configs.set(s.ids.governance, struct({ admin: addr(s.admin), operator: addr(s.operator), treasury: addr(other) }));
    expect(await planFails(s)).toContain(
      `error (CONTRACT): governance: config().treasury es ${other} y deployments.json (contracts.treasury.id) dice ${s.ids.treasury}`,
    );
  });

  it("config() que falla o al que le falta un campo", async () => {
    const s = await scenario();
    s.net.configs.delete(s.ids.rewards);
    expect(await planFails(s)).toContain("error (CONTRACT): rewards: config() falló en la simulación: HostError: Error(WasmVm, MissingValue)");

    const t = await scenario();
    t.net.configs.set(t.ids.treasury, struct({ admin: addr(t.admin), pool: addr(t.ids.pool) }));
    expect(await planFails(t)).toContain("treasury: config() no tiene el campo governance");
  });

  it("entrada índice ilegible: la fuente de un forEach no es una lista", async () => {
    const s = await scenario();
    const key = s.key("pool", "AllTerritories");
    s.net.put(key, dataEntry(key, u32(2)), s.net.latestLedger + 1_000_000);
    expect(await planFails(s)).toContain("error (INDEX): pool AllTerritories: es la fuente de pool.Territory y no es un vec (es un u32)");
  });

  it("entrada índice ilegible: un elemento de la lista no es del tipo del argumento", async () => {
    const s = await scenario();
    const key = s.key("pool", "TerritoryMerchants", bytes32(s.territories[0]));
    s.net.put(key, dataEntry(key, vec([u32(7)])), s.net.latestLedger + 1_000_000);
    expect(await planFails(s)).toContain(`error (INDEX): pool TerritoryMerchants(${s.territories[0]})[0]: no es un Address (es un u32)`);
  });

  it("entrada índice ilegible: archivada y sin valor", async () => {
    const s = await scenario();
    const key = s.key("pool", "AllTerritories");
    // El RPC la devuelve, pero sin un valor que se pueda leer.
    s.net.put(key, dataEntry(key, xdr.ScVal.scvVoid()), 0, { evicted: true });
    expect(await planFails(s)).toContain("error (INDEX): pool AllTerritories: es la fuente de pool.Territory y no es un vec (es un void)");
  });

  it("manifiesto mal formado", async () => {
    const s = await scenario();
    await writeFile(s.manifestPath, "{ \"schema\": \"raiz-ttl-manifest/1\", ", "utf8");
    expect(await planFails(s)).toContain(`error (MANIFEST): ${s.manifestPath}: no es JSON`);

    const t = await scenario();
    await t.writeManifest((m) => delete m["contracts"]["pool"]["classes"]);
    expect(await planFails(t)).toContain("contracts.pool.classes: falta");
  });

  it("manifiesto con relleno: no corre hasta que lleve los ID y hashes del despliegue", async () => {
    const s = await scenario();
    await s.writeManifest((m) => (m["contracts"]["rewards"]["id"] = "PENDIENTE-DESPLIEGUE-V2"));
    expect(await planFails(s)).toContain("error (MANIFEST): el manifiesto aún lleva el relleno PENDIENTE-DESPLIEGUE-V2 en contracts.rewards.id");
  });

  it("manifiesto y deployments.json con otro ID", async () => {
    const s = await scenario();
    await s.writeDeployments((d) => (d["contracts"]["rewards"]["id"] = s.ids.blend));
    expect(await planFails(s)).toContain(`error (MISMATCH): contracts.rewards.id: el manifiesto dice ${s.ids.rewards} y deployments.json dice ${s.ids.blend}`);
  });

  it("el manifiesto nombra un campo que ese archivo de despliegue no trae: dice cuál, y no llega a la red", async () => {
    const s = await scenario();
    // `pool` solo lo trae el archivo de pocket; en este se llama contracts.pool.id.
    await s.writeManifest((m) => {
      m["contracts"]["treasury"]["config"]["pool"] = "pool";
      m["foreign"]["asset"]["classes"][0]["enumerate"]["keys"][0][0] = { deployments: "pool" };
    });
    expect((await planFails(s)).split("\n")).toEqual([
      "error (MISMATCH): contracts.treasury.config.pool: deployments.json no tiene pool",
      "foreign.asset.classes.Balance: deployments.json no tiene pool",
    ]);
    expect(s.net.calls.simulateTransaction).toBe(0);
  });

  it("deployments.json de otro esquema", async () => {
    const s = await scenario();
    await s.writeDeployments((d) => (d["schema"] = "raiz-deployments/1"));
    expect(await planFails(s)).toContain(`error (DEPLOYMENTS): ${s.deploymentsPath}: no es del esquema raiz-deployments/2`);
  });

  it("el RPC falla al empezar", async () => {
    const s = await scenario();
    s.net.failWhen = (method) => (method === "getNetwork" ? { code: -32603, message: "caído" } : undefined);
    expect(await planFails(s)).toContain("error (RPC): getNetwork falló: código -32603: caído");
  });
});

/** Otra vez la entrada de `key`, con otro valor. */
function dataEntry(key: xdr.LedgerKey, val: xdr.ScVal): xdr.LedgerEntryData {
  if (key.type !== "contractData") throw new Error("no es una clave de datos");
  return xdr.LedgerEntryData.contractData(
    new xdr.ContractDataEntry({
      ext: xdr.ExtensionPoint.v0(),
      contract: key.contractData.contract,
      key: key.contractData.key,
      durability: xdr.ContractDataDurability.persistent,
      val,
    }),
  );
}
