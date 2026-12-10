import { describe, expect, it } from "vitest";
import { Account, Address, Keypair, MuxedAccount, StrKey, nativeToScVal, xdr } from "@stellar/stellar-sdk";
import { containsAccount, entryChanges, shapeProblems, type ShapeProblem } from "../src/chain.ts";

// D-21: ningún evento de RAÍZ lleva al pagador. La comprobación tiene que verlo en cualquiera de sus
// formas. Los símbolos de Soroban tienen como mucho 32 caracteres y una StrKey tiene 56 o 69: un
// símbolo así no se puede serializar, pero la función tiene que reconocerlo igual (se prueba en memoria).

const payer = Keypair.random();
const G = payer.publicKey();
const M = new MuxedAccount(new Account(G, "0"), "123456789").accountId();
const HEX = Buffer.from(payer.rawPublicKey()).toString("hex");
const other = Keypair.random().publicKey();
const otherM = new MuxedAccount(new Account(other, "0"), "123456789").accountId();

const str = (s: string) => xdr.ScVal.scvString(s);
const sym = (s: string) => xdr.ScVal.scvSymbol(s);
const bytes = (b: Uint8Array | string) => xdr.ScVal.scvBytes(typeof b === "string" ? Buffer.from(b, "latin1") : Buffer.from(b));

describe("containsAccount reconoce al pagador en cada forma", () => {
  const found: ReadonlyArray<[string, xdr.ScVal]> = [
    ["dirección G (ScAddress de cuenta)", new Address(G).toScVal()],
    ["dirección M (ScAddress muxed con la misma ed25519)", new Address(M).toScVal()],
    ["G dentro de un texto", str(`pagó ${G} hoy`)],
    ["G en minúsculas dentro de un texto", str(G.toLowerCase())],
    ["M dentro de un texto", str(`ref:${M}`)],
    ["M en minúsculas dentro de un texto", str(M.toLowerCase())],
    ["hexadecimal de la clave dentro de un texto", str(`k=${HEX}`)],
    ["hexadecimal en mayúsculas dentro de un texto", str(HEX.toUpperCase())],
    ["G dentro de un símbolo (en memoria)", sym(G)],
    ["M dentro de un símbolo (en memoria)", sym(M)],
    ["hexadecimal dentro de un símbolo (en memoria)", sym(HEX)],
    ["los 32 bytes de la clave", bytes(payer.rawPublicKey())],
    ["la clave entre otros bytes", bytes(Buffer.concat([Buffer.from([1, 2, 3]), payer.rawPublicKey(), Buffer.from([9])]))],
    ["G como texto dentro de unos bytes", bytes(`x${G}`)],
    ["M como texto dentro de unos bytes", bytes(M)],
    ["hexadecimal como texto dentro de unos bytes", bytes(HEX)],
    ["anidado en un vector y un mapa", xdr.ScVal.scvVec([xdr.ScVal.scvU32(1), xdr.ScVal.scvMap([new xdr.ScMapEntry({ key: sym("who"), val: new Address(M).toScVal() })])])],
    ["como clave de un mapa", xdr.ScVal.scvMap([new xdr.ScMapEntry({ key: str(G), val: xdr.ScVal.scvVoid() })])],
    ["los 32 bytes de la clave como ID de contrato", new Address(StrKey.encodeContract(payer.rawPublicKey())).toScVal()],
  ];
  for (const [label, value] of found) {
    it(label, () => {
      expect(containsAccount(value, G)).toBe(true);
    });
  }

  it("no da falsos positivos con otra cuenta, otra muxed, otro contrato o valores sin relación", () => {
    const values = [
      new Address(other).toScVal(),
      new Address(otherM).toScVal(),
      new Address(StrKey.encodeContract(Keypair.random().rawPublicKey())).toScVal(),
      str(`${other} ${otherM} ${Buffer.from(Keypair.random().rawPublicKey()).toString("hex")}`),
      sym("payment_v2"),
      bytes(Keypair.random().rawPublicKey()),
      nativeToScVal(12_345, { type: "u64" }),
      xdr.ScVal.scvVoid(),
    ];
    for (const v of values) expect(containsAccount(v, G)).toBe(false);
  });
});

