# tools/ttl — la CLI de TTL de RAÍZ v2

Mantiene vivas las entradas de los contratos de RAÍZ (plan del SOW 2, 10.2). Lee de un manifiesto
qué entradas deben vivir y cómo se enumeran, las enumera contra la red con `getLedgerEntries` (sin
simular lecturas), las valida y:

- `check` dice qué está por debajo de un umbral (solo lee);
- `plan` escribe un plan de extensión: transacciones `ExtendFootprintTTL` **sin firmar**, con los
  recursos y la comisión de la simulación;
- `submit` comprueba el plan contra sí mismo y contra la red, lo firma tal cual, lo envía y relee;
- `footprints` simula cada función pública de los contratos y comprueba que toda clave suya que
  salga en las huellas esté en lo que la CLI enumera (completitud, segundo nivel);
- `fill` copia al manifiesto los ID y hashes de un despliegue nuevo;
- `report` y `verify` escriben y comprueban, sin red, la evidencia de una corrida en testnet.

`check`, `plan` y `footprints` solo leen y simulan. `submit` es lo único que firma y envía, y solo
los XDR de un plan, con la clave de una variable de entorno. `fill`, `report` y `verify` no usan
la red. Node 24, sin más dependencias que `@stellar/stellar-sdk`.

Hay dos manifiestos, porque hay dos despliegues, y la CLI se corre con uno cada vez:

| Contratos | Manifiesto | Despliegue | Inventario de claves |
| --- | --- | --- | --- |
| Los cinco de v2 | `ttl-manifest.json` | [`deployments.json`](../../deployments.json) | [`contracts/key-classes.json`](../../contracts/key-classes.json) |
| `pocket`, el del pago diferido | `pocket-manifest.json` | [`deployments.pocket.json`](../../deployments.pocket.json) | [`contracts/vectors/pocket/key-classes.json`](../../contracts/vectors/pocket/key-classes.json) |

```bash
cd tools/ttl
npm ci --ignore-scripts
npm run typecheck
npm test
```

## Órdenes

```bash
node src/cli.ts check --manifest ttl-manifest.json --deployments ../../deployments.json \
  --list credentials=credenciales.json --key-classes ../../contracts/key-classes.json \
  [--rpc-url URL] --threshold-days 30

node src/cli.ts plan --manifest ttl-manifest.json --deployments ../../deployments.json \
  --list credentials=credenciales.json --key-classes ../../contracts/key-classes.json \
  [--rpc-url URL] --source G… --target-days 120 [--inclusion-fee 100] --out plan-ttl/

read -rs RAIZ_TTL_SECRET && export RAIZ_TTL_SECRET   # se teclea sin eco: no queda en el historial
node src/cli.ts submit --plan plan-ttl/ --secret-env RAIZ_TTL_SECRET [--rpc-url URL] --out resultado.json
unset RAIZ_TTL_SECRET

node src/cli.ts footprints --manifest ttl-manifest.json --deployments ../../deployments.json \
  --list credentials=credenciales.json --key-classes ../../contracts/key-classes.json \
  [--rpc-url URL] --source G… --out huellas.json

npm run manifest:fill        # = node src/cli.ts fill --manifest ttl-manifest.json --deployments ../../deployments.json

node src/cli.ts report --dir <carpeta>
node src/cli.ts verify --dir ../../evidence/e4/ttl --deployments ../../deployments.json
```

Con `pocket` son las mismas órdenes, sin listas. Por ejemplo:

```bash
node src/cli.ts check --manifest pocket-manifest.json --deployments ../../deployments.pocket.json \
  --key-classes ../../contracts/vectors/pocket/key-classes.json --threshold-days 14
```

