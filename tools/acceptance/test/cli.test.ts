import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { main } from "../src/cli.ts";
import type { Row } from "../src/index-file.ts";
import { fakeFetch, removeRepositories, repository, sampleIndex, text } from "./helpers/index.ts";

afterEach(removeRepositories);

async function cli(root: string, args: string[], answers: Record<string, unknown> = {}) {
  const out: string[] = [];
  const err: string[] = [];
  const code = await main(args, { out: (line) => out.push(line), err: (line) => err.push(line) }, { root, remote: fakeFetch(answers) });
  return { code, out: out.join("\n"), err: err.join("\n") };
}

/** Un repositorio con su índice y sus dos páginas al día. */
async function ready(rows: Record<string, Partial<Row>>, files: Record<string, string> = {}): Promise<string> {
  const root = repository({ "evidence/index.json": JSON.stringify(sampleIndex(rows)), ...files });
  expect((await cli(root, ["render"])).code).toBe(0);
  return root;
}

/** Todas las filas resueltas: las mira una persona, salvo las que se pasen. */
function allDone(rows: Record<string, Partial<Row>> = {}): Record<string, Partial<Row>> {
  const done: Partial<Row> = { links: [{ text: text("Guía"), to: "docs/guia.md" }], person: text("lo mira una persona") };
  return { ...Object.fromEntries(sampleIndex().deliverables.flatMap((d) => d.rows.map((row) => [row.id, done]))), ...rows };
}
const guide = { "docs/guia.md": "# Guía\n" };
const order = (script: string, repositoryName = "Protocolo_Raiz"): Partial<Row> => ({
  links: [{ text: text("Guía"), to: "docs/guia.md" }],
  checks: [{ in: `${repositoryName}/tools`, run: ["node", script], expect: text("bien") }],
});

describe("check", () => {
  it("pasa con las páginas al día y falla si alguien las edita a mano", async () => {
    const root = await ready({});
    expect(await cli(root, ["check"])).toMatchObject({ code: 0, out: expect.stringContaining("40 filas, 40 pendientes") });
    writeFileSync(join(root, "EVIDENCE.en.md"), `${readFileSync(join(root, "EVIDENCE.en.md"), "utf8")}\nañadido`);
    expect(await cli(root, ["check"])).toMatchObject({ code: 1, err: expect.stringContaining("EVIDENCE.en.md no es el que sale del índice") });
  });

  it("falla si una ruta o el archivo de una orden no están en el repositorio", async () => {
    const root = await ready({ "E4.1": { ...order("no-existe.ts"), links: [{ text: text("Guía"), to: "docs/otra.md" }] } });
    const { code, err } = await cli(root, ["check"]);
    expect(code).toBe(1);
    expect(err).toContain("E4.1: docs/otra.md no está en el repositorio");
    expect(err).toContain("E4.1: Protocolo_Raiz/tools/no-existe.ts no existe");
  });

  it("un enlace puede abrir una sección, y falla si el documento no la tiene", async () => {
    const to = (section: string) => ({ "E4.1": { links: [{ text: text("Guía"), to: `docs/guia.md#${section}` }] } });
    const files = { "docs/guia.md": "# Guía\n\n## Lo que no se probó, y límites\n" };
    const root = await ready(to("lo-que-no-se-probó-y-límites"), files);
    expect((await cli(root, ["check"])).code).toBe(0);
    expect(readFileSync(join(root, "EVIDENCE.md"), "utf8")).toContain("(docs/guia.md#lo-que-no-se-probó-y-límites)");
    expect((await cli(await ready(to("límites"), files), ["check"])).err).toContain("E4.1: docs/guia.md no tiene la sección #límites");
  });

  it("los IDs de v2 de deployments.json salen en la página; los de v1, no", async () => {
    const v2 = JSON.stringify({ schema: "raiz-deployments/2", networkPassphrase: "Test SDF Network ; September 2015", contracts: { pool: { id: "CPOOL" } } });
    expect(readFileSync(join(await ready({}, { "deployments.json": v2 }), "EVIDENCE.md"), "utf8")).toContain("contract/CPOOL");
    expect(readFileSync(join(await ready({}, { "deployments.json": '{"pool":"CV1"}' }), "EVIDENCE.md"), "utf8")).not.toContain("CV1");
  });

  it("el de pocket, de deployments.pocket.json, también sale", async () => {
    const pocket = JSON.stringify({ schema: "raiz-pocket-deployment/1", networkPassphrase: "Test SDF Network ; September 2015", id: "CPOCKET" });
    expect(readFileSync(join(await ready({}, { "deployments.pocket.json": pocket }), "EVIDENCE.en.md"), "utf8")).toContain("contract/CPOCKET");
  });
});

