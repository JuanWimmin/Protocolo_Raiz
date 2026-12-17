/**
 * Lo que solo se puede comprobar en GitHub o en la red de prueba. Cada función devuelve una línea
 * que dice lo que vio y lanza `CLAIM` si la afirmación no se cumple.
 */
import { createHash } from "node:crypto";
import { AcceptanceError, describeError } from "./errors.ts";

export interface Remote {
  fetch: typeof fetch;
  /** Token de GitHub: sin él la API deja 60 peticiones por hora. Solo va a api.github.com. */
  token?: string | undefined;
}

const API = "https://api.github.com/repos";
const HORIZON = "https://horizon-testnet.stellar.org";
const SHA256 = /^[0-9a-f]{64}$/;

function deny(message: string): never {
  throw new AcceptanceError("CLAIM", message);
}

/** Pide una URL; reintenta solo lo pasajero (429 y 5xx). */
export async function request(url: string, remote: Remote, wait = 2_000): Promise<Response> {
  const headers: Record<string, string> = url.startsWith(`${API}/`) && remote.token ? { authorization: `Bearer ${remote.token}` } : {};
  for (let attempt = 1; ; attempt++) {
    let response: Response;
    try {
      response = await remote.fetch(url, { headers, signal: AbortSignal.timeout(60_000) });
    } catch (e) {
      if (attempt < 3) {
        await new Promise((resolve) => setTimeout(resolve, wait * attempt));
        continue;
      }
      throw new AcceptanceError("REMOTE", `${url}: ${describeError(e)}`);
    }
    if ((response.status !== 429 && response.status < 500) || attempt === 3) return response;
    await response.body?.cancel();
    await new Promise((resolve) => setTimeout(resolve, wait * attempt));
  }
}

async function ok(url: string, remote: Remote): Promise<Response> {
  const response = await request(url, remote);
  if (!response.ok) {
    await response.body?.cancel();
    if (response.status === 404) deny(`${url} no existe (404)`);
    throw new AcceptanceError("REMOTE", `${url} respondió ${response.status}`);
  }
  return response;
}

const json = async <T>(url: string, remote: Remote): Promise<T> => (await (await ok(url, remote)).json()) as T;

interface Run {
  status: string;
  conclusion: string | null;
  head_sha: string;
  path: string;
  html_url: string;
}

/** El run terminó bien, es de ese workflow y de ese commit, y cada trabajo pedido corrió y pasó. */
export async function checkRun(options: { repo: string; id: string; workflow: string; commit: string; jobs: readonly string[] }, remote: Remote): Promise<string> {
  const run = await json<Run>(`${API}/${options.repo}/actions/runs/${options.id}`, remote);
  // `path` puede traer la referencia detrás: `.github/workflows/ci.yml@refs/heads/main`.
  if (run.path.split("@")[0] !== `.github/workflows/${options.workflow}`) deny(`el run ${options.id} es de ${run.path}, no de ${options.workflow}`);
  if (run.head_sha !== options.commit) deny(`el run ${options.id} es del commit ${run.head_sha}, no de ${options.commit}`);
  if (run.status !== "completed" || run.conclusion !== "success") deny(`el run ${options.id} no está en verde: ${run.conclusion ?? run.status}`);
  if (options.jobs.length > 0) {
    const { jobs } = await json<{ jobs: Array<{ name: string; conclusion: string | null }> }>(`${API}/${options.repo}/actions/runs/${options.id}/jobs?per_page=100`, remote);
    for (const name of options.jobs) {
      const job = jobs.find((candidate) => candidate.name === name);
      // Un trabajo saltado no tumba el run, pero tampoco comprobó nada.
      if (job?.conclusion !== "success") deny(`en el run ${options.id}, el trabajo "${name}" ${job === undefined ? "no existe" : `terminó en ${job.conclusion ?? "nada"}`}`);
    }
  }
  return `${options.workflow} en verde sobre ${options.commit.slice(0, 7)}${options.jobs.length > 0 ? ` (${options.jobs.join(", ")})` : ""}: ${run.html_url}`;
}

interface Release {
  draft: boolean;
  immutable?: boolean;
  assets: Array<{ name: string; browser_download_url: string }>;
}