| Opción | Qué es |
| --- | --- |
| `--manifest` | El manifiesto de claves, `ttl-manifest.json` o `pocket-manifest.json` (formato abajo). |
| `--deployments` | El archivo de su despliegue: `deployments.json`, esquema `raiz-deployments/2` (plan 4.5), o `deployments.pocket.json`, esquema `raiz-pocket-deployment/1`. |
| `--list NOMBRE=ARCHIVO` | El archivo de cada lista que usa el manifiesto (regla `list`). Una por lista; faltar una es un error de uso. |
| `--key-classes ARCHIVO` | `check`, `plan` y `footprints`, opcional: el inventario de claves de esos contratos (la tabla de arriba). El manifiesto tiene que tener exactamente sus clases (abajo). |
| `--rpc-url` | El RPC. Por defecto `https://soroban-testnet.stellar.org`. Tiene que ser de la red del manifiesto. |
| `--threshold-days N` | `check`: el umbral. Por debajo: TTL menor que N días. Un TTL igual al umbral no está por debajo. |
| `--source G…` | `plan`: la cuenta que paga y firma. Tiene que existir: su secuencia fija la de las transacciones. `footprints`: la cuenta de origen de las simulaciones; tiene que existir y no firma nada. |
| `--target-days N` | `plan`: el objetivo. Se extiende lo que esté por debajo de N días hasta N días. |
| `--inclusion-fee STROOPS` | `plan`: la comisión de inclusión de cada transacción. Por defecto 100; de 100 a 10 000 000 (1 XLM). |
| `--out CARPETA` | `plan`: donde se escribe. Tiene que no existir o estar vacía: un plan no se sobrescribe. |
| `--plan CARPETA` | `submit`: la carpeta que escribió `plan`. No se toca. |
| `--secret-env NOMBRE` | `submit`: la variable de entorno con la clave secreta (`S…`) de la cuenta que paga el plan. Nunca un argumento ni un archivo. |
| `--out ARCHIVO` | `submit`, opcional: también escribe ahí el resultado. Se sobrescribe: el de la última pasada vale por los anteriores. `footprints`, opcional: el informe, entero o nada; el archivo no puede existir. |
| `--dir CARPETA` | `report` y `verify`: la carpeta de la evidencia (abajo), como `--dir` de `tools/evidence` y de `tools/metric`. |
| `--deployments` (`verify`) | Opcional: la evidencia tiene que ser de ese archivo de despliegue (la huella de su contenido es la del plan). |

Los días se pasan a ledgers con el ritmo que publica la red (`ledgerTargetCloseTimeMilliseconds`;
en testnet, 5 s: 17 280 ledgers por día), redondeando hacia arriba.

### Códigos de salida

| Código | `check` | `plan` | `submit` | `footprints` |
| --- | --- | --- | --- | --- |
| 0 | Todo lo que debe vivir está por encima del umbral. | Plan completo escrito. | Todo el plan entró (en esta pasada o en una anterior) y la relectura cuadra. | Toda función comprobada o con su razón, y toda clave de RAÍZ de las huellas en regla. |
| 1 | Algo que debe vivir está por debajo del umbral, o archivado. Lo lista. | — | — | **Hallazgos**: una clave de RAÍZ fuera de lo enumerado sin razón, o una función sin caso. |
| 2 | Argumentos que faltan o mal puestos (también un objetivo que pasa del máximo de la red). | Igual. | Igual; también si la variable de `--secret-env` no está o está vacía. | Igual. |
| 3 | — | Plan escrito, pero hay entradas que deben vivir archivadas: quedan fuera y se listan. | — | Sin hallazgos, pero con funciones sin comprobar (falta estado o su simulación falló). |
| 4 | Fallo: validación, red o RPC. | Fallo: validación, red, simulación o escritura. **No se escribió nada.** | **No entró nada del plan**: paró antes de enviar (plan tocado, clave, red, caducado, secuencia) o lo enviado se rechazó o se perdió. | Fallo: validación, red, un Wasm sin especificación o escritura. **No se escribió nada.** |
| 5 | — | — | **Entró una parte**: algo entró y lo siguiente se rechazó, falló o se perdió, o el RPC cayó con una en vuelo y no se sabe si entró. | — |
| 6 | — | — | **Entró todo, pero la relectura no cuadra** (o no se pudo hacer). | — |

`fill`, `report` y `verify`: 0 bien (`verify`, también sin carpeta de evidencia: lo dice), 2
argumentos mal puestos y 4 fallo, sin escribir nada.

Los errores salen como `error (CÓDIGO): mensaje`, con un código estable: `MANIFEST`,
`DEPLOYMENTS`, `MISMATCH`, `LIST`, `NETWORK`, `CONTRACT`, `INDEX`, `MISSING`, `SOURCE`, `LIMITS`,
`SIMULATION`, `RPC`, `OUTPUT`, `CLASSES`; en `submit`, además, `PLAN`, `SECRET`, `EXPIRED`,
`SEQUENCE`, `SUBMIT` y `REREAD`; en `report` y `verify`, `EVIDENCE` (y `PLAN`); y `USAGE`
(salida 2).

