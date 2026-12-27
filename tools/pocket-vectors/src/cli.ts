// Escribe el archivo de vectores o comprueba que el publicado es el que sale de este código.
import { readFileSync, writeFileSync } from "node:fs";
import { sha256 } from "./bytes.ts";
import { buildFixture, FIXTURE_PATH, serialize } from "./fixture.ts";

const USAGE = `Vectores del pago diferido v1 (docs/protocol/pocket-envelope-v1.md).

Uso:
  node src/cli.ts write
  node src/cli.ts check

  write  Escribe contracts/vectors/pocket/envelope-v1.json.
  check  Falla si el archivo publicado no es, byte a byte, el que sale de este código.`;

const order = process.argv[2];
const text = order === "write" || order === "check" ? serialize(buildFixture()) : "";
if (order === "write") writeFileSync(FIXTURE_PATH, text);
if (order === "check" && readFileSync(FIXTURE_PATH, "utf8") !== text) {
  console.error(
    "contracts/vectors/pocket/envelope-v1.json no es el que sale de este código. Se rehace con: node src/cli.ts write",
  );
  process.exit(1);
}
if (text) {
  console.log(`envelope-v1.json: ${Buffer.byteLength(text)} bytes, SHA-256 ${sha256(Buffer.from(text)).toString("hex")}`);
} else {
  console.log(USAGE);
  process.exitCode = order === undefined || order === "--help" ? 0 : 2;
}
