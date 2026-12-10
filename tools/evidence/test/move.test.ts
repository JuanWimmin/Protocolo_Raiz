import { existsSync, mkdirSync, readdirSync, writeFileSync, type PathLike } from "node:fs";
import { basename, join } from "node:path";
import { afterAll, afterEach, describe, expect, it, vi } from "vitest";
import { DeployStop } from "../src/deploy.ts";
import { cleanTemps, makeScenario, runScenario, type Scenario } from "./support/scenario.ts";

// Hallazgo 12, el camino de deshacer: un fallo del sistema de archivos a mitad del movimiento final.
// Solo se puede provocar desde fuera, así que aquí la copia de un archivo concreto falla a propósito.

const state = vi.hoisted(() => ({ failCopyTo: null as string | null }));

vi.mock("node:fs", async (importOriginal) => {
  const fs = await importOriginal<typeof import("node:fs")>();
  return {
    ...fs,
    copyFileSync: (src: PathLike, dest: PathLike, mode?: number): void => {
      if (state.failCopyTo !== null && String(dest) === state.failCopyTo) {
        throw Object.assign(new Error("fallo de escritura simulado"), { code: "EIO" });
      }
      fs.copyFileSync(src, dest, mode);
    },
  };
});

afterEach(() => {
  state.failCopyTo = null;
});
afterAll(cleanTemps);

async function stopped(s: Scenario): Promise<DeployStop> {
  try {
    await runScenario(s);
  } catch (error) {
    if (error instanceof DeployStop) return error;
    throw error;
  }
  throw new Error("el despliegue no se detuvo");
}

describe("hallazgo 12: si el movimiento final falla a mitad, se deshace", () => {
  it("si falla la copia de manifest.json (el último paso), en --out solo queda la carpeta parcial", async () => {
    const s = makeScenario();
    state.failCopyTo = join(s.outDir, "manifest.json");
    const stop = await stopped(s);
    expect(stop.step).toBe("escritura");
    expect(stop.reason).toContain("(EIO); se deshizo lo movido");
    expect(stop.partialDir).not.toBeNull();
    // Ni deployments.json (ya copiado), ni evidence/e2 (ya movida), ni la carpeta evidence que se creó.
    expect(readdirSync(s.outDir)).toEqual([basename(stop.partialDir!)]);
    expect(readdirSync(join(stop.partialDir!, "evidence", "e2"))).toHaveLength(19);
    expect(existsSync(join(stop.partialDir!, "manifest.json"))).toBe(true);
    expect(existsSync(join(stop.partialDir!, "deployments.json"))).toBe(true);
  });

  it("deja lo que otro puso en --out/evidence y solo quita lo suyo", async () => {
    let pays = 0;
    const s: Scenario = makeScenario({
      fake: {
        afterSubmit: (call) => {
          if (call.fn === "pay_merchant" && ++pays === 2) {
            mkdirSync(join(s.outDir, "evidence"), { recursive: true });
            writeFileSync(join(s.outDir, "evidence", "otro.txt"), "de otro\n");
          }
        },
      },
    });
    state.failCopyTo = join(s.outDir, "deployments.json");
    const stop = await stopped(s);
    expect(stop.step).toBe("escritura");
    expect(stop.reason).toContain("se deshizo lo movido");
    expect(readdirSync(join(s.outDir, "evidence"))).toEqual(["otro.txt"]);
    expect(existsSync(join(s.outDir, "deployments.json"))).toBe(false);
    expect(existsSync(join(s.outDir, "manifest.json"))).toBe(false);
    expect(readdirSync(join(stop.partialDir!, "evidence", "e2"))).toHaveLength(19);
  });
});
