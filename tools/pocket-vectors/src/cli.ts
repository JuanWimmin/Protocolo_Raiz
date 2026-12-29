// Escribe el archivo de vectores, comprueba que el publicado es el que sale de este código, o lee un pago.
import { readFileSync, writeFileSync } from "node:fs";
import { sha256 } from "./bytes.ts";
import { Rejection } from "./container.ts";
import { buildFixture, FIXTURE_PATH, serialize } from "./fixture.ts";
import { explain, shipped } from "./read.ts";

const USAGE = `Vectores del pago diferido v1 (docs/protocol/pocket-envelope-v1.md).

Uso:
  node src/cli.ts write
  node src/cli.ts check
  node src/cli.ts read <archivo>

  write  Escribe contracts/vectors/pocket/envelope-v1.json.
  check  Falla si el archivo publicado no es, byte a byte, el que sale de este código.
  read   Comprueba sin red el texto del QR de un pago y dice su nivel, su monto y sus plazos.`;

const REASONS = "Cada motivo está en docs/protocol/pocket-envelope-v1.md, apartado 9.1.";
const OTHER_CONTRACT =
  "El pago es de otro contrato, y aquí solo valen los de deployments.pocket.json. Para uno de un despliegue anterior, usa el repositorio en su commit.";

const [order, file] = process.argv.slice(2);
const text = order === "write" || order === "check" ? serialize(buildFixture()) : "";
if (order === "write") writeFileSync(FIXTURE_PATH, text);
if (order === "check" && readFileSync(FIXTURE_PATH, "utf8") !== text) {
  console.error(
    "contracts/vectors/pocket/envelope-v1.json no es el que sale de este código. Se rehace con: node src/cli.ts write",
  );
  process.exit(1);
}
if (order === "read" && file !== undefined) {
  let saved = "";
  try {
    saved = readFileSync(file, "utf8").trim();
  } catch {
    console.error(`No se puede leer ${file}`);
    process.exit(1);
  }
  try {
    console.log(explain(saved, shipped()));
  } catch (error) {
    if (!(error instanceof Rejection)) throw error;
    console.error(`No vale: ${error.reason}. ${error.reason === "contract" ? OTHER_CONTRACT : REASONS}`);
    process.exitCode = 1;
  }
} else if (text) {
  console.log(`envelope-v1.json: ${Buffer.byteLength(text)} bytes, SHA-256 ${sha256(Buffer.from(text)).toString("hex")}`);
} else {
  console.log(USAGE);
  process.exitCode = order === undefined || order === "--help" ? 0 : 2;
}