## El manifiesto (`raiz-ttl-manifest/1`)

`ttl-manifest.json`, versionado aquí, declara los cinco contratos de v2, y `pocket-manifest.json`,
`pocket`. Sus clases salen de su inventario, en el mismo orden y con la misma variante, argumentos,
durabilidad y ciclo de vida; donde el Anexo D del plan difiere, manda el inventario. La instancia y el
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
      "config": { "treasury": "contracts.treasury.id" },  // campo de config() → campo del archivo de despliegue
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
- `lifecycle`: `debe-vivir`, `puede-archivarse` o `vive-hasta-su-plazo`. Las dos últimas llevan
  `"enumerate": null` y la CLI no las toca. Lo que puede archivarse se restaura cuando haga falta.
  Lo que vive hasta su plazo lo deja vivo la llamada que lo crea hasta que deja de servir: solo pasa
  en `pocket`, con el registro de un bolsillo y sus llaves.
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

Campos del archivo de despliegue que puede nombrar el manifiesto: `asset.contract`,
`asset.issuer` y `contracts.<nombre>.id`; en el de los cinco contratos, además, `admin`, `operator`
y `blendPool`; y en el de `pocket`, `pool`, el Pool por el que cobra.

### Decisiones del manifiesto

- **IDs y hashes, en los dos archivos.** El manifiesto lleva el `id` y el `wasmHash` de cada
  contrato, y `deployments.json` también. Mientras v2 no esté desplegado, el manifiesto lleva el
  relleno visible `PENDIENTE-DESPLIEGUE-V2` y la CLI se niega a correr; tras el despliegue se
  copian con `npm run manifest:fill` (abajo). Con valores, la CLI exige que el manifiesto y
  `deployments.json` coincidan entre sí (`MISMATCH`) y con la cadena: el contrato existe, ejecuta
  ese Wasm y su `config()` devuelve las referencias de `deployments.json` (`CONTRACT`).
- **`Proposal(n)` sin `when`.** Debe vivir siempre, también cerrada: así lo dicen
  `key-classes.json` y la decisión del E2 (`contracts/governance/src/lib.rs`, `DataKey::class`), y
  `list_active_proposals` lee todas las propuestas del territorio, de modo que una cerrada
  archivada rompería esa lectura pura. Si algún día se decide lo contrario, basta con añadir a la
  clase `"when": { "field": "status", "in": ["Active", "Passed"] }`: está implementado y probado.
- **Saldos del activo, en `foreign`.** El saldo del Pool y el del adaptador en el contrato del
  activo (SAC) son claves `static` de un contrato que no es de RAÍZ: `Balance(Address)`
  persistente, `optional` (sin saldo no hay entrada). No son clases de RAÍZ. La CLI comprueba que
  el ID es el de `deployments.json` y que el contrato es el de un activo (`stellar-asset`).
- **`pocket`, en su propio manifiesto.** Se despliega aparte, con su archivo y su inventario de
  claves, y así una cosa no espera a la otra ni cambia los planes ya archivados. La CLI mantiene su
  instancia, su código y su saldo en el contrato del activo, que es el dinero de todos los
  bolsillos. El registro de un bolsillo y sus llaves no: `open` los deja vivos hasta unos 30 días
  después del último cobro posible, y ningún índice de la cadena los lista.
- **Un umbral de 14 días para `pocket`.** El contrato del activo solo deja un saldo vivo 30 días, y
  los renueva cuando el saldo se mueve o se lee en una transacción y le quedan menos de 29. Con
  `--threshold-days 30`, `check` lo señalaría casi siempre, mientras la CLI no lo haya alargado.
  Con 14 avisa, si la CLI no lo ha alargado antes, cuando nadie abre ni cobra un bolsillo en unas
  dos semanas.

### Tras el despliegue: `fill`

