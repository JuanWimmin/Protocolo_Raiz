/** La página de evidencia en un idioma, generada del índice: no se escribe a mano. */
import type { Check, Deliverable, EvidenceIndex, Row, Text } from "./index-file.ts";

export type Language = keyof Text;

/** Los IDs de v2 que se muestran en el E2; salen de `deployments.json`, no del índice. */
export interface Contracts {
  passphrase: string;
  ids: ReadonlyArray<readonly [name: string, id: string]>;
}

export const PAGES: Readonly<Record<Language, string>> = { es: "EVIDENCE.md", en: "EVIDENCE.en.md" };

const WORDS = {
  es: {
    title: "# Evidencia del SOW 2 de RAÍZ",
    other: `[English](${PAGES.en})`,
    banner: "Solo testnet, sin auditoría, no apta para dinero real.",
    intro:
      "Una fila por cada verificación de la tabla de aceptación del SOW 2 (sección 6.1). Las filas «Automática» las vuelve a comprobar el CI con las órdenes que están debajo de cada tabla. Las filas «Persona» hay que mirarlas.",
    repo: "Repositorio",
    version: "versión",
    commit: "commit",
    unpublished: "todavía sin publicar",
    head: "| | Qué se comprueba | Dónde está | Cómo se comprueba |",
    machine: "Automática",
    opened: "Automática: los enlaces abren",
    person: "Persona",
    pending: "**Pendiente**",
    complementary: "complementaria",
    commands: "Órdenes para repetirlo",
    from: "desde",
    expect: "Resultado esperado",
    contracts: "Contratos v2 en testnet",
    again: "## Cómo repetirlo todo",
    steps: [
      "Hacen falta Node 24, Python 3, `git`, `bash` y `gh` con sesión iniciada.",
      "Clona los dos repositorios en la misma carpeta, con sus tags, y corre esto desde `Protocolo_Raiz`:",
    ],
  },
  en: {
    title: "# RAÍZ SOW 2 evidence",
    other: `[Español](${PAGES.es})`,
    banner: "Testnet only, unaudited, not fit for real money.",
    intro:
      "One row per check in the SOW 2 acceptance table (section 6.1). CI re-checks the “Automatic” rows with the commands listed under each table. The “Person” rows need someone to look at them.",
    repo: "Repository",
    version: "version",
    commit: "commit",
    unpublished: "not published yet",
    head: "| | What is checked | Where it is | How it is checked |",
    machine: "Automatic",
    opened: "Automatic: the links open",
    person: "Person",
    pending: "**Pending**",
    complementary: "complementary",
    commands: "Commands to repeat it",
    from: "from",
    expect: "Expected result",
    contracts: "v2 contracts on testnet",
    again: "## How to repeat all of it",
    steps: [
      "You need Node 24, Python 3, `git`, `bash` and a signed-in `gh`.",
      "Clone both repositories into the same folder, with their tags, and run this from `Protocolo_Raiz`:",
    ],
  },
} as const;

/** La orden tal como se escribe en una terminal. */
export function shell(argv: readonly string[]): string {
  return argv.map((arg) => (/^[\w@%+=:,./-]+$/.test(arg) ? arg : `'${arg.replaceAll("'", "'\\''")}'`)).join(" ");
}

/** Un texto dentro de una celda: la barra cerraría la columna. */
const cell = (text: string): string => text.replaceAll("|", "\\|");

function how(row: Row, language: Language): string {
  const words = WORDS[language];
  if (row.pending !== undefined) return `${words.pending}: ${cell(row.pending[language])}`;
  const parts: string[] = row.checks.length > 0 ? [words.machine] : [];
  if (row.person !== undefined) parts.push(`${words.person}: ${cell(row.person[language])}`);
  return parts.length > 0 ? parts.join("<br>") : words.opened;
}

function rowLine(row: Row, language: Language): string {
  const claim = cell(row.claim[language]) + (row.complementary === true ? ` *(${WORDS[language].complementary})*` : "");
  const links = row.links.map((link) => `[${cell(link.text[language])}](${link.to})`).join("<br>");
  return `| ${row.id} | ${claim} | ${links} | ${how(row, language)} |`;
}

function command(check: Check, language: Language): string[] {
  const words = WORDS[language];
  return [`${words.from} \`${check.in}\`:`, "", "```bash", shell(check.run), "```", "", `${words.expect}: ${check.expect[language]}${check.output === undefined ? "" : ` (\`${check.output}\`)`}`, ""];
}

function section(deliverable: Deliverable, language: Language, contracts: Contracts | null): string[] {
  const words = WORDS[language];
  const url = `https://github.com/${deliverable.repo}`;
  const version =
    deliverable.commit === null
      ? `${words.version} \`${deliverable.tag}\` (${words.unpublished})`
      : `${words.version} [\`${deliverable.tag}\`](${url}/releases/tag/${deliverable.tag}) · ${words.commit} [\`${deliverable.commit}\`](${url}/commit/${deliverable.commit})`;
  const lines = [
    `## ${deliverable.id} · ${deliverable.title[language]}`,
    "",
    `${words.repo} [${deliverable.repo}](${url}) · ${version}`,
    "",
    words.head,
    "|---|---|---|---|",
    ...deliverable.rows.map((row) => rowLine(row, language)),
    "",
  ];
  if (contracts !== null && deliverable.id === "E2") {
    lines.push(`**${words.contracts}** (\`${contracts.passphrase}\`):`, "");
    for (const [name, id] of contracts.ids) lines.push(`- ${name}: [\`${id}\`](https://stellar.expert/explorer/testnet/contract/${id})`);
    lines.push("");
  }
  const repeatable = deliverable.rows.filter((row) => row.pending === undefined && row.checks.length > 0);
  if (repeatable.length > 0) {
    lines.push("<details>", `<summary>${words.commands}</summary>`, "");
    for (const row of repeatable) for (const check of row.checks) lines.push(`**${row.id}**, ${command(check, language).join("\n")}`);
    lines.push("</details>", "");
  }
  return lines;
}

export function render(index: EvidenceIndex, language: Language, contracts: Contracts | null): string {
  const words = WORDS[language];
  const lines = [
    "<!-- Generado de evidence/index.json por tools/acceptance (`node src/cli.ts render`). No se edita a mano. -->",
    "",
    words.title,
    "",
    words.other,
    "",
    `> ${words.banner}`,
    "",
    words.intro,
    "",
    ...index.deliverables.flatMap((deliverable) => section(deliverable, language, contracts)),
    words.again,
    "",
    words.steps[0],
    words.steps[1],
    "",
    "```bash",
    "for tool in evidence metric ttl; do (cd tools/$tool && npm ci --ignore-scripts); done",
    "node tools/acceptance/src/cli.ts verify --relayer ../raiz-relayer",
    "```",
    "",
  ];
  return lines.join("\n");
}
