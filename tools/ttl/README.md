# tools/ttl — la CLI de TTL de RAÍZ v2

Mantiene vivas las entradas de los contratos de RAÍZ (plan del SOW 2, 10.2). Lee de
`ttl-manifest.json` qué entradas deben vivir y cómo se enumeran, las enumera contra la red con
`getLedgerEntries` (sin simular lecturas), las valida y:

- `check` dice qué está por debajo de un umbral (solo lee);
- `plan` escribe un plan de extensión: transacciones `ExtendFootprintTTL` **sin firmar**, con los
  recursos y la comisión de la simulación, que `ttl submit` (T2) firmará tal cual.

La CLI no firma ni envía nada: solo lee y simula. Node 24, sin más dependencias que
`@stellar/stellar-sdk`.

```bash
cd tools/ttl
npm ci --ignore-scripts
npm run typecheck
npm test
```

## Órdenes

```bash
node src/cli.ts check --manifest ttl-manifest.json --deployments ../../deployments.json \
  --list credentials=credenciales.json [--rpc-url URL] --threshold-days 30

node src/cli.ts plan --manifest ttl-manifest.json --deployments ../../deployments.json \
  --list credentials=credenciales.json [--rpc-url URL] \
  --source G… --target-days 120 --out plan-ttl/
```

| Opción | Qué es |
| --- | --- |
| `--manifest` | El manifiesto de claves (formato abajo). |
| `--deployments` | `deployments.json` del despliegue, esquema `raiz-deployments/2` (plan 4.5). |
| `--list NOMBRE=ARCHIVO` | El archivo de cada lista que usa el manifiesto (regla `list`). Una por lista; faltar una es un error de uso. |
| `--rpc-url` | El RPC. Por defecto `https://soroban-testnet.stellar.org`. Tiene que ser de la red del manifiesto. |
| `--threshold-days N` | `check`: el umbral. Por debajo: TTL menor que N días. Un TTL igual al umbral no está por debajo. |
| `--source G…` | `plan`: la cuenta que paga y firma. Tiene que existir: su secuencia fija la de las transacciones. |
| `--target-days N` | `plan`: el objetivo. Se extiende lo que esté por debajo de N días hasta N días. |
| `--out CARPETA` | `plan`: donde se escribe. Tiene que no existir o estar vacía: un plan no se sobrescribe. |

Los días se pasan a ledgers con el ritmo que publica la red (`ledgerTargetCloseTimeMilliseconds`;
en testnet, 5 s: 17 280 ledgers por día), redondeando hacia arriba.

### Códigos de salida

| Código | `check` | `plan` |
| --- | --- | --- |
| 0 | Todo lo que debe vivir está por encima del umbral. | Plan completo escrito. |
| 1 | Algo que debe vivir está por debajo del umbral, o archivado. Lo lista. | — |
| 2 | Argumentos que faltan o mal puestos (también un objetivo que pasa del máximo de la red). | Igual. |
| 3 | — | Plan escrito, pero hay entradas que deben vivir archivadas: quedan fuera y se listan. |
| 4 | Fallo: validación, red o RPC. | Fallo: validación, red, simulación o escritura. **No se escribió nada.** |

Los errores salen como `error (CÓDIGO): mensaje`, con un código estable: `MANIFEST`,
`DEPLOYMENTS`, `MISMATCH`, `LIST`, `NETWORK`, `CONTRACT`, `INDEX`, `MISSING`, `SOURCE`, `LIMITS`,
`SIMULATION`, `RPC`, `OUTPUT` (salida 4) o `USAGE` (salida 2).

## El manifiesto (`raiz-ttl-manifest/1`)

`ttl-manifest.json`, versionado aquí, declara los cinco contratos de v2. Sus clases salen de
`contracts/key-classes.json`, en el mismo orden y con la misma variante, argumentos, durabilidad y
ciclo de vida; donde el Anexo D del plan difiere, manda `key-classes.json`. La instancia y el
Wasm de cada contrato no se declaran: se enumeran siempre y deben vivir.

```jsonc
{
  "schema": "raiz-ttl-manifest/1",
  "notes": ["…"],                       // opcional: texto libre
  "network": "testnet",
  "networkPassphrase": "Test SDF Network ; September 2015",
  "contracts": {
    "pool": {
      "id": "C…",                       // o "PENDIENTE-DESPLIEGUE-V2"
      "wasmHash": "…64 hex…",           // o "PENDIENTE-DESPLIEGUE-V2"
      "config": { "treasury": "contracts.treasury.id" },  // campo de config() → campo de deployments.json
      "classes": [
        { "variant": "Merchant", "args": ["Address"], "durability": "persistent", "lifecycle": "debe-vivir",
          "enumerate": { "rule": "forEach", "source": { "contract": "pool", "variant": "TerritoryMerchants" } },
          "optional": false, "when": { "field": "status", "in": ["Active"] } }
      ]
    }
  },
  "foreign": { "asset": { "id": "C…", "deployments": "asset.contract", "executable": "stellar-asset", "classes": [ … ] } }
}
```