`npm run manifest:fill` (`node src/cli.ts fill --manifest ttl-manifest.json --deployments
../../deployments.json`), y `npm run manifest:fill:pocket` para el de `pocket`, copia al manifiesto
el `id` y el `wasmHash` de cada contrato y el `id` del activo desde el archivo del despliegue, y
cambia solo esos valores: el resto del texto del manifiesto, con su formato y sus finales de línea,
queda igual. Sin red. Se niega si los dos archivos no son de la misma red, si al del despliegue le
falta un contrato del manifiesto o si un contrato ajeno lleva un `wasmHash` de relleno (se copia a
mano). Escribe todo o nada; otra pasada no cambia nada.

`test/fill.test.ts` falla si uno de los dos manifiestos lleva relleno o no coincide con el archivo de
su despliegue, en la raíz del repo: un despliegue nuevo y su manifiesto van en el mismo pull request.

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
   falla) y ya no lleva relleno. Con `--key-classes`, tiene exactamente sus clases (`CLASSES`;
   antes de tocar la red).
2. El manifiesto y el archivo de su despliegue dicen la misma red, los mismos ID y hashes.
3. Las listas cuadran con sus clases.
4. El RPC es de la red del manifiesto.
5. Cada contrato existe y ejecuta el Wasm declarado; el ajeno, el contrato de un activo.
6. `config()` de cada contrato, simulado, devuelve las referencias de ese archivo.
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
La comisión de inclusión es la de `--inclusion-fee`: 100 stroops por defecto, hasta 10 000 000
(1 XLM, tope contra un error de dedo). Se sube al generar el plan, para entrar con la red
congestionada: un XDR firmado no se toca. Las secuencias van seguidas desde la de la cuenta que
paga: se envían en orden. Un objetivo que, con la validez, pasa de `maxEntryTtl − 1` es un
error de uso.

## `submit`

Antes de firmar nada comprueba **el plan entero contra sí mismo**; si algo no cuadra, no firma ni
envía nada (`PLAN`, salida 4):

- `plan.json` es del esquema y su `planHash` es el SHA-256 de su contenido;
- en la carpeta están los `tx-NNN.xdr` del plan y ningún otro `.xdr` (las copias firmadas a mano,
  fuera de ella);
- cada XDR, leído con la red del plan, va sin firmas y tiene el hash, la cuenta, la secuencia
  (la del plan más su número), la comisión (la de inclusión más la de recursos) y los
  `ledgerBounds` que dice `plan.json`; no lleva memo; lleva una sola operación,
  `extendFootprintTtl`, hasta el objetivo del plan y sin cuenta propia; su huella de escritura
  está vacía y la de lectura tiene exactamente las entradas que el plan le asigna. Y, por si
  queda otro campo, el XDR tiene que ser byte a byte el que construye `plan` con esos datos.

**La clave** sale de la variable de entorno de `--secret-env`, nunca de un argumento ni de un
archivo, y tiene que ser de la cuenta que paga el plan (`SECRET`). No aparece en ninguna salida,
error ni archivo: cada línea pasa por un filtro que tapa esa clave y todo lo que tenga forma de
clave secreta (`[secreto oculto]`), también un mensaje del RPC que la repitiera.

**Contra la red**: el RPC es de la red del plan (`NETWORK`). Después mira, por hash y en orden,
qué transacciones del plan ya entraron; para lo que falta exige que el plan valga y que la
secuencia de la cuenta sea la que espera el plan después de las que ya entraron (`SEQUENCE`: otra
transacción de esa cuenta la movió). Si el plan caducó, o le quedan menos de **10 ledgers por
transacción que falta** antes de `maxLedger` (`EXPIRED`), no envía nada. Diez ledgers son unos
50 s: una transacción entra normalmente en el ledger siguiente y el resto cubre reintentos y una
red congestionada; con los 720 ledgers de validez, un plan recién hecho admite 72 transacciones.
El margen evita empezar algo que probablemente quedaría a medias.

**El envío**: en orden, de una en una; firma el XDR comprobado (una firma, nada más) y no envía la
siguiente hasta tener el resultado de la anterior. `PENDING` y `DUPLICATE`: espera. `TRY_AGAIN_LATER`:
reenvía el mismo sobre firmado cada 2 s, hasta 30 veces y mientras el plan valga. `ERROR`: la red
la rechazó; el resultado dice su código (`txBadSeq`, `txInsufficientFee`, `txTooLate`…). Luego
pregunta por ella cada 2 s: `SUCCESS`, entró; `FAILED`, entró y falló (cobra la comisión y no
extiende); `NOT_FOUND`, sigue esperando, y solo la da por perdida cuando el último ledger cerrado
llega a su `maxLedger`. Para en el primer fallo, también si el RPC cae (o deja de avanzar) con
una en vuelo: entonces no se sabe si entró.

