# Pago diferido v1: bolsillo, sobre y recibo

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Con el pago diferido, una persona sin señal paga a un comercio sin señal. Antes, con señal, deja fondos bloqueados en un contrato. Al comprar, su teléfono firma una promesa de pago que el comercio lee en un código QR y comprueba sin red. Cuando alguno de los dos, o cualquier otra persona, tiene señal, lleva la promesa al contrato, y el contrato paga al comercio.

Este documento fija los formatos, byte a byte, y las reglas: qué se firma, qué hace el contrato `pocket` y qué comprueba el comercio. Los vectores de prueba están en [`contracts/vectors/pocket/envelope-v1.json`](../../contracts/vectors/pocket/envelope-v1.json) y los genera [`tools/pocket-vectors`](../../tools/pocket-vectors).

**Estado:** versión 1. El contrato está desplegado en testnet: su dirección está en [`deployments.pocket.json`](../../deployments.pocket.json), y lo que se probó con él en la red, en [su informe](../../evidence/s3/d1/REPORT.md). La pasarela funciona desde la versión 0.6.0 del relayer. La app separa el dinero, paga y cobra sin señal desde la 0.6.0-beta.1, probada [entre un teléfono y una tableta](../../evidence/s3/d3/device/README.md).

El recorrido completo:

