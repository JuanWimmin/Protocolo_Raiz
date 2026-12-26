// Punto de entrada: `node src/cli.ts verify|deploy|verify-pocket|deploy-pocket …` (Node 24 ejecuta el
// TypeScript quitando los tipos, sin compilar). La clave del operador sale del entorno y no se queda en él.
import { main, redact } from "./main.ts";

const env = { ...process.env };
delete process.env["OPERATOR_SECRET"];

let code: number;
try {
  code = await main(process.argv.slice(2), env, {
    out: (line) => process.stdout.write(`${line}\n`),
    err: (line) => process.stderr.write(`${line}\n`),
  });
} catch (error) {
  // Lo que se escape de main sale como una línea, sin traza y sin nada con forma de clave.
  process.stderr.write(`error inesperado: ${redact((error as Error).message, env["OPERATOR_SECRET"]?.trim() ?? null)}\n`);
  code = 1;
}
process.exitCode = code;
