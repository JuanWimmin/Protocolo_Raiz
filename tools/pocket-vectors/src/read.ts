// Comprueba sin red el texto de un QR de pago, como la app del comercio, y cuenta lo que dice. Sirve para
// ver qué nivel le dio RAÍZ a la llave que pagó sin fiarse de una pantalla: el recibo va firmado.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { checkContainer, decodeContainer, type Reader } from "./container.ts";

type App = Omit<Reader, "merchant">;

const inRepository = (path: string): string => readFileSync(fileURLToPath(new URL(`../../../${path}`, import.meta.url)), "utf8");

/** Lo que trae la app: el contrato, el activo y las claves públicas con las que RAÍZ firma los recibos. */
export function shipped(): App {
  const { networkPassphrase, id, asset } = JSON.parse(inRepository("deployments.pocket.json"));
  const keys = inRepository("android/app/src/main/assets/pocket-receipt-keys.txt").split("\n").map((line) => line.trim());
  return { networkPassphrase, contract: id, asset: asset.contract, operatorKeys: keys.filter((key) => key !== "") };
}

/** De stroops a USDC, sin redondear: 125000000 es "12,5". */
function usdc(stroops: bigint): string {
  const digits = stroops.toString().padStart(8, "0");
  const decimals = digits.slice(-7).replace(/0+$/, "");
  return digits.slice(0, -7) + (decimals === "" ? "" : `,${decimals}`);
}

/** Lanza [Rejection] si las firmas o los campos no valen. No mira para qué comercio es, si venció ni si ya se cobró. */
export function explain(text: string, app: App): string {
  const { merchant } = decodeContainer(text).payment;
  const { contract, pocketId, payment, receipt } = checkContainer(text, { ...app, merchant });
  return `El recibo y el pago están bien firmados.
  Recibo    nivel ${receipt.level}, firmado por RAÍZ con una clave de las que trae la app
  Bolsillo  ${pocketId.toString("hex")}, llave ${payment.keyIndex}, de hasta ${usdc(receipt.cap)} USDC
  Contrato  ${contract}
  Pago      ${usdc(payment.amount)} USDC ${payment.contribute ? "con" : "sin"} aporte, a ${merchant}
  Plazos    pagar hasta el ledger ${receipt.validUntil} y cobrar hasta el ${receipt.redeemUntil}
No dice si ya se cobró: eso solo lo sabe el contrato.`;
}