**La relectura**: al final lee las entradas que extendió lo que entró y comprueba que cada una
vive al menos hasta el ledger en que entró su transacción más el objetivo. Si una no (por
ejemplo, se archivó entre el plan y el envío: la extensión no alcanza a una archivada), lo dice
(`REREAD`) y no sale con 0.

**El resultado**, en JSON canónico (esquema `raiz-ttl-submit/1`), va por la salida estándar y,
con `--out`, a un archivo, entero o nada (un temporal junto al destino que se renombra encima).
El progreso y los errores van por la de errores. Lleva el `planHash`, la cuenta, el desenlace
(`complete`, `partial`, `reread-mismatch` o `nothing-applied`), el ledger del plan, su `maxLedger`
y el de la relectura; por transacción, su hash, su estado (`applied`, `applied-before`, `failed`,
`failed-before`, `rejected`, `lost`, `unknown` o `not-sent`), el ledger, la comisión cobrada y el
código de la red; y por entrada extendida, su TTL antes (el del plan, en su ledger) y después (en
el de la relectura), hasta dónde tenía que llegar y si llega. Si `submit` para antes de que haya
nada del plan en la red (salida 4 sin nada enviado), no escribe resultado. Si ya envió algo y el
archivo no se puede escribir, lo dice y el resultado queda en la salida.

### Si se corta a mitad

- **Salida 5 con una `unknown`** (el RPC cayó, se cortó la conexión o se mató el proceso): se
  vuelve a correr la misma orden con el mismo plan. Reconoce por su hash lo que ya entró
  (`applied-before`) y sigue con el resto, firmando los mismos XDR: nunca envía otra forma de una
  transacción. Si mientras tanto el plan caducó, para sin enviar nada.
- **Salida 5 o 4 con una `rejected`, `failed` o `lost`**, o `EXPIRED` o `SEQUENCE`: ese plan no
  se puede terminar. Se genera otro con `plan`: lo que ya entró sale como `covered` y el plan
  nuevo lleva solo el resto. Si fue por comisión (`txInsufficientFee`), con más `--inclusion-fee`.
- **Salida 6**: todo entró, pero una entrada no llega al objetivo. Se mira cuál en el resultado;
  si está archivada, hay que restaurarla (fuera de esta CLI) y planificar otra vez.
- Una pasada repetida sobre un plan que ya entró entero no envía nada: relee y sale con 0.

## Completitud de clases (primer nivel)

Los inventarios de claves (esquema `raiz-key-classes/1`) los escriben los contratos: sus clases de
clave, con argumentos, durabilidad y ciclo de vida. Cada manifiesto tiene que tener las del suyo,
ninguna más: lo comprueba `test/classes.test.ts` con los dos versionados, y `check` y `plan`
con `--key-classes`, que hace de una clase que falta, que sobra o que difiere un fallo (`CLASSES`,
salida 4, sin archivos), antes de tocar la red. Las clases de `foreign` no son de RAÍZ y no
cuentan.

El mismo test busca los inventarios que hay en `contracts/` y falla si uno no tiene manifiesto: un
contrato nuevo no se queda fuera sin que se note.

## Completitud por huellas (segundo nivel): `footprints`

El primer nivel ve si al manifiesto le falta una clase; no ve una regla de enumeración mal escrita
(un `forEach` con otra fuente, un `range` con otro contador), que deja fuera claves que existen.
`footprints` simula cada función pública de los contratos del manifiesto contra la red y exige que
toda clave de un contrato de RAÍZ que aparezca en sus huellas esté en lo que la CLI enumera, o tenga
una razón declarada para no estarlo. Valida igual que `check` (con `--key-classes`, también el
primer nivel) y no firma ni envía nada: basta una cuenta de origen que exista (`--source`).