Cada clase:

- `args`: los tipos de los argumentos de la variante. La CLI sabe codificar `Address`,
  `BytesN<32>`, `u32` y `u64`, los que usan las claves de v2.
- `durability`: `instance` (la clave vive dentro de la entrada de instancia del contrato) o
  `persistent` (una entrada propia).
- `lifecycle`: `debe-vivir` o `puede-archivarse`. Lo que puede archivarse lleva `"enumerate": null`
  y no se toca.
- `optional`: es legítimo que la entrada no exista (p. ej. el censo de un territorio sin
  credenciales). Sin `optional`, una entrada enumerada que falta es un error (`MISSING`).
- `when` (opcional, solo persistentes que deben vivir): la entrada debe vivir solo si el campo
  `field` de su valor (un struct) vale uno de `in`. Compara enums sin datos, símbolos, booleanos,
  enteros y textos. Si no se cumple, la entrada puede archivarse: no se extiende ni cuenta en `check`.

Las reglas de enumeración (`enumerate`):

| Regla | Claves | Ejemplo |
| --- | --- | --- |
| `static` | Una, sin argumentos; o, con `keys`, una por cada juego de argumentos fijos. Un argumento puede ser un texto o `{ "deployments": "campo" }`. | `ProposalCount`; el saldo del Pool en el activo |
| `forEach` | Una por cada elemento de la lista (`Vec`) que guarda cada entrada de la clase `source`. La fuente puede estar en otro contrato y ser a su vez un `forEach` (anidado). | `Merchant(addr)` de cada `TerritoryMerchants(id)` |
| `range` | Una por cada entero de 0 a `counter − 1`; `counter` es una clase `static` persistente que guarda un `u32` o `u64`. Los contadores de v2 empiezan en 0. | `Proposal(n)` con `ProposalCount` |
| `list` | Una por cada elemento del archivo de quien opera (formato abajo). | `Credential(addr)` |

Las clases se resuelven por niveles: primero las que no dependen de otra, después las que
dependen de una ya leída. Las entradas índice (fuentes de `forEach`, contadores de `range`) se
leen de la red; una índice archivada que aún devuelve su valor sigue enumerando a sus hijas y se
reporta archivada.

Campos de `deployments.json` que puede nombrar el manifiesto: `admin`, `operator`,
`asset.contract`, `asset.issuer`, `blendPool` y `contracts.<nombre>.id`.

### Decisiones del manifiesto

- **IDs y hashes, en los dos archivos.** El manifiesto lleva el `id` y el `wasmHash` de cada
  contrato, y `deployments.json` también. Mientras v2 no esté desplegado, el manifiesto lleva el
  relleno visible `PENDIENTE-DESPLIEGUE-V2` y la CLI se niega a correr; tras el despliegue se
  copian. Con valores, la CLI exige que el manifiesto y `deployments.json` coincidan entre sí
  (`MISMATCH`) y con la cadena: el contrato existe, ejecuta ese Wasm y su `config()` devuelve las
  referencias de `deployments.json` (`CONTRACT`).
- **`Proposal(n)` sin `when`.** Debe vivir siempre, también cerrada: así lo dicen
  `key-classes.json` y la decisión del E2 (`contracts/governance/src/lib.rs`, `DataKey::class`), y
  `list_active_proposals` lee todas las propuestas del territorio, de modo que una cerrada
  archivada rompería esa lectura pura. Si algún día se decide lo contrario, basta con añadir a la
  clase `"when": { "field": "status", "in": ["Active", "Passed"] }`: está implementado y probado.
- **Saldos del activo, en `foreign`.** El saldo del Pool y el del adaptador en el contrato del
  activo (SAC) son claves `static` de un contrato que no es de RAÍZ: `Balance(Address)`
  persistente, `optional` (sin saldo no hay entrada). No son clases de RAÍZ. La CLI comprueba que
  el ID es el de `deployments.json` y que el contrato es el de un activo (`stellar-asset`).

## El archivo de una lista (`raiz-ttl-list/1`)

Los elementos de una clase con la regla `list`, que la cadena no guarda en ninguna entrada
índice. Lo entrega quien opera (para las credenciales, el relayer desde su índice de eventos).

```json
{
  "schema": "raiz-ttl-list/1",
  "list": "credentials",
  "contract": "C…",
  "variant": "Credential",
  "ledger": 123456,
  "items": [["G…"], ["G…"]]
}
```

`contract` es el ID del contrato de la clase, `variant` su variante, `items` un elemento por
clave con un valor por argumento (como texto: `Address` en `G…`/`C…`, `BytesN<32>` en
hexadecimal en minúscula, enteros en decimal) y `ledger`, opcional, hasta qué ledger miró quien la
exportó. La CLI exige que cuadre con su clase (contrato, variante, tipos) y que no repita
elementos. La huella del archivo va al plan.

