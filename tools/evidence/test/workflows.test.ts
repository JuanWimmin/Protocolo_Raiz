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
  it.each(["deploy-testnet.yml", "deploy-pocket.yml"])("%s sube lo escrito hasta el fallo también si el job se cancela o se le acaba el tiempo", (file) => {
    const workflow = read(".github", "workflows", file);
    const step = /- name: Guardar lo escrito hasta el fallo\r?\n\s+if: (.+)\r?\n/.exec(workflow);
    expect(step?.[1]).toBe("failure() || cancelled()");
  });

  it("deploy-pocket.yml no usa secretos ni entornos, y solo corre desde main", () => {
    const workflow = read(".github", "workflows", "deploy-pocket.yml");
    expect(workflow).not.toMatch(/\bsecrets\b/);
    expect(workflow).not.toMatch(/^\s+environment:/m);
    expect(workflow).toContain('if [ "${GITHUB_REF}" != "refs/heads/main" ]; then');
  });

  it("el Wasm de pocket solo vale si lo atestó deploy-pocket desde main, en el CI y en la versión", () => {
    const command = /gh attestation verify pocket\.wasm[\s\S]*?\n\r?\n/.exec(read(".github", "workflows", "verify-pocket-build.yml"));
    for (const part of ["/.github/workflows/deploy-pocket.yml", '--source-digest "${COMMIT}"', "--source-ref refs/heads/main", "--deny-self-hosted-runners"]) {
      expect(command?.[0]).toContain(part);
    }
    for (const file of ["evidence.yml", "release.yml"]) expect(read(".github", "workflows", file)).toContain("uses: ./.github/workflows/verify-pocket-build.yml");
  });
});
