// Constantes del despliegue de v2 y de su evidencia. Lo que sale del plan del SOW 2 lleva la sección.

/** Los cinco contratos, en el orden de `deployments.json` (plan 4.5). */
export const CONTRACT_NAMES = ["pool", "governance", "treasury", "rewards", "yield_adapter"] as const;
export type ContractName = (typeof CONTRACT_NAMES)[number];

export const MANIFEST_SCHEMA = "raiz-manifest/1";
export const DEPLOYMENTS_SCHEMA = "raiz-deployments/2";

/** Aporte del pago: `contribution_bps` es la constante 200 (plan 4.2). */
export const CONTRIBUTION_BPS = 200n;
export const BPS_DENOMINATOR = 10_000n;

/**
 * Precio de los dos pagos de la evidencia: 12,3456789 unidades. Con el 2 % el aporte no es entero
 * y el piso se nota: c = piso(123 456 789 × 200 / 10 000) = 2 469 135.
 */
export const PAYMENT_PRICE = 123_456_789n;

/** c = 0 con el aporte apagado; c = piso(P × 200 / 10 000) con el aporte encendido (plan 7.1). */
export function expectedContribution(price: bigint, contribute: boolean): bigint {
  return contribute ? (price * CONTRIBUTION_BPS) / BPS_DENOMINATOR : 0n;
}

/** Territorio de prueba de la siembra. No es `la-candelaria`: ese lo da de alta la siembra del E3, con comercios de muestra. */
export const SEED_TERRITORY = { slug: "e2-evidencia", name: "Evidencia E2" } as const;

/** Los dos comercios de prueba: cuentas nuevas, sin persona detrás. */
export const SEED_MERCHANTS = [
  { label: "A", name: "Comercio de prueba A" },
  { label: "B", name: "Comercio de prueba B" },
] as const;
export type MerchantLabel = (typeof SEED_MERCHANTS)[number]["label"];
export const SEED_MERCHANT_CATEGORY = "test";
export const SEED_LAT_E3 = 4597;
export const SEED_LNG_E3 = -74075;
/** El consentimiento de los comercios de prueba es el SHA-256 de esta frase. */
export const SEED_CONSENT_TEXT = "raiz/e2/evidencia: comercio de prueba, sin persona detrás";

/**
 * Procedencia de las direcciones de Blend en testnet: el archivo del repositorio de Blend que las
 * publica, en el último commit que lo cambió (comprobado el 2026-12-09). El emisor del activo
 * clásico no está en ese archivo: se comprueba derivando la dirección del contrato del activo de
 * `<código>:<emisor>` y la passphrase. Si Blend vuelve a desplegar testnet, esto se actualiza en
 * un PR, con el commit nuevo.
 */
export const BLEND_TESTNET_PROVENANCE = {
  repository: "https://github.com/blend-capital/blend-utils",
  file: "testnet.contracts.json",
  commit: "3e719416a3c8c3ada8cc1e82ac088953c087205d",
  url: "https://github.com/blend-capital/blend-utils/blob/3e719416a3c8c3ada8cc1e82ac088953c087205d/testnet.contracts.json",
  /** `ids.USDC` de ese archivo. */
  assetContract: "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
  /** `ids.TestnetV2` de ese archivo: el pool de Blend. */
  blendPool: "CCEBVDYM32YNYCVNRXQKDFFPISJJCV557CDZEIRBEE4NCV4KHPQ44HGF",
  /** Código y emisor del activo clásico; un test comprueba que derivan `assetContract`. */
  assetCode: "USDC",
  assetIssuer: "GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56",
} as const;

/** Valores por defecto de `deploy` para testnet (los mismos que usan los scripts de v1). */
export const TESTNET_DEFAULTS = {
  network: "testnet",
  networkPassphrase: "Test SDF Network ; September 2015",
  rpcUrl: "https://soroban-testnet.stellar.org",
  friendbotUrl: "https://friendbot.stellar.org",
  /** El faucet de Blend: `GET …/getAssets?userId=<G…>` devuelve el XDR que la cuenta firma. */
  blendFaucetUrl: "https://ewqw4hx7oa.execute-api.us-east-1.amazonaws.com/getAssets",
  keyClasses: "contracts/key-classes.json",
} as const;

/** Ledgers por día con los 5 s por ledger de testnet (plan 7.2.7). */
export const LEDGERS_PER_DAY = 17_280;
/** Las dos extensiones de TTL que se simulan: un paso de usuario (1 día) y uno del operador (7 días). */
export const TTL_MEASUREMENT_STEPS = [
  { label: "1d", ledgers: LEDGERS_PER_DAY },
  { label: "7d", ledgers: 7 * LEDGERS_PER_DAY },
] as const;

export function explorerTxUrl(network: string, hash: string): string {
  return `https://stellar.expert/explorer/${network}/tx/${hash}`;
}

export function explorerContractUrl(network: string, id: string): string {
  return `https://stellar.expert/explorer/${network}/contract/${id}`;
}

/**
 * Nombre de cada transacción que envía `deploy`; el archivo de evidencia es `NN-<nombre>.json`,
 * con NN el orden de envío.
 */
export const TX_NAMES = {
  upload: (contract: ContractName): string => `upload-${contract}`,
  deploy: (contract: ContractName): string => `deploy-${contract}`,
  territory: "register-territory",
  trustline: (label: string): string => `trustline-merchant-${label.toLowerCase()}`,
  merchant: (label: string): string => `register-merchant-${label.toLowerCase()}`,
  faucet: "faucet-payer",
  payment: (label: string, contribute: boolean): string =>
    `payment-${label.toLowerCase()}-contribute-${contribute ? "on" : "off"}`,
} as const;
