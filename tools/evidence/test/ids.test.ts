import { createHash } from "node:crypto";
import { describe, expect, it } from "vitest";
import { Networks } from "@stellar/stellar-sdk";
import { contractSalt, deriveContractId, territoryId, consentHash, toHex } from "../src/ids.ts";
import { CONTRACT_NAMES } from "../src/constants.ts";

// Vector sacado el 2026-12-09 con stellar-cli 30.0.1, sin red (el RPC apunta a un puerto cerrado,
// así que la orden no pudo consultarlo):
//   stellar contract id wasm --salt <salt> --source-account <cuenta> \
//     --network-passphrase "Test SDF Network ; September 2015" --rpc-url http://127.0.0.1:9
// La cuenta es la clave pública de la semilla SHA-256("raiz/e2/vector-id-contrato"); los salts son
// los de la release "v0.5.0-alpha.1".
const VECTOR_ACCOUNT = "GD74PPZCJ4HJUJRO2VTDQSJZ2VLFPR36KYYDRLX6QCPQSTCV6DXP2OG6";
const VECTOR_RELEASE = "v0.5.0-alpha.1";
const VECTOR = {
  pool: {
    salt: "f3dce085ca6bbddd3328de62228d14b4d2db00db754582a385c205df930d66cd",
    id: "CBF2655IMVQAFBSELKDACRP4PSADYIW53AXF547FMXV7SO3BI37TWICH",
  },
  governance: {
    salt: "bc71277e917aaeb16067e7d5a02ad9024382b783ffc1ce7603ec00e603de7565",
    id: "CC4YMCHLK55DOLCCSZSKSCB2SUKGOZSGIADBSAJKKSNXTOLGIYWAJYU5",
  },
  treasury: {
    salt: "36bdc91eca6186b787ca473dcd78ccb87204ebc2c203b39d97bcf2897a6bf3b3",
    id: "CCG4EIAM3BJ3BCHNAMJ3PHVF4LUNSNIHC7UDDB57SMYVG47W4Q2RRPRQ",
  },
  rewards: {
    salt: "8d92fe063ec160cd3ece5670bd82df8a45919376c5cbb288579542f948fbcbcd",
    id: "CCJ3NAD2FBHYM36C563JKGAEBJUXRICO2ZZPLY3RILW3J4GCRRZDEPA7",
  },
  yield_adapter: {
    salt: "5f11f2b7463f7e977648bbf2ffa952170d332adee682139efc6c06b5e8781399",
    id: "CCB2RI6TDRUPDJW32WBHEWAP42YJOTAXUSZWI6AJSGR3XWGFZVYLD7DN",
  },
} as const;

describe("salts", () => {
  it("cada contrato tiene salt = SHA-256(\"raiz/v2/<nombre>/<release>\")", () => {
    for (const name of CONTRACT_NAMES) {
      expect(toHex(contractSalt(name, VECTOR_RELEASE))).toBe(VECTOR[name].salt);
      const expected = createHash("sha256").update(`raiz/v2/${name}/${VECTOR_RELEASE}`).digest("hex");
      expect(toHex(contractSalt(name, VECTOR_RELEASE))).toBe(expected);
    }
  });

  it("dos releases distintas dan salts distintos", () => {
    expect(toHex(contractSalt("pool", "v0.5.0-alpha.1"))).not.toBe(toHex(contractSalt("pool", "v0.5.0-alpha.2")));
  });
});

describe("ID de contrato", () => {
  it("coincide con el vector de stellar contract id wasm", () => {
    for (const name of CONTRACT_NAMES) {
      const salt = contractSalt(name, VECTOR_RELEASE);
      expect(deriveContractId(VECTOR_ACCOUNT, salt, Networks.TESTNET)).toBe(VECTOR[name].id);
    }
  });

  it("depende de la passphrase de la red", () => {
    const salt = contractSalt("pool", VECTOR_RELEASE);
    expect(deriveContractId(VECTOR_ACCOUNT, salt, Networks.PUBLIC)).not.toBe(VECTOR.pool.id);
  });
});

describe("territorio y consentimiento de la siembra", () => {
  it("el territorio de prueba es SHA-256(\"raiz/territory/e2-evidencia\") (plan 4.6)", () => {
    expect(toHex(territoryId("e2-evidencia"))).toBe(
      createHash("sha256").update("raiz/territory/e2-evidencia").digest("hex"),
    );
  });

  it("el consentimiento es SHA-256 de la frase fija de la evidencia", () => {
    expect(toHex(consentHash())).toBe(
      createHash("sha256").update("raiz/e2/evidencia: comercio de prueba, sin persona detrás", "utf8").digest("hex"),
    );
  });
});