// La forma que da stellar-core v30.0.0 a las listas de cambios de unos metadatos
// (`LedgerTxn::Impl::getChanges`; CAP-66 para lo que vuelve del archivo): en cada lista, cada
// entrada una sola vez, un `state` siempre con su `updated` o su `removed` justo detrás, y cada
// lista parte del valor en que la dejó la anterior.

describe("shapeProblems: la forma que da stellar-core a los cambios de unos metadatos", () => {
  const account = (g: string, balance: bigint, lastModified = 1): xdr.LedgerEntry =>
    new xdr.LedgerEntry({
      lastModifiedLedgerSeq: lastModified,
      data: xdr.LedgerEntryData.account(
        new xdr.AccountEntry({
          accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(g)),
          balance,
          seqNum: 1n,
          numSubEntries: 0,
          inflationDest: null,
          flags: 0,
          homeDomain: "",
          thresholds: new Uint8Array([1, 0, 0, 0]),
          signers: [],
          ext: xdr.AccountEntryExt.v0(),
        }),
      ),
      ext: xdr.LedgerEntryExt.v0(),
    });
  const key = (g: string): xdr.LedgerKey => xdr.LedgerKey.account(new xdr.LedgerKeyAccount({ accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(g)) }));
  const contract = new Address(StrKey.encodeContract(Buffer.alloc(32, 5))).toScAddress();
  const persistent = xdr.ContractDataDurability.persistent;
  const data = (name: string, value: number, durability = persistent): xdr.LedgerEntry =>
    new xdr.LedgerEntry({
      lastModifiedLedgerSeq: 1,
      data: xdr.LedgerEntryData.contractData(new xdr.ContractDataEntry({ ext: xdr.ExtensionPoint.v0(), contract, key: xdr.ScVal.scvSymbol(name), durability, val: xdr.ScVal.scvU32(value) })),
      ext: xdr.LedgerEntryExt.v0(),
    });
  const dataKey = (name: string): xdr.LedgerKey => xdr.LedgerKey.contractData(new xdr.LedgerKeyContractData({ contract, key: xdr.ScVal.scvSymbol(name), durability: persistent }));
  const ttl = (byte: number, liveUntil: number): xdr.LedgerEntry =>
    new xdr.LedgerEntry({ lastModifiedLedgerSeq: 1, data: xdr.LedgerEntryData.ttl(new xdr.TtlEntry({ keyHash: Buffer.alloc(32, byte), liveUntilLedgerSeq: liveUntil })), ext: xdr.LedgerEntryExt.v0() });
  const code = new xdr.LedgerEntry({
    lastModifiedLedgerSeq: 1,
    data: xdr.LedgerEntryData.contractCode(new xdr.ContractCodeEntry({ ext: xdr.ContractCodeEntryExt.v0(), hash: Buffer.alloc(32, 8), code: Buffer.from([0x00, 0x61, 0x73, 0x6d]) })),
    ext: xdr.LedgerEntryExt.v0(),
  });
  const S = (e: xdr.LedgerEntry) => xdr.LedgerEntryChange.ledgerEntryState(e);
  const U = (e: xdr.LedgerEntry) => xdr.LedgerEntryChange.ledgerEntryUpdated(e);
  const C = (e: xdr.LedgerEntry) => xdr.LedgerEntryChange.ledgerEntryCreated(e);
  const R = (e: xdr.LedgerEntry) => xdr.LedgerEntryChange.ledgerEntryRestored(e);
  const X = (k: xdr.LedgerKey) => xdr.LedgerEntryChange.ledgerEntryRemoved(k);
  const [a, b, c, d] = [0, 1, 2, 3].map(() => Keypair.random().publicKey()) as [string, string, string, string];
  /** Un problema en pocas palabras: tipo, lista, posición (o posiciones), la cuenta o el tipo de entrada, y de dónde partía. */
  const brief = (p: ShapeProblem): unknown[] => [
    p.kind,
    p.list,
    p.kind === "repeated" ? p.indexes : p.index,
    p.ref.account ?? p.ref.type,
    ...(p.kind === "startsElsewhere" || p.kind === "createdOverExisting" ? [p.left.list, p.left.index] : []),
  ];

  it("acepta lo que da la red: created, state + updated, state + removed y, de lo que vuelve del archivo, restored solo, restored + updated y restored + removed", () => {
    const list = [S(account(a, 5n)), U(account(a, 7n)), C(account(b, 1n)), S(account(c, 3n)), X(key(c)), R(data("A", 1)), U(data("A", 2)), R(ttl(1, 100)), U(ttl(1, 200)), R(data("B", 1)), X(dataKey("B")), R(code)];
    expect(shapeProblems([list])).toEqual([]);
  });

  it("señala el updated o el removed que no lleva delante el state o el restored de su misma entrada", () => {
    const list = [
      U(account(a, 7n)), // 0: el primero de la lista
      S(account(b, 1n)),
      U(account(a, 8n)), // 2: delante va el state de otra entrada
      C(account(c, 1n)),
      U(account(c, 2n)), // 4: delante va el created de la misma entrada
      S(account(d, 1n)),
      U(account(d, 2n)), // bien
      U(account(d, 3n)), // 7: delante va un updated
      X(key(b)), // 8: delante va un updated de otra entrada
    ];
    const unpaired = shapeProblems([list]).flatMap((p) => (p.kind === "unpaired" ? [[p.index, p.change, p.ref.account, p.previous?.kind ?? null, p.previous?.ref.account ?? null]] : []));
    expect(unpaired).toEqual([
      [0, "updated", a, null, null],
      [2, "updated", a, "state", b],
      [4, "updated", c, "created", c],
      [7, "updated", d, "updated", d],
      [8, "removed", b, "updated", d],
    ]);
  });

  it("señala un state solo, una entrada que aparece más de una vez en la lista y un restored de lo que no vuelve del archivo", () => {
    const list = [
      S(account(a, 5n)), // 0: state solo (detrás va otro state)
      S(account(a, 6n)),
      U(account(a, 7n)), // la cuenta a, por segunda vez
      R(account(b, 1n)), // 3: una cuenta no se archiva
      U(account(b, 2n)),
      R(data("T", 1, xdr.ContractDataDurability.temporary)), // 5: un dato temporal tampoco
      S(account(c, 1n)), // 6: state solo, el último
    ];
    expect(shapeProblems([list]).map(brief)).toEqual([
      ["loneState", 0, 0, a],
      ["notRestorable", 0, 3, b],
      ["notRestorable", 0, 5, "contractData"],
      ["loneState", 0, 6, c],
      ["repeated", 0, [0, 1], a],
    ]);
  });

  it("entre listas, cada una parte del valor en que la dejó la anterior (sin lastModifiedLedgerSeq), y no crea lo que existe", () => {
    const lists = [
      [S(account(a, 5n)), U(account(a, 7n, 2)), S(account(c, 1n)), X(key(c)), S(data("A", 1)), U(data("A", 2))],
      [S(account(a, 7n, 9)), U(account(a, 8n)), C(account(b, 1n)), C(account(c, 4n))], // bien: a parte de 7 y c se borró
      [S(account(a, 5n)), U(account(a, 9n)), C(account(b, 2n)), R(data("A", 1)), U(data("A", 3))], // a parte de 5 y no de 8; b ya existe; A no parte de 2
      [S(account(d, 1n)), X(key(d))],
      [S(account(d, 1n)), U(account(d, 2n))], // d se borró
    ];
    expect(shapeProblems(lists).map(brief)).toEqual([
      ["startsElsewhere", 2, 0, a, 1, 1],
      ["createdOverExisting", 2, 2, b, 1, 2],
      ["startsElsewhere", 2, 3, "contractData", 0, 5],
      ["startsElsewhere", 4, 0, d, 3, 1],
    ]);
    const gone = shapeProblems(lists).find((p) => p.kind === "startsElsewhere" && p.list === 4);
    expect(gone?.kind === "startsElsewhere" ? gone.left.value : undefined).toBeNull();
  });

  it("entryChanges: un updated parte del state que lleva delante en su lista, no del final de la lista anterior", () => {
    const [same, split] = [entryChanges([S(account(a, 5n)), U(account(a, 7n))]), entryChanges([S(account(a, 5n))], [U(account(a, 7n))])];
    expect(same.map((x) => x.updates.map((u) => u.previous === null))).toEqual([[false]]);
    expect(split.map((x) => [x.kinds, x.updates.map((u) => u.previous === null)])).toEqual([[["state", "updated"], [true]]]);
  });
});
