import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { type EvidenceIndex, REQUIRED, type Row, SCHEMA } from "../../src/index-file.ts";

export const SHA = "a".repeat(40);
export const text = (value: string) => ({ es: value, en: `${value} (en)` });

/** Un índice completo y válido en el que todo está pendiente, salvo lo que se pase. */
export function sampleIndex(rows: Record<string, Partial<Row>> = {}): EvidenceIndex {
  return {
    schema: SCHEMA,
    deliverables: Object.entries(REQUIRED).map(([id, required]) => ({
      id,
      title: text(`Entregable ${id}`),
      repo: "JuanWimmin/raiz-relayer",
      tag: "v0.4.0",
      commit: SHA,
      rows: Object.entries(required).map(([row, what]) => ({
        id: row,
        claim: text(what),
        links: [],
        checks: [],
        ...(rows[row] ?? { pending: text("falta publicar") }),
      })),
    })),
  };
}

const folders: string[] = [];

/** Una carpeta que hace de repositorio, con esos archivos. */
export function repository(files: Record<string, string>): string {
  const root = mkdtempSync(join(tmpdir(), "raiz-acceptance-"));
  folders.push(root);
  for (const [path, content] of Object.entries(files)) {
    mkdirSync(dirname(join(root, path)), { recursive: true });
    writeFileSync(join(root, path), content);
  }
  return root;
}

export function removeRepositories(): void {
  for (const folder of folders.splice(0)) rmSync(folder, { recursive: true, force: true });
}

/** Responde por URL: un objeto es JSON, un texto o un Buffer van tal cual, un número es un estado sin cuerpo. */
export function fakeFetch(answers: Record<string, unknown>): { fetch: typeof fetch; seen: Array<{ url: string; authorization: string | null }> } {
  const seen: Array<{ url: string; authorization: string | null }> = [];
  const fake = async (input: string | URL | Request, init?: RequestInit): Promise<Response> => {
    const url = String(input);
    seen.push({ url, authorization: new Headers(init?.headers).get("authorization") });
    const answer = answers[url];
    if (answer === undefined) return new Response(null, { status: 404 });
    if (typeof answer === "number") return new Response(null, { status: answer });
    if (typeof answer === "string") return new Response(answer);
    if (Buffer.isBuffer(answer)) return new Response(new Uint8Array(answer));
    return Response.json(answer);
  };
  return { fetch: fake as typeof fetch, seen };
}