- **La lista de funciones sale de la cadena**: de la especificación (`contractspecv0`) del Wasm que
  ejecuta cada contrato. Una función que la cadena tiene y la CLI no conoce sale sin caso (salida
  1); un caso de una función que la cadena ya no tiene no se usa.
- **Cada función tiene un caso o una razón** (`CASES` en `src/footprints.ts`). Hoy, con razón:
  cada `__constructor` (solo corre al crear el contrato) y `yield_adapter.deposit` (solo corre
  dentro de `pool.deposit_idle_to_vault`, que le transfiere antes el activo; sola, falla siempre,
  y su huella va dentro de la de esa función). En `pocket`, además, `redeem`, `refund` y `status`:
  piden un bolsillo ya abierto, y ningún índice de la cadena los lista. La que crea sus claves es
  `open`, y esa sí se simula. Un caso cuyos argumentos no cuadran con la firma de la cadena cuenta
  como sin caso.
- **Los argumentos salen del estado real**, de lo que la CLI enumera y de sus valores: el
  territorio con más comercios y el primero de su índice; el territorio con más fondo líquido para
  retirar o invertir; el de más porciones para rescatar; un comercio con trustline del activo
  para cobrar (paga el emisor del activo, que no necesita saldo); la primera credencial de la
  lista; la propuesta abierta para votar, la cerrada para contar, la aprobada para ejecutar; la
  primera ejecución, el primer premio, el último canje sin reclamar y el artesano de su premio.
  En `pocket`, `open` lleva una llave con un tope de 1 USDC (separa 1,02, con su aporte); lo paga
  también el emisor, y sus plazos salen del último ledger.
  Las direcciones y los bytes nuevos (un comercio o un territorio por registrar) se derivan de una
  etiqueta fija: son los mismos en cada corrida.
- **Sin el estado que pide una función** (ninguna propuesta, una lista de credenciales vacía), el
  caso pone un valor de relleno, se simula igual y la función queda **sin comprobar**, con lo que
  falta y el error de la simulación. Una simulación que falla con estado real (una propuesta que
  aún no se puede ejecutar, un residente que ya votó) también la deja sin comprobar, con su error.
  Ninguna de las dos cuenta como comprobada: sin hallazgos, la salida es 3.

**Cómo se clasifica cada clave** de una huella comprobada:

| Clase | Qué es | ¿Hallazgo? |
| --- | --- | --- |
| `enumerated` | Está en lo que la CLI enumera (también una `optional` ausente, o un saldo del activo que enumera). | No |
| `new` | No existe, la llamada la escribe y es de una clase que se enumera, y la misma llamada escribe el índice del que la CLI la sacará: el contador de su `range` o una entrada de la fuente de su `forEach`; las de una `list` las trae la lista. | No |
| `may-archive` | De una clase con `enumerate: null` (`Vote`, `Points` y `Redemption`; en `pocket`, `Pocket` y `Key`), con su variante, sus argumentos y sus tipos. | No |
| `absent` | De una clase del manifiesto, no existe y la llamada solo la lee. | No |
| `auth` | El nonce de una autorización (`LedgerKeyNonce`), bajo la cuenta o el contrato que firma. | No |
| `foreign` | De otro contrato (el activo, Blend) o su código. | No |
| `account` | Una cuenta o una trustline. | No |
| `not-enumerated` | De un contrato de RAÍZ, existe y la CLI no la enumera. | **Sí** |
| `new-without-index` | La llamada la crea y no escribe el índice del que la CLI la sacaría (o es de una clase `static`). | **Sí** |
| `unknown` | De un contrato de RAÍZ y de ninguna clase persistente del manifiesto, temporal, o su instancia sin enumerar. | **Sí** |

### Las tres decisiones

1. **Claves que la llamada crearía.** No pueden estar enumeradas porque aún no existen. Valen si
   la misma llamada escribe el índice del que la CLI las sacará cuando existan (`new`); si no, son
   un hallazgo (`new-without-index`): esa clave nacería y la CLI no la encontraría nunca. Una que
   no existe y la llamada solo lee no tiene nada que mantener (`absent`).
2. **Clases con `enumerate: null`** (`Vote`, `Points` y `Redemption`, que pueden archivarse, y en
   `pocket`, `Pocket` y `Key`, que su contrato deja vivas hasta su plazo): la CLI no las mantiene a
   propósito, así que valen sin estar enumeradas (`may-archive`), existan o no, siempre que la clave
   sea de la clase.