const releaseOf = (repo: string, tag: string, remote: Remote): Promise<Release> => json<Release>(`${API}/${repo}/releases/tags/${tag}`, remote);

async function download(release: Release, name: string, remote: Remote): Promise<Buffer> {
  const asset = release.assets.find((candidate) => candidate.name === name);
  if (asset === undefined) return deny(`el Release no tiene el adjunto ${name}`);
  return Buffer.from(await (await ok(asset.browser_download_url, remote)).arrayBuffer());
}

/** Publicado e inmutable, y cada adjunto con suma publicada tiene de verdad ese SHA-256. */
export async function checkRelease(options: { repo: string; tag: string }, remote: Remote): Promise<string> {
  const release = await releaseOf(options.repo, options.tag, remote);
  if (release.draft) deny(`el Release ${options.tag} es un borrador`);
  if (release.immutable !== true) deny(`el Release ${options.tag} no es inmutable: sus adjuntos se pueden cambiar`);
  const lists = release.assets.filter(({ name }) => name === "SHA256SUMS" || name.endsWith(".sha256")).map(({ name }) => name);
  if (lists.length === 0) deny(`el Release ${options.tag} no publica ningún SHA-256`);
  let checked = 0;
  for (const list of lists) {
    for (const line of (await download(release, list, remote)).toString("utf8").split("\n").filter((text) => text.trim() !== "")) {
      const [, declared = "", name = ""] = /^(\S+) [ *](\S+)\r?$/.exec(line) ?? [];
      if (!SHA256.test(declared)) deny(`${list} tiene una línea que no es de sha256sum: ${line}`);
      const actual = createHash("sha256").update(await download(release, name, remote)).digest("hex");
      if (actual !== declared) deny(`el SHA-256 de ${name} es ${actual} y ${list} dice ${declared}`);
      checked++;
    }
  }
  if (checked === 0) deny(`las sumas de ${options.tag} no nombran ningún adjunto`);
  return `Release ${options.tag} publicado e inmutable; ${checked} SHA-256 recalculados y coinciden`;
}

interface ClaimsReport {
  ok: boolean;
  commit: string | null;
  claims: Array<{ id: string; status: string; tests: Array<{ name: string; status: string }> }>;
}

/** El informe del Release es de ese commit y respalda, una por una, las afirmaciones de su modelo de amenazas. */
export async function checkClaims(options: { repo: string; tag: string; commit: string }, remote: Remote): Promise<string> {
  const report = JSON.parse((await download(await releaseOf(options.repo, options.tag, remote), "claims-report.json", remote)).toString("utf8")) as ClaimsReport;
  if (report.commit !== options.commit) deny(`el informe es del commit ${report.commit}, no de ${options.commit}`);
  if (!report.ok) deny("el informe dice que no está en verde");
  const model = await json<{ claims: Array<{ id: string }> }>(`https://raw.githubusercontent.com/${options.repo}/${options.commit}/docs/threat-model.claims.json`, remote);
  if (model.claims.length === 0) deny("el modelo de amenazas no tiene ninguna afirmación");
  for (const { id } of model.claims) {
    const claim = report.claims.find((candidate) => candidate.id === id);
    if (claim === undefined) deny(`el informe no trae la afirmación ${id}`);
    if (claim.status !== "passed" || claim.tests.length === 0 || claim.tests.some((test) => test.status !== "passed" || test.name === "")) {
      deny(`la afirmación ${id} no la respalda un test que pase`);
    }
  }
  return `${model.claims.length} afirmaciones del modelo de amenazas, cada una con un test que pasa`;
}

/** Cada transacción está en testnet y se aplicó. Horizon las pierde con cada reset de la red. */
export async function checkTransactions(hashes: readonly string[], remote: Remote): Promise<string> {
  for (const hash of hashes) {
    const transaction = await json<{ hash: string; successful: boolean }>(`${HORIZON}/transactions/${hash}`, remote);
    if (transaction.hash !== hash || !transaction.successful) deny(`la transacción ${hash} no se aplicó`);
  }
  return `${hashes.length} ${hashes.length === 1 ? "transacción aplicada" : "transacciones aplicadas"} en testnet`;
}