describe("verify", () => {
  it("una fila pendiente es un fallo, salvo que se diga lo contrario", async () => {
    const root = await ready({});
    expect(await cli(root, ["verify"])).toMatchObject({ code: 1, err: expect.stringContaining("E1.1, E1.2") });
    expect((await cli(root, ["verify", "--allow-pending"])).code).toBe(0);
  });

  it("corre las órdenes en su carpeta y dice lo que escribieron", async () => {
    const root = await ready(allDone({ "E4.2": order("bien.mjs") }), { ...guide, "tools/bien.mjs": 'console.log("todo en", process.cwd().split(/[\\\\/]/).at(-1))' });
    const { code, out } = await cli(root, ["verify"]);
    expect(code).toBe(0);
    expect(out).toContain("E4.2 ok\n    todo en tools");
    expect(out).toContain("E1.1 person\n    lo comprueba una persona");
  });

  it("falla si una orden sale con otro código, y sigue con las demás", async () => {
    const root = await ready(allDone({ "E1.1": order("mal.mjs"), "E4.2": order("bien.mjs") }), { ...guide, "tools/mal.mjs": 'console.error("no cuadra"); process.exit(3)', "tools/bien.mjs": 'console.log("bien")' });
    const summary = join(root, "resumen.md");
    const { code, out, err } = await cli(root, ["verify", "--summary", summary]);
    expect(code).toBe(1);
    expect(err).toContain("No se cumplen o faltan: E1.1");
    expect(out).toContain("node mal.mjs terminó con código 3: no cuadra");
    expect(out).toContain("E4.2 ok");
    expect(readFileSync(summary, "utf8")).toContain("| E1.1 | **FALLA** |");
  });

  it("una orden que sale con 0 sin escribir lo que se espera no vale", async () => {
    const script = { "tools/tag.mjs": 'console.log("commit: aaaa")\nconsole.log("firma: buena")' };
    const says = (output: string): Partial<Row> => ({ ...order("tag.mjs"), checks: [{ in: "Protocolo_Raiz/tools", run: ["node", "tag.mjs"], output, expect: text("el commit del tag") }] });
    expect(await cli(await ready(allDone({ "E1.1": says("commit: aaaa") }), { ...guide, ...script }), ["verify"])).toMatchObject({ code: 0, out: expect.stringContaining("E1.1 ok\n    commit: aaaa") });
    expect(await cli(await ready(allDone({ "E1.1": says("commit: bbbb") }), { ...guide, ...script }), ["verify"])).toMatchObject({ code: 1, out: expect.stringContaining('no dijo "commit: bbbb"') });
  });

  it("una fila que solo afirma que sus documentos están se comprueba abriéndolos", async () => {
    const root = await ready(allDone({ "E3.5": { links: [{ text: text("Guía"), to: "docs/guia.md" }] } }), guide);
    expect(await cli(root, ["verify"])).toMatchObject({ code: 0, out: expect.stringContaining("E3.5 ok\n    1 enlaces abren") });
    expect(readFileSync(join(root, "EVIDENCE.md"), "utf8")).toContain("Automática: los enlaces abren");
  });

  it("falla si un enlace no responde", async () => {
    const url = "https://github.com/JuanWimmin/raiz-relayer";
    const root = await ready(allDone({ "E1.5": { links: [{ text: text("Imagen"), to: url }], person: text("x") } }), guide);
    expect((await cli(root, ["verify"], { [url]: "<html>" })).code).toBe(0);
    expect(await cli(root, ["verify"], { [url]: 404 })).toMatchObject({ code: 1, out: expect.stringContaining(`${url} respondió 404`) });
  });

  it("una orden del relayer necesita su copia", async () => {
    const relayer = repository({ "tools/bien.mjs": 'console.log("desde el relayer")' });
    const root = await ready(allDone({ "E1.1": order("bien.mjs", "raiz-relayer") }), guide);
    expect(await cli(root, ["verify"])).toMatchObject({ code: 1, out: expect.stringContaining("falta decir dónde está con --relayer") });
    expect(await cli(root, ["verify", "--relayer", relayer])).toMatchObject({ code: 0, out: expect.stringContaining("desde el relayer") });
  });
});

describe("la línea de órdenes", () => {
  it("sale con 2 y la ayuda si los argumentos no valen", async () => {
    const root = await ready({});
    for (const args of [[], ["otra"], ["tx"], ["tx", "corto"], ["release", "--repo", "a/b"], ["release", "--repo", "a b", "--tag", "v1"], ["check", "sobra"], ["render", "--x"]]) {
      expect(await cli(root, args), args.join(" ")).toMatchObject({ code: 2, err: expect.stringContaining("Uso:") });
    }
    expect((await cli(root, ["--help"])).code).toBe(0);
  });
});