3. **Entradas de otros contratos y de cuentas**: no son de RAÍZ. Se listan en el informe y no
   cuentan (`foreign`, `account`), salvo las que la CLI sí enumera, como los saldos del Pool y del
   adaptador en el activo, que salen como `enumerated`. Los nonce de autorización (`auth`) los crea
   cada firma y caducan solos; al simular sola una función que solo puede llamar otro contrato
   (`withdraw_to`, `accrue_points`, `mark_executed`…), la simulación graba la firma de ese
   contrato y su nonce va bajo un contrato de RAÍZ: tampoco cuenta.

**El informe** (`--out`, JSON canónico, esquema `raiz-ttl-footprints/1`) lleva la red, el ledger,
la cuenta de origen, las huellas de las entradas (las mismas que las del plan), el desenlace
(`complete`, `findings` o `incomplete`), los totales, y por función su estado (`checked`,
`declared`, `no-case` o `unchecked`), su razón o su error, sus argumentos y cada clave de su huella
con su acceso, si existía y su clase; y los hallazgos aparte. La salida estándar lleva un resumen
y una línea por función; la de errores, los hallazgos, las funciones sin caso y las sin comprobar.
Un hallazgo no se arregla tocando el manifiesto a ciegas: dice la función y la clave, y el cambio
del manifiesto se decide aparte.

## La evidencia de testnet: `ttl-testnet.yml`, `report` y `verify`

`.github/workflows/ttl-testnet.yml` corre solo a mano (Actions → ttl-testnet → Run workflow, con
`target_days` y `threshold_days`), sin secretos ni environment: crea una cuenta desechable en el
job (su clave vive en una variable del job, enmascarada, y no sale en ningún log ni artefacto), la
fondea con Friendbot y corre `check` → `footprints` → `plan` → `submit` → `check` contra el
despliegue de `deployments.json`. Con hallazgos en `footprints` para ahí y no planifica.

**Sin lista de credenciales.** El job usa una lista vacía, a propósito: la lista sale del índice
del relayer (`raiz-relayer audit ttl-list`), que no se sirve en público, y no se sube al repo ni
llega por un input (son públicos). Así, el job no extiende ni comprueba las credenciales, y las
funciones de Governance que necesitan un residente quedan sin comprobar en `footprints`. Las
credenciales las mantiene quien opera, en su máquina, con la lista recién sacada y estas mismas
órdenes.

Deja como artefacto lo que se archiva, con un pull request, en `evidence/e4/ttl/`:

- `plan/` — la carpeta que escribió `plan`;
- `submit.json` — el resultado de `submit`, con el hash, el ledger y la comisión cobrada de cada
  transacción y el TTL antes y después de cada entrada;
- `footprints.json` — el informe de `footprints`;
- `REPORT.md` — un resumen corto que escribe `report` desde los tres: el plan, la tabla de
  transacciones (hash, estado, ledger, comisión máxima y cobrada, código de la red), el TTL más
  bajo antes y después de cada clase y lo que quedó sin comprobar en las huellas.

`verify --dir CARPETA [--deployments D]` lo comprueba todo **sin red**: el plan cuadra
consigo mismo (lo mismo que `submit` antes de firmar), `submit.json` es de ese plan (su
`planHash`, sus transacciones, sus entradas y un desenlace coherente con ellas), `footprints.json`
tiene las mismas entradas que el plan (manifiesto, `deployments.json` y listas) y cuadra consigo
mismo, y `REPORT.md` es el que sale de los tres; con `--deployments`, el plan se hizo con ese
archivo. La carpeta lleva esos cuatro y nada más. Sin carpeta, lo dice y sale con 0, como el
`verify` de `tools/evidence` y de `tools/metric`. El job `ttl` de `ttl.yml` lo corre en cada pull
request sobre `evidence/e4/ttl/` contra el `deployments.json` de la raíz.

## Lo que no hace

- Restaurar entradas archivadas (`RestoreFootprint`): `plan` solo las reporta y `submit` no
  restaura.
- Mantener las credenciales desde el workflow de testnet (ver arriba).
- La documentación de operación en `docs/ttl.md` (K1).
