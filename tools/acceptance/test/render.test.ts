import { describe, expect, it } from "vitest";
import { render, shell } from "../src/render.ts";
import { sampleIndex, SHA, text } from "./helpers/index.ts";

describe("la página de evidencia", () => {
  const index = sampleIndex({
    "E1.1": {
      claim: text("El tag | resuelve"),
      links: [{ text: text("Tag"), to: "https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.4.0" }],
      checks: [{ in: "raiz-relayer", run: ["bash", "scripts/verify-tag.sh", "v0.4.0"], expect: text("dice el commit") }],
    },
    "E1.6": { complementary: true, pending: text("falta el canje") },
    "E3.6": { links: [{ text: text("Grabación"), to: "evidence/e3/device/" }], person: text("hay que verla") },
  });

  it("dice qué se comprueba, dónde está y cómo, en los dos idiomas", () => {
    const spanish = render(index, "es", null);
    expect(spanish).toContain("> Solo testnet, sin auditoría, no apta para dinero real.");
    expect(spanish).toContain("| E1.1 | El tag \\| resuelve | [Tag](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.4.0) | Automática |");
    expect(spanish).toContain("| E1.6 | una credencial emitida con un código canjeado (complementaria) *(complementaria)* |  | **Pendiente**: falta el canje |");
    expect(spanish).toContain("| [Grabación](evidence/e3/device/) | Persona: hay que verla |");
    expect(spanish).toContain("**E1.1**, desde `raiz-relayer`:\n\n```bash\nbash scripts/verify-tag.sh v0.4.0\n```\n\nResultado esperado: dice el commit");
    expect(spanish).toContain(`commit [\`${SHA}\`](https://github.com/JuanWimmin/raiz-relayer/commit/${SHA})`);

    const english = render(index, "en", null);
    expect(english).toContain("> Testnet only, unaudited, not fit for real money.");
    expect(english).toContain("[Tag (en)]");
    expect(english).toContain("| Person: hay que verla (en) |");
    expect(english).toContain("**Pending**: falta el canje (en)");
  });

  it("un entregable sin commit dice que todavía no se publicó y no enlaza el Release", () => {
    const unpublished = sampleIndex();
    unpublished.deliverables[0]!.commit = null;
    const page = render(unpublished, "es", null);
    expect(page).toContain("versión `v0.4.0` (todavía sin publicar)");
  });

  it("los contratos de v2 salen en el E2", () => {
    const page = render(index, "es", { passphrase: "Test SDF Network ; September 2015", ids: [["pool", "CABC"]] });
    expect(page).toContain("- pool: [`CABC`](https://stellar.expert/explorer/testnet/contract/CABC)");
    expect(page.indexOf("CABC")).toBeGreaterThan(page.indexOf("## E2"));
    expect(page.indexOf("CABC")).toBeLessThan(page.indexOf("## E3"));
  });

  it("la orden se puede copiar en una terminal", () => {
    expect(shell(["node", "src/cli.ts", "run", "--job", "typecheck + test"])).toBe("node src/cli.ts run --job 'typecheck + test'");
    expect(shell(["bash", "it's"])).toBe("bash 'it'\\''s'");
  });
});
