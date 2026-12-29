import { describe, expect, it } from "vitest";
import { isRepoLink, isRepoPath, isUrl, parseIndex } from "../src/index-file.ts";
import { sampleIndex, text } from "./helpers/index.ts";

const problems = (change: (index: ReturnType<typeof sampleIndex>) => void): string => {
  const index = sampleIndex();
  change(index);
  try {
    parseIndex(JSON.stringify(index));
    return "";
  } catch (e) {
    return (e as Error).message;
  }
};
const row = (index: ReturnType<typeof sampleIndex>) => index.deliverables[0]!.rows[0]!;

describe("el índice", () => {
  it("vale con todas las filas del SOW, pendientes o no", () => {
    expect(problems(() => {})).toBe("");
    expect(
      problems((index) => {
        delete row(index).pending;
        row(index).links = [{ text: text("Tag"), to: "https://github.com/JuanWimmin/raiz-relayer" }];
        row(index).checks = [{ in: "raiz-relayer", run: ["bash", "scripts/verify-tag.sh", "v0.4.0"], expect: text("bien") }];
      }),
    ).toBe("");
  });

  it("no vale si falta una fila que pide el SOW, si sobra o si están en otro orden", () => {
    expect(problems((index) => index.deliverables[0]!.rows.pop())).toContain("E1.rows: tienen que ser E1.1");
    expect(problems((index) => index.deliverables.pop())).toContain("deliverables: tienen que ser E1, E2, E3, E4, D1, D2, D3");
    expect(problems((index) => index.deliverables[1]!.rows.reverse())).toContain("E2.rows");
  });

  it("no vale una fila que no está pendiente y no dice dónde está la prueba", () => {
    expect(problems((index) => delete row(index).pending)).toContain("E1.1: no dice dónde está la prueba");
  });

  it("no deja meter un guion dentro de la orden ni salir del repositorio", () => {
    const withCheck = (folder: string, run: string[]) => problems((index) => (row(index).checks = [{ in: folder, run, expect: text("bien") }]));
    expect(withCheck("Protocolo_Raiz", ["bash", "-c", "echo bien"])).toContain("tiene que llamar a un archivo del repositorio");
    expect(withCheck("Protocolo_Raiz", ["node", "-e", "0"])).toContain("tiene que llamar a un archivo del repositorio");
    expect(withCheck("Protocolo_Raiz", ["curl", "x.sh"])).toContain("el programa tiene que ser uno de");
    expect(withCheck("Protocolo_Raiz/../otro", ["node", "x.ts"])).toContain("ser una carpeta suya");
    expect(withCheck("otro", ["node", "x.ts"])).toContain("tiene que empezar por Protocolo_Raiz o raiz-relayer");
    expect(withCheck("Protocolo_Raiz", ["gh", "attestation", "verify"])).toBe("");
  });

  it("no vale un campo desconocido, un texto en un solo idioma ni un SHA corto", () => {
    expect(problems((index) => Object.assign(row(index), { pendiente: true }))).toContain("campo desconocido: pendiente");
    expect(problems((index) => Object.assign(row(index).claim, { en: undefined }))).toContain("E1.1.claim.en");
    expect(problems((index) => (index.deliverables[0]!.commit = "aed197e"))).toContain("tiene que ser el SHA completo o null");
  });

  it("distingue una URL de una ruta del repositorio", () => {
    expect(isUrl("https://github.com/a/b")).toBe(true);
    expect(isUrl("http://github.com/a/b")).toBe(false);
    expect(isUrl("https://github.com/a) [otro](https://x.org")).toBe(false);
    expect(isRepoPath("docs/contracts/keys.md")).toBe(true);
    expect(isRepoPath("evidence/e3/device/")).toBe(true);
    expect(isRepoPath("../fuera.md")).toBe(false);
    expect(isRepoPath("/etc/hosts")).toBe(false);
  });

  it("solo un Markdown puede llevar sección", () => {
    expect(isRepoLink("docs/limits.md")).toBe(true);
    expect(isRepoLink("docs/limits.md#el-pago-sin-señal")).toBe(true);
    expect(isRepoLink("docs/limits.md#")).toBe(false);
    expect(isRepoLink("docs/limits.md#una#otra")).toBe(false);
    expect(isRepoLink("docs/limits.md#a) [otro](https://x.org")).toBe(false);
    expect(isRepoLink("../fuera.md#titulo")).toBe(false);
    expect(isRepoLink("contracts/pool/src/lib.rs#L10")).toBe(false);
  });
});
