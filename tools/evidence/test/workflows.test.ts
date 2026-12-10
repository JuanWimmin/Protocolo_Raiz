import { readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

// Hallazgo 5: el entorno testnet solo admite main y la atestación que acepta evidence.yml viene de
// main. La regla del entorno la pone una persona en GitHub; aquí solo se fija que esté escrita.

const REPO = fileURLToPath(new URL("../../../", import.meta.url));
const read = (...path: string[]): string => readFileSync(join(REPO, ...path), "utf8");

describe("protección del despliegue", () => {
  it("evidence.yml solo acepta la atestación de un Wasm compilado en main (--source-ref refs/heads/main)", () => {
    const workflow = read(".github", "workflows", "evidence.yml");
    const command = /gh attestation verify "\$\{wasm\}"[\s\S]*?\n\s*done/.exec(workflow);
    expect(command).not.toBeNull();
    expect(command![0]).toContain("--source-ref refs/heads/main");
  });

  it("la cabecera de deploy-testnet.yml y el README piden limitar el entorno testnet a main", () => {
    const workflow = read(".github", "workflows", "deploy-testnet.yml");
    const header = workflow.slice(0, workflow.indexOf("\nname: deploy-testnet"));
    expect(header).toContain("Deployment branches and tags");
    expect(header).toMatch(/solo\s+(#\s+)?main/);
    const readme = read("tools", "evidence", "README.md");
    expect(readme).toContain("Deployment branches and tags");
  });

  // C7b, hallazgo 8: si el job agota timeout-minutes, GitHub lo cancela y failure() no vale.
  it("deploy-testnet.yml sube lo escrito hasta el fallo también si el job se cancela o se le acaba el tiempo", () => {
    const workflow = read(".github", "workflows", "deploy-testnet.yml");
    const step = /- name: Guardar lo escrito hasta el fallo\r?\n\s+if: (.+)\r?\n/.exec(workflow);
    expect(step?.[1]).toBe("failure() || cancelled()");
  });
});