1. **Abrir, con señal.** La app genera las llaves y quien paga autoriza [`open`](#51-open), que bloquea los fondos.
2. **Pedir los recibos, con señal.** El operador comprueba cómo se crearon las llaves y firma un [recibo](#7-el-recibo) por cada una.
3. **Pagar, sin señal.** La app firma un [sobre](#4-el-sobre) con la siguiente llave y muestra el [QR](#8-el-contenedor-del-qr).
4. **Aceptar, sin señal.** El comercio lo escanea y lo [comprueba](#9-lo-que-comprueba-el-comercio-sin-señal).
5. **Cobrar, con señal.** Cualquiera lleva el sobre a [`redeem`](#52-redeem) antes de que venza.
6. **Reembolsar, con señal.** Después del plazo, cualquiera llama a [`refund`](#53-refund), y lo que quede vuelve a quien abrió el bolsillo.

Contenido:

- [1. Términos](#1-términos)
- [2. Convenciones](#2-convenciones)
- [3. El bolsillo](#3-el-bolsillo)
- [4. El sobre](#4-el-sobre)
- [5. El contrato](#5-el-contrato)
- [6. La atestación de las llaves](#6-la-atestación-de-las-llaves)
- [7. El recibo](#7-el-recibo)
- [8. El contenedor del QR](#8-el-contenedor-del-qr)
- [9. Lo que comprueba el comercio sin señal](#9-lo-que-comprueba-el-comercio-sin-señal)
- [10. Lo que no garantiza](#10-lo-que-no-garantiza)
- [11. Vectores](#11-vectores)
- [12. Versiones](#12-versiones)

## 1. Términos

| Término | Qué es |
|---|---|
| Bolsillo | Los fondos que quien paga bloquea en el contrato, con sus llaves públicas, un tope por sobre y dos plazos. Lo identifica `pocket_id` |
| Llave | Un par P-256 del bolsillo, con un índice `k` desde 0. La parte privada no sale del Keystore del teléfono. Firma un solo sobre |
| Sobre | La promesa firmada: "la llave `k` de este bolsillo paga este monto a este comercio, con o sin aporte". Es de un solo uso |
| Aporte | El 2 % que va al fondo del territorio del comercio si quien paga lo deja encendido. Se suma al monto: el comercio recibe el monto entero |
| Recibo | Lo que el operador de RAÍZ firma sobre una llave del bolsillo, con señal y después de comprobar su atestación. Con él, un comercio comprueba el sobre sin señal |
| Contenedor | El sobre y su recibo juntos, en el texto que lleva el QR |
| Cobrar | Llamar a `redeem` con el sobre. Puede hacerlo cualquier cuenta, y el dinero solo va al comercio que dice el sobre |
| Pasarela | Un servicio que cobra sobres por otros. Es opcional y no hay que confiar en ella |

**Un sobre es una promesa firmada, no dinero.** El comercio tiene el dinero cuando la transacción de `redeem` queda confirmada en un ledger.

## 2. Convenciones

- `‖` une bytes. Los enteros van en big-endian y con ancho fijo: `u32` son 4 bytes, `i64` son 8 e `i128` son 16.
- Los dominios son textos ASCII, sin byte final.
- Los montos van en la unidad mínima del activo. El USDC tiene 7 decimales: 1 USDC son 10 000 000.
- `network_id` es el SHA-256 de la frase de la red en UTF-8. Un mensaje que lo lleva queda ligado a esa frase. El de testnet es `cee0302d59844d32bdca915c8203dd44b33fbb7edc19051ea37abedf28ecd472`.
- `address(x)` es el XDR de `ScVal::Address`, lo mismo que da `to_xdr` en el contrato. Solo hay dos formas válidas. Las demás direcciones de Stellar, como las multiplexadas (`M…`), se rechazan.

| Dirección | Bytes | Contenido, en hexadecimal |
|---|---|---|
| Cuenta (`G…`) | 44 | `000000120000000000000000` ‖ la clave pública (32 bytes) |
| Contrato (`C…`) | 40 | `0000001200000001` ‖ el identificador del contrato (32 bytes) |

- `pocket_ref` son los 104 bytes que dicen de qué bolsillo se habla. Los comparten el sobre, el recibo y el reto de la atestación:

```text
pocket_ref = network_id (32) ‖ address(contrato pocket) (40) ‖ pocket_id (32)
```

## 3. El bolsillo

Quien paga abre el bolsillo con señal. Todo esto queda fijo al abrirlo y no cambia después:

| Dato | Qué es | Límites |
|---|---|---|
| `pocket_id` | 32 bytes aleatorios. La app los elige antes de generar las llaves | No se reutiliza nunca |
| `public_keys` | Las llaves públicas, en el orden de su índice | De 1 a 16 |
| `cap` | El monto máximo de cada sobre, sin contar el aporte | Mayor que cero |
| `valid_until` | El último ledger en el que un comercio debe aceptar un sobre | De 1 a 120 960 ledgers después del actual |
| `redeem_until` | El último ledger en el que el contrato paga un sobre | De 1 a 120 960 ledgers después de `valid_until` |
| `attestation_hash` | El SHA-256 del [paquete de atestación](#6-la-atestación-de-las-llaves) | 32 bytes. El contrato no lo interpreta |
| Activo | El del Pool | No se elige |

Para que cualquier sobre se pueda pagar entero, el contrato bloquea el tope y su aporte máximo por cada llave:

```text
aporte(monto)  = piso(monto × 200 / 10 000)
bloqueado      = N × (cap + aporte(cap))
```

El activo, el tope y los plazos no van en el mensaje del sobre: están fijos en el bolsillo, y el sobre queda ligado a ellos por `pocket_id`.

**Cada plazo lo hace cumplir una parte distinta.** `valid_until` es una regla del comercio, que la aplica con su [estimación del ledger actual](#92-qué-ledger-es-ahora). El contrato no puede aplicarla porque no sabe cuándo se firmó un sobre. `redeem_until` es el único plazo que hace cumplir el contrato. El tiempo entre los dos es el margen que tiene el comercio para volver a tener señal y cobrar.

**El contrato admite márgenes de un solo ledger; el comercio, no.** Con un margen así, quien paga podría comprar sin señal y recuperar los fondos antes de que nadie pueda cobrar. Por eso el comercio [rechaza](#91-comprobaciones) un sobre si entre los dos plazos hay menos de 34 560 ledgers, unas 48 horas.

A 5 segundos por ledger, que es el objetivo actual de la red, 120 960 ledgers son 7 días. La app usa valores menores: de 1 a 5 sobres, un tope de 26 USDC, 17 280 ledgers (24 horas) para pagar y 34 560 más (48 horas) para cobrar.

## 4. El sobre

### 4.1 Mensaje

| Campo | Bytes | Contenido |
|---|---|---|
| Dominio | 23 | `RAIZ/POCKET/ENVELOPE/v1` |
| `pocket_ref` | 104 | Red, contrato y bolsillo |
| Índice de la llave | 4 | `u32` |
| Comercio | 44 o 40 | `address(comercio)` |
| Monto | 16 | `i128`. Mayor que cero y no mayor que `cap` |
| Aporte | 1 | `00` apagado, `01` encendido |

Son 192 bytes si el comercio es una cuenta y 188 si es un contrato. El **digest** es el SHA-256 del mensaje, y es el identificador del sobre: es lo que guarda el contrato al pagarlo.

El contrato rearma el mensaje con sus propios datos y los argumentos de `redeem`. Nadie le pasa bytes ya hechos.

### 4.2 Clave y firma

La firma es ECDSA sobre la curva P-256 (secp256r1), con el digest como resumen del mensaje. El contrato la verifica con la función `secp256r1_verify` de la red ([CAP-0051](https://github.com/stellar/stellar-protocol/blob/master/core/cap-0051.md)), que recibe:

- la clave pública sin comprimir, 65 bytes: `04` ‖ x ‖ y;
- el digest, 32 bytes;
- la firma, 64 bytes: r ‖ s, 32 bytes cada uno.

La red pide además que s esté en la mitad baja: s ≤ piso(n / 2), con n el orden de la curva. No lo dice el CAP; lo exige la implementación, [`soroban-env-host`](https://github.com/stellar/rs-soroban-env/blob/v30.0.1/soroban-env-host/src/crypto/mod.rs). Si r ‖ s es una firma válida, r ‖ (n − s) también lo es, y así solo se admite una de las dos.

En Android:

- El algoritmo es `SHA256withECDSA` y recibe **el mensaje**, no el digest: el Keystore calcula el SHA-256. Pasarle el digest lo aplicaría dos veces.
- La clave pública son los últimos 65 bytes de su `SubjectPublicKeyInfo`, que en P-256 mide 91.
- La llave se crea con `setMaxUsageCount(1)`, que existe desde Android 12.

### 4.3 De DER a r ‖ s

El Keystore da la firma en DER y con s en cualquiera de las dos mitades. La app la convierte antes de guardarla:

1. Leer la secuencia DER con sus dos enteros, r y s.
2. Rellenar cada uno con ceros a la izquierda hasta 32 bytes.
3. Si s > piso(n / 2), usar n − s.

La lectura es estricta. Se rechaza todo lo que no sea una secuencia (`30`) con largo de un solo byte, exactamente dos enteros (`02`) y nada más. Cada entero tiene que ser mayor que cero, menor que n y estar en su forma más corta: un `00` delante solo si el byte siguiente es `80` o mayor.

## 5. El contrato

`pocket` guarda los fondos de todos los bolsillos y no confía en ningún servidor. Paga a través del Pool de RAÍZ v2, con `pay_merchant` y el propio contrato `pocket` como pagador. Así se aplican sin cambios la comprobación del comercio, el cálculo del aporte y el evento de pago de v2.

```rust
fn __constructor(admin: Address, pool: Address)
fn open(payer: Address, pocket_id: BytesN<32>, public_keys: Vec<BytesN<65>>, cap: i128,
        valid_until: u32, redeem_until: u32, attestation_hash: BytesN<32>) -> Result<i128, Error>
fn redeem(pocket_id: BytesN<32>, key_index: u32, merchant: Address, amount: i128,
          contribute: bool, signature: BytesN<64>) -> Result<i128, Error>
fn refund(pocket_id: BytesN<32>) -> Result<i128, Error>
fn status(pocket_id: BytesN<32>) -> Result<PocketStatus, Error>
fn config() -> PocketConfig
fn version() -> u32
fn upgrade(new_wasm_hash: BytesN<32>)
```

El constructor guarda el admin y el Pool, y lee del Pool el activo. Ninguna función los cambia después. `config` devuelve `admin`, `pool`, `asset` y `contribution_bps`, que es siempre 200, y `version` devuelve 1: las dos las lee cualquiera. `upgrade` cambia el código del contrato y solo la puede llamar el admin.

Cada función comprueba en el orden en que aparece aquí y devuelve el error de lo primero que falla. Si algo falla, la transacción entera se deshace: nadie cobra y la llave sigue sin usar.

### 5.1 `open`

Exige la firma de `payer`. Devuelve lo bloqueado.

1. `pocket_id` no se ha usado nunca (602).
2. Hay de 1 a 16 llaves (603).
3. `cap` es mayor que cero, y ni el aporte máximo ni el total bloqueado desbordan un `i128` (604).
4. Los dos plazos están dentro de [sus límites](#3-el-bolsillo) (605).
5. La red permite guardar el bolsillo [todo el tiempo que hace falta](#57-cuánto-vive-lo-guardado) (606).

Después guarda el bolsillo, pasa los fondos de `payer` al contrato y emite `pocket_opened`.

### 5.2 `redeem`

La llama cualquier cuenta, que paga la comisión de la red. Devuelve el aporte.

1. El bolsillo existe (601).
2. El ledger actual no pasa de `redeem_until` (610).
3. El monto es mayor que cero (604) y no pasa de `cap` (609).
4. La llave existe (607) y no se ha usado (608).
5. La llave firmó el mensaje que el contrato rearma. **Si la firma no es válida, la red aborta la llamada y no hay un código 6xx.** Por eso la app y la pasarela la verifican antes de enviar nada.

Después marca la llave como usada, con el digest del sobre, y descuenta el pago de lo que queda en el bolsillo. Autoriza, con `authorize_as_current_contract`, las dos transferencias que tiene que hacer el Pool y ninguna más: el monto al comercio y, si no es cero, el aporte al fondo. Y llama a `pay_merchant`, que comprueba que el comercio esté verificado y las hace desde `pocket`. Al final emite `pocket_redeemed`.

Si el Pool no hace justo eso, el pago se deshace:

- Si lo rechaza, el error que se ve es el suyo: 104 si el comercio no está verificado.
- Si intenta mover otra cantidad, la red aborta la llamada, sin código 6xx, porque nadie la autorizó.
- Si mueve menos, `pocket` falla con 613. Lo mira en su propio saldo, antes y después de la llamada, y no en lo que devuelve el Pool. Por eso tampoco se cobra un sobre a nombre del propio contrato `pocket`: pagarse a sí mismo no mueve nada.

### 5.3 `refund`

La llama cualquier cuenta. Devuelve lo reembolsado.

1. El bolsillo existe (601).
2. El ledger actual es mayor que `redeem_until` (611).
3. El bolsillo no se ha reembolsado (612).

Pasa todo lo que queda a quien abrió el bolsillo, y a nadie más. Si no queda nada, solo lo cierra. Emite `pocket_refunded`.

### 5.4 `status`

Solo lee. Da el estado final de un sobre sin depender del historial de transacciones que guarde un RPC. Falla con 601 si el bolsillo no existe.

| Campo | Tipo | Contenido |
|---|---|---|
| `state` | `PocketState` | `Open` o `Refunded` |
| `asset` | `Address` | El activo bloqueado |
| `cap` | `i128` | El tope por sobre |
| `remaining` | `i128` | Lo que queda bloqueado |
| `valid_until`, `redeem_until` | `u32` | Los dos plazos |
| `attestation_hash` | `BytesN<32>` | El del paquete de atestación |
| `keys` | `Vec<KeyStatus>` | Por cada índice, `public_key` y `state` |

El estado de una llave es `Unused`, `Redeemed(digest)` o `Refunded`. `Refunded` quiere decir que no se usó y que el bolsillo ya se reembolsó. Un bolsillo vencido sigue `Open` hasta que alguien pide el reembolso: para saber si aún se puede cobrar hay que mirar también `redeem_until`.

Un comercio con otro sobre de la misma llave compara digests: si el de `Redeemed` no es el suyo, cobró otro. Si es el suyo, prueba **un** pago: cuando varios teléfonos del comercio guardaron el mismo sobre, se cuenta una vez.

### 5.5 Errores

| Código | Nombre | Cuándo |
|---|---|---|
| 601 | `PocketNotFound` | No hay un bolsillo con ese identificador |
| 602 | `PocketExists` | El identificador ya se usó, aunque el bolsillo se haya reembolsado |
| 603 | `InvalidKeyCount` | No hay llaves o hay más de 16 |
| 604 | `InvalidAmount` | Un monto o un tope que no es mayor que cero, o que desborda |
| 605 | `InvalidWindow` | Un plazo fuera de sus límites |
| 606 | `BeyondMaxTtl` | La red no permite guardar el bolsillo tanto tiempo |
| 607 | `KeyNotFound` | El bolsillo no tiene una llave con ese índice |
| 608 | `KeyUsed` | La llave ya pagó un sobre |
| 609 | `AmountOverCap` | El monto pasa del tope |
| 610 | `RedeemExpired` | Ya pasó `redeem_until` |
| 611 | `RefundTooEarly` | Aún no ha pasado `redeem_until` |
| 612 | `AlreadyRefunded` | El bolsillo ya se reembolsó |
| 613 | `PaymentMismatch` | El Pool no movió justo el monto y su aporte |

### 5.6 Eventos

Ninguno lleva la dirección de quien paga.

| Evento | Temas | Datos |
|---|---|---|
| `pocket_opened` | `pocket_id` | `asset`, `cap`, `keys` (cuántas), `locked`, `valid_until`, `redeem_until` |
| `pocket_redeemed` | `pocket_id`, `merchant` | `key_index`, `amount`, `contribution`, `digest` |
| `pocket_refunded` | `pocket_id` | `amount` |
| `upgraded` | — | `wasm_hash` |

En un cobro, el Pool emite también su evento de pago de v2, sin cambios.

### 5.7 Cuánto vive lo guardado

Todo lo que guarda `pocket` y hace falta para cobrar o reembolsar vive como mínimo hasta `redeem_until` + 518 400 ledgers, unos 30 días después del último cobro posible: el registro del bolsillo, cada una de sus llaves, la instancia del contrato y su código. `open` alarga su plazo de vida (TTL) hasta ahí, y falla con 606 si la red no lo permite. `redeem` comprueba otra vez el registro, la llave que usa, la instancia y el código, y alarga lo que se haya quedado corto. `upgrade` deja el código nuevo en el plazo máximo de la red.

El saldo de `pocket` en el contrato del activo y lo que guardan el Pool y Rewards tienen sus propios plazos, que pueden acabar antes. Si algo de eso se archiva no se pierde: lo restaura la transacción que lo necesita, si lo declara. Por eso cada cobro y cada reembolso se simulan justo antes de enviarlos.

Pasado ese margen, los registros se pueden archivar. No se pierden: archivado, un bolsillo se puede restaurar, y sus fondos se pueden reembolsar igual.

**Un identificador archivado sigue contando como usado.** El registro del bolsillo no se borra nunca, tampoco tras el reembolso. Y desde el Protocolo 23 una transacción no puede tratar una entrada archivada como si no existiera ([CAP-0066](https://github.com/stellar/stellar-protocol/blob/master/core/cap-0066.md)):

- Si la transacción de `open` declara la entrada archivada en `archivedSorobanEntries`, la red la restaura antes de ejecutar el contrato, dentro de la misma transacción. El contrato la encuentra y responde 602. La simulación del RPC rellena esa lista.
- Si no la declara, la transacción falla con `INVOKE_HOST_FUNCTION_ENTRY_ARCHIVED` y el contrato no llega a ejecutarse.

Esto queda especificado, pero no demostrado en testnet: ningún registro de `pocket` se archiva antes de unos 30 días tras su último plazo.

## 6. La atestación de las llaves

La atestación es una cadena de certificados con la que el teléfono dice cómo se creó una llave y qué límites tiene. La comprueba el operador antes de firmar un recibo. El contrato no la lee.

**Reto.** Va dentro del certificado de cada llave y liga la llave a la red, al contrato y al bolsillo. Es el mismo para todas las llaves de un bolsillo:

```text
reto = SHA-256( RAIZ/POCKET/ATTEST/v1 (21) ‖ pocket_ref (104) )
```

**Paquete.** Son las cadenas de todas las llaves, en el orden de sus índices. Cada cadena empieza por el certificado de la llave, como la da Android, y cada certificado va en DER:

```text
paquete = RAIZ/POCKET/BUNDLE/v1 (21) ‖ número de llaves (u32) ‖ cadena de la llave 0 ‖ cadena de la llave 1 ‖ …
cadena  = número de certificados (u32) ‖ por cada uno: largo (u32) ‖ certificado
```

`attestation_hash` es el SHA-256 del paquete. Así el operador sabe que las cadenas que recibe son las que había al abrir el bolsillo.

**Comprobaciones.** El operador comprueba todo esto, sea cual sea el nivel. Si algo falla, falta o es ambiguo, no firma ningún recibo:

1. El SHA-256 del paquete es el `attestation_hash` del bolsillo, y hay una cadena por llave.
2. La clave pública del primer certificado de la cadena `k` es `public_keys[k]`. Sin esto, la cadena auténtica de otra llave daría por buena una clave hecha por software.
3. El reto de cada llave es el de este bolsillo.
4. Cada cadena llega a una de las raíces de Google que el verificador trae fijadas, y ninguno de sus certificados está revocado. La lista de revocación se descarga en cada comprobación.
5. Cada cadena tiene una de las dos formas que da Android: cuatro certificados si la llave con la que atestigua el teléfono es de fábrica, y cinco si el teléfono la renueva por internet. La extensión de la atestación está una sola vez, en el certificado de la llave del bolsillo. Sin esto, esa llave podría firmar un certificado falso y colgarlo de su propia cadena, que es auténtica.
6. Ninguno de sus certificados ha vencido. La excepción son las cadenas de fábrica que acaban en la raíz RSA de Google: Google [pide seguir aceptándolas](https://developer.android.com/privacy-and-security/security-key-attestation#expired_factory_keys) después de su fecha, y el resultado lo avisa. Cubre toda la cadena, también el certificado de la llave del bolsillo, que suele llevar la misma fecha que el de la llave que la atestigua. Las que el teléfono renueva por internet sí caducan.
7. La llave y su atestación son del mismo hardware seguro, el TEE o StrongBox, y la llave nació dentro. De una llave importada pudo quedar una copia fuera.
8. La llave es P-256 y solo sirve para firmar.
9. El hardware dice que el arranque del teléfono está verificado y su cargador (*bootloader*), bloqueado. Si no, el sistema puede escribir lo que quiera en `softwareEnforced`, también qué app creó la llave.
10. La app que creó la llave es la de RAÍZ, por su nombre de paquete y la huella de su firma.
11. El límite de un solo uso (`usageCountLimit` = 1) está en una de las dos listas de propiedades de la llave, `hardwareEnforced` o `softwareEnforced`, y no en las dos. De ahí sale el [nivel](#7-el-recibo).

## 7. El recibo

El operador lee el bolsillo con `status`, [comprueba la atestación](#6-la-atestación-de-las-llaves) y firma un recibo por llave. El recibo dice qué había en la cadena en un ledger concreto y qué nivel dio la atestación:

| Nivel | Qué quiere decir | Cuándo |
|---|---|---|
| A | El hardware del teléfono impone que la llave firme una sola vez | El límite está en `hardwareEnforced` |
| B | Hay que fiarse del sistema operativo | El límite está en `softwareEnforced` |

En los dos, la llave y su atestación son del hardware seguro. Lo que cambia es quién impone el límite.

| Campo | Bytes | Contenido |
|---|---|---|
| Dominio | 22 | `RAIZ/POCKET/RECEIPT/v1` |
| `pocket_ref` | 104 | Red, contrato y bolsillo |
| Activo | 40 | `address(activo)` |
| Índice de la llave | 4 | `u32` |
| Clave pública | 65 | Sin comprimir |
| Tope | 16 | `i128` |
| `valid_until` | 4 | `u32` |
| `redeem_until` | 4 | `u32` |
| Nivel | 1 | `01` es A, `02` es B |
| Ledger observado | 4 | `u32`. En el que el operador leyó el bolsillo |

Son 264 bytes. El operador los firma con Ed25519 ([RFC 8032](https://www.rfc-editor.org/rfc/rfc8032)) tal cual, sin pasarlos antes por un hash. Usa una clave propia, distinta de la que firma transacciones, y la app trae la parte pública fijada en cada versión. El identificador de esa clave (`key_id`) son los últimos 4 bytes de la clave pública, la misma pista que usa Stellar en sus firmas.

Un recibo no caduca: lo que dice de la llave, el tope y los plazos no puede cambiar en el bolsillo. Tampoco confirma ningún pago, ni dice si la llave ya se usó. Cada despliegue de `pocket` usa otro identificador de contrato, también después de un reinicio de testnet, y con él dejan de valer los recibos anteriores.

## 8. El contenedor del QR

El texto del QR es el prefijo `raiz:sobre:2:` seguido de 324 bytes en base64url ([RFC 4648](https://www.rfc-editor.org/rfc/rfc4648), sección 5), sin relleno:

| Posición | Bytes | Campo |
|---|---|---|
| 0 | 32 | Identificador del contrato `pocket` |
| 32 | 32 | `pocket_id` |
| 64 | 1 | Índice de la llave, de 0 a 15 |
| 65 | 1 | Tipo de comercio: `00` cuenta, `01` contrato |
| 66 | 32 | Clave o identificador del comercio |
| 98 | 8 | Monto, `i64` mayor que cero |
| 106 | 1 | Aporte: `00` apagado, `01` encendido |
| 107 | 64 | Firma del sobre, r ‖ s |
| 171 | 64 | Clave pública de la llave, x ‖ y, sin el `04` |
| 235 | 8 | Tope, `i64` mayor que cero |
| 243 | 4 | `valid_until` |
| 247 | 4 | `redeem_until` |
| 251 | 1 | Nivel: `01` es A, `02` es B |
| 252 | 4 | Ledger observado |
| 256 | 4 | `key_id` del operador |
| 260 | 64 | Firma del recibo |

Son siempre 445 caracteres, que caben en un QR de versión 16 con corrección M. No hay más de un texto para el mismo contenedor. Con uno guardado en un archivo, `node src/cli.ts read <archivo>`, en `tools/pocket-vectors`, comprueba sus dos firmas sin red y dice qué lleva. Solo lee los del contrato de `deployments.pocket.json`: los de otro, como los de los vectores, los rechaza con `contract`.

**El contenedor no lleva los mensajes firmados, y quien lo lee tiene que rearmarlos con los campos.** Si llevara los bytes ya hechos, alguien podría dar por buena la firma de unos bytes y mostrar otros datos. Por lo mismo faltan dos campos: la red va implícita en el identificador del contrato, que depende de ella, y el activo lo pone la app.

El monto y el tope van en 8 bytes y no en 16. Un bolsillo con un tope mayor que 2⁶³ − 1 es válido para el contrato, pero sus sobres no caben en un QR.

## 9. Lo que comprueba el comercio sin señal

### 9.1 Comprobaciones

La app del comercio trae la red, el contrato `pocket`, el activo y las claves del operador. Comprueba en este orden y se queda con el primer motivo que falle:

| # | Motivo | Se rechaza si |
|---|---|---|
| 1 | `format` | No es el prefijo seguido de exactamente 432 caracteres de base64url |
| 2 | `field` | Algún campo tiene un valor que la [tabla](#8-el-contenedor-del-qr) no admite |
| 3 | `contract` | El contrato no es el que trae la app |
| 4 | `merchant` | El comercio no es este. Cuentan el tipo y los 32 bytes |
| 5 | `operator_key` | Ninguna de las claves del operador tiene ese `key_id` |
| 6 | `receipt` | La firma del recibo no vale para el recibo rearmado, con ninguna de las claves que tienen ese `key_id` |
| 7 | `signature` | La firma del sobre no vale para el mensaje rearmado con la clave del recibo, tiene s en la mitad alta o esa clave no es un punto de la curva |
| 8 | `cap` | El monto pasa del tope |
| 9 | `window` | `redeem_until` − `valid_until` es menor que 34 560, o negativo |
| 10 | `expired` | El ledger estimado pasa de `valid_until`, o no hay estimación |
| 11 | `seen` | Este teléfono ya aceptó un sobre de la misma llave (mismo contrato, `pocket_id` e índice), o la red ya le dijo que esa llave había pagado |

La lista de llaves vistas se guarda y sobrevive a los reinicios. Solo sabe lo que ha visto ese teléfono.

Ninguna de estas comprobaciones sabe cuánto costaba la compra. Si todo pasa, la app muestra el monto que recibe el comercio, el nivel y hasta cuándo se puede cobrar, y la persona confirma que el monto es el de la venta. Después guarda el sobre como una promesa firmada, no como dinero confirmado.

**Con señal**, el comercio cobra en el momento. Se mantienen las comprobaciones 1 a 4, la de la firma, la del tope y la de la lista de llaves vistas, con la clave y el tope que da `status` en lugar de los del recibo. Comprueba además que la llave siga `Unused` y que no haya pasado `redeem_until`. Sobran el recibo, el margen y la estimación. Tampoco aquí hay dinero hasta que se confirma `redeem`.

La llave se anota en la lista al aceptar el sobre, antes de enviar `redeem`, también con señal. Si no, el mismo QR podría pagar dos ventas en un solo teléfono, una con señal y otra sin ella, y en la cadena solo entraría un pago. Reintentar el cobro de un sobre ya aceptado no pasa otra vez por la lista.

Hay un caso en que se anota sin aceptar nada: la red dice que la llave de un sobre para este comercio ya pagó, ese sobre u otro. El QR no lleva ese dato, y el mismo QR parecería bueno cuando no haya señal.

**El sobre de otro comercio.** `redeem` no pide la firma de nadie, así que cualquier teléfono con señal puede cobrarlo por él. Se salta entonces la comprobación 4 y la de la lista, y hace las demás. La app enseña qué comercio recibe el dinero, no guarda el sobre ni anota su llave, y no lo cuenta como un pago suyo. Sin señal no se puede: se rechaza con `merchant`.

**Quién puede aceptar.** Un sobre bueno no se cobra si el comercio no está registrado en el Pool o si su cuenta no puede recibir el activo, y sin señal no hay a quién preguntarlo. Por eso el teléfono solo acepta sobres si la red ya le confirmó las dos cosas de su cuenta. Lo guarda, y lo vuelve a preguntar cuando hay señal.

### 9.2 Qué ledger es ahora

Sin señal, el teléfono no sabe en qué ledger va la red. Lo estima con lo que anotó la última vez que tuvo:

```text
estimado = L₀ + techo((t − t₀) / 4 s) + 12
```

- `L₀` es el último ledger que dio la red.
- `t₀` y `t` son lecturas del reloj monotónico del teléfono, el que sigue contando mientras duerme y no cambia al ajustar la hora (`elapsedRealtime` en Android). `t₀` se toma justo antes de pedir `L₀`, para que la espera de la respuesta cuente como tiempo pasado.
- **4 segundos** es el intervalo conservador. El objetivo de la red es hoy de 5, y 4 es el mínimo que admite su configuración ([CAP-0070](https://github.com/stellar/stellar-protocol/blob/master/core/cap-0070.md)). Con un intervalo más corto que el real, la estimación se adelanta: el comercio rechaza antes de tiempo, no después.
- **12 ledgers**, un minuto al ritmo actual, es el margen por el retraso del RPC y los redondeos. Un RPC más retrasado que eso daría una estimación corta.

No hay estimación, y por tanto se rechaza el sobre, en dos casos:

- **El teléfono se reinició** después de anotar `L₀`, porque el reloj monotónico vuelve a cero. Mirar si `t` es menor que `t₀` no basta: deja de serlo en cuanto el teléfono lleva encendido más tiempo que la otra vez. Por eso, junto a `L₀` y `t₀` se guarda el número de arranques (`Settings.Global.BOOT_COUNT` en Android), y no hay estimación si cambió o no se puede leer.
- **Pasaron más de 24 horas** desde `t₀`. A las 24 horas la estimación va unas 6 horas por delante.

Es una estimación, no un límite ni una prueba: la red tiene un objetivo entre ledgers, no un mínimo. La pantalla del comercio lo dice.

## 10. Lo que no garantiza

- **Dos sobres de la misma llave.** Sin señal, nadie puede saber si una llave ya firmó otro sobre. En el nivel A lo impide el hardware, si sus certificados dicen la verdad; en el B, solo el sistema operativo, y un teléfono modificado podría firmar los que quiera. Cobra el primero que llegue al contrato. Los demás comercios pierden su pago.
- **El mismo sobre en dos cajas.** Quien paga puede mostrar el mismo QR en dos teléfonos del mismo comercio, y los dos lo aceptan, también en el nivel A: el hardware impide firmar dos veces, no mostrar dos veces la misma firma. En la cadena solo entra un pago. Un comercio con varias cajas se protege con una dirección por caja.
- **Cobrar tarde.** Si nadie cobra el sobre hasta `redeem_until`, el comercio pierde el pago y los fondos vuelven a quien abrió el bolsillo.
- **Un comercio que deja de estar verificado** antes de cobrar no puede cobrar: el Pool rechaza el pago.
- **El recibo es la palabra del operador.** Si alguien roba su clave, puede firmar recibos de bolsillos que no existen, o de uno que sí con otras llaves, más tope o mejor nivel. La app no deja de aceptarlos hasta que se actualiza.
- **Privacidad.** El sobre no lleva el nombre ni la cuenta de quien paga, y `status` y los eventos de `pocket` tampoco. Pero `pocket_id` une entre sí los sobres de un bolsillo y lleva a la transacción que lo abrió, que es pública y sí muestra la cuenta. El contrato también la guarda, para poder reembolsar.
- **Un sobre firmado no se puede anular.** Vale hasta `redeem_until`. Un comercio puede decir que no le salió, pedir otro y cobrar los dos.
- **Una llave pública mal formada.** El contrato no comprueba al abrir que sea un punto de la curva. Con una que no lo sea no se puede cobrar nada, y sus fondos vuelven con el reembolso.
- **Un `pocket_id` ocupado.** Quien vea una transacción de `open` antes de que entre en un ledger puede adelantarse y usar su identificador, o copiar la apertura entera y pagarla. La de la app falla entonces con 602, sin mover fondos. Pero un 602 sale también si su primera apertura sí entró y se perdió la respuesta. Lo que distingue los dos casos es la cuenta que abrió, que está en el registro del bolsillo y se lee con `getLedgerEntries`. `status` no la da, y que coincida todo lo demás no prueba nada. Si es otra cuenta, la app empieza otra vez con otro identificador y otras llaves.
- **Un reembolso que no entra.** Si la cuenta de quien abrió el bolsillo ya no acepta el activo, el reembolso falla. Se puede repetir cuando lo acepte.
- **El admin.** Puede cambiar el código de `pocket` y el del Pool. Si el Pool pasara a cobrar otro porcentaje de aporte, los sobres con aporte de los bolsillos ya abiertos no se podrían cobrar. Y si cambiaran los dos contratos, se cobraría el porcentaje nuevo y no el que vio quien firmó, porque el sobre dice si hay aporte y no cuánto. Por eso el porcentaje [no se cambia mientras haya bolsillos por cobrar](../contracts/roles.md#b-actualizar-un-contrato). Es una regla de quien tiene la clave: el contrato no la impone.
- **El emisor del activo.** Quien emite un activo en Stellar puede reservarse el poder de congelar o retirar saldos, también el de `pocket`. El del USDC de prueba que usa RAÍZ no lo tenía activado el 26 de diciembre de 2026, pero podría activarlo.
- **Los puntos** que Rewards da por el aporte van al contrato `pocket`, que es el pagador que ve el Pool, y no a la persona.
- **Fondos enviados sin `open`.** Lo que alguien transfiera directamente al contrato no pertenece a ningún bolsillo y se queda ahí.

## 11. Vectores

[`envelope-v1.json`](../../contracts/vectors/pocket/envelope-v1.json) tiene un bolsillo con 16 llaves y, sobre él, casos que tienen que pasar y casos que tienen que fallar. Una implementación cumple esta versión si da los mismos bytes en los primeros y rechaza los segundos.

| Sección | Qué tiene |
|---|---|
| `constants` | Los límites del [bolsillo](#3-el-bolsillo) y el margen mínimo del comercio |
| `pocket` | Los datos del bolsillo |
| `attestation` | El reto, y un paquete con certificados de relleno |
| `operatorKey` | La clave pública del operador de estos vectores |
| `envelopes.valid` | Los campos de cada sobre con su mensaje, digest, aporte, firma en DER, firma en r ‖ s, recibo y contenedor. El contenedor lo acepta el comercio de ese sobre |
| `envelopes.invalid` | Sobres que el contrato tiene que rechazar por la firma. `message` es el que se rearma con los campos presentados; `signed`, lo que se firmó de verdad |
| `der` | Firmas en DER, con los 64 bytes que dan o sin ellos si hay que rechazarlas |
| `containers.invalid` | Contenedores que el comercio `containers.reader` rechaza, con su [motivo](#91-comprobaciones) |

Los motivos `expired` y `seen` no tienen vectores, porque dependen del teléfono. Las claves privadas salen de textos públicos que explica el propio archivo: no protegen nada.

El archivo se genera y se comprueba así:

```bash
cd tools/pocket-vectors
npm ci --ignore-scripts
npm test
node src/cli.ts check
```

Los leen también los tests del contrato (`envelope_fixture_v1_matches`) y los de la app (`PocketVectorsTest`).

## 12. Versiones

Un cambio en los bytes de un mensaje cambia su dominio, y un cambio en el contenedor cambia el número de su prefijo. Quien lee rechaza lo que no conoce. El prefijo `raiz:sobre:1:` es el del prototipo de octubre de 2026, que no es compatible con este documento.