## Qué valida antes de escribir nada

1. El manifiesto tiene la forma del esquema (todos los problemas a la vez, con el campo que
   falla) y ya no lleva relleno.
2. El manifiesto y `deployments.json` (esquema 2) dicen la misma red, los mismos ID y hashes.
3. Las listas cuadran con sus clases.
4. El RPC es de la red del manifiesto.
5. Cada contrato existe y ejecuta el Wasm declarado; el ajeno, el contrato de un activo.
6. `config()` de cada contrato, simulado, devuelve las referencias de `deployments.json`.
7. Cada entrada enumerada existe, o su clase es `optional`; las de instancia, dentro de la
   instancia de su contrato. Las entradas índice y los `when` se pueden leer (`INDEX`).

## El estado de cada entrada

- **viva**: su `liveUntilLedgerSeq` pasa del último ledger; su TTL son los ledgers por encima.
- **archivada**: el TTL venció o la entrada se desalojó (`liveUntilLedgerSeq` ausente, 0 o que no
  pasa del último ledger). Si debe vivir, `check` la lista y `plan` la deja fuera.
- **ausente**: no existe (solo legítimo en una clase `optional`).

El tamaño de una entrada son los bytes del XDR de su `LedgerEntryData`.

## El plan

`--out` recibe, todo o nada (una carpeta temporal junto a la de destino que se renombra al final;
si algo falla, no queda ni la temporal ni las carpetas que se crearon para ella):

- `plan.json` — el plan, en JSON canónico (claves ordenadas, dos espacios, salto final), con
  `planHash` = SHA-256 del plan sin ese campo en JSON compacto con las claves ordenadas. Lleva el
  ledger en que se leyó, la red, las huellas del manifiesto, de `deployments.json` y de cada lista,
  la cuenta que paga y su secuencia, los topes de la red, el objetivo, la validez, cada entrada con
  su acción (`extend`, `covered`, `absent`, `archived`, `outside-when`) y su transacción, las
  archivadas aparte, las transacciones y los totales.
- `instructions.md` — cómo se firma y se envía, y qué quedó fuera.
- `tx-001.xdr`, `tx-002.xdr`, … — una transacción sin firmar por archivo, XDR base64 del sobre.

Determinista: con el mismo estado de la red y los mismos archivos, los mismos bytes. No hay marca
de tiempo: el plan se fecha con su ledger.

**Qué se extiende**: lo que debe vivir, está vivo y tiene un TTL por debajo del objetivo
(`extend`); lo que ya llega al objetivo es `covered`. Lo archivado que debe vivir no se extiende
ni se restaura: se reporta con su clase y su tamaño, el plan sale completo para el resto y la
salida es 3.

**Troceo**: en el orden del plan, una transacción se cierra cuando la entrada siguiente la haría
pasar de un tope de la red, leído de sus entradas `ConfigSetting`:

- entradas de la huella: `txMaxFootprintEntries`, y entradas leídas: `txMaxDiskReadEntries`;
- bytes leídos: `txMaxDiskReadBytes`, sumando el tamaño de todas las entradas (la red no cobra
  lectura de disco a las entradas vivas de Soroban, así que es una cota conservadora);
- tamaño de la transacción firmada: `txMaxSizeBytes`. El sobre crece exactamente el XDR de cada
  clave; se reservan 72 bytes para una firma.

Después se simula cada transacción; si su comisión total no cabe en un u32, se parte en dos
mitades y se simulan otra vez.

**Comisión y validez**: cada transacción lleva `ledgerBounds` con `maxLedger` = ledger del plan
+ 721: vale durante 720 ledgers (unos 60 minutos). Su comisión de recursos sale de simular la
extensión hasta el objetivo **más esos 720 ledgers**, así que, entre cuando entre dentro de su
validez, el alquiler que se cobra no pasa del simulado; la operación extiende hasta el objetivo.
La comisión de inclusión es fija: 100 stroops. Las secuencias van seguidas desde la de la cuenta
que paga: se envían en orden. Un objetivo que, con la validez, pasa de `maxEntryTtl − 1` es un
error de uso.

## Lo que no hace (T2, T3)

- `ttl submit`: firmar y enviar el plan, comprobando antes su `planHash` y que sigue vigente (T2).
- Restaurar entradas archivadas (`RestoreFootprint`): el plan solo las reporta.
- El test de un RPC que cae a mitad del envío y el que comprueba que el manifiesto cubre todas
  las clases de `key-classes.json` (T2). Hoy coinciden: comprobado a mano el 16-dic-2026.
- La completitud por huellas y la corrida contra testnet con los contratos de v2, que aún no
  están desplegados (T3), y la documentación de operación en `docs/ttl.md` (K1).
