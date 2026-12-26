# tools/evidence

Despliegues con manifiesto y evidencia que se comprueba sin red: el de los cinco contratos de v2
(plan del SOW 2, 7.3) y el de `pocket`, el contrato del pago diferido, que tiene
[su propio apartado](#deploy-pocket-y-verify-pocket-el-pago-diferido).

Node 24 (`.nvmrc`) y una sola dependencia de ejecución, `@stellar/stellar-sdk`. Se ejecuta con el
borrado de tipos de Node (`node src/cli.ts`), sin compilar; `tsc` solo hace el typecheck. Solo
trabaja con testnet: no despliega en otra red ni acepta la evidencia de otra.

```bash
cd tools/evidence
npm ci --ignore-scripts
npm run typecheck
npm test
npm run verify -- --check
npm run verify-pocket -- --check
```

Las rutas relativas de las opciones se resuelven desde la raíz del repositorio, no desde la
carpeta en la que estás.

## `verify`: sin red, sin secretos, determinista

```bash
node src/cli.ts verify [--manifest manifest.json] [--deployments deployments.json] [--dir evidence/e2] [--check]
```

Lee `manifest.json` (esquema `raiz-manifest/1`), `deployments.json` (`raiz-deployments/2`, plan
4.5) y los archivos `NN-<nombre>.json` de `evidence/e2/`, y comprueba que dicen lo mismo y que
cada transacción es la que dicen:

- La red es testnet: `network` es `testnet` y la passphrase es la de testnet; el activo deriva de
  `<código>:<emisor>` con esa passphrase y la URL de la procedencia de Blend es la de su
  repositorio, commit y archivo.
- Cada archivo: el hash recalculado desde el sobre, que se aplicó, la secuencia del sobre igual a
  la que los metadatos dejan en la cuenta origen (y creciente por cuenta), ledgers y fechas de
  cierre en orden y dentro de lo posible. Sus metadatos tienen la forma que da stellar-core (ver
  las citas más abajo): una lista de cambios antes de las operaciones, una por cada operación del
  sobre (ni más ni menos) y una después. En cada lista, cada entrada aparece una sola vez: un
  `created`; un `state` seguido justo detrás de su `updated` o su `removed`; o un `restored` solo
  o seguido de su `updated` o su `removed`, y solo de lo que vuelve del archivo (datos
  persistentes o código de un contrato y sus entradas TTL). El `state` o el `restored` de una
  entrada es el valor en que la dejó la última lista anterior que la tocó (comparando la entrada
  sin `lastModifiedLedgerSeq`), y un `created` no puede seguir a una lista que la dejó existiendo.
  Lo que cambia se mide contra ese valor de partida. Lo que no cumple esta forma falla, con la
  lista y la posición del cambio.
- Comisiones de todas las transacciones: `0 < feeCharged ≤` la comisión máxima del sobre (no hay
  fee bump) y, si los metadatos separan el alquiler, `0 ≤ rentFeeCharged ≤ feeCharged`.
- Firmas: todo sobre lleva alguna. Las subidas y los despliegues llevan solo la del desplegador, la
  línea de confianza de cada comercio solo la suya y cada pago solo la del pagador, válidas para
  ese hash. En los demás sobres, toda firma con la pista de una cuenta del sobre tiene que valer.
- El SHA-256 del Wasm subido y el hash que devuelve la subida; el ID derivado de cada despliegue,
  que es también la dirección que devuelve, y los argumentos de su constructor; la siembra
  (`register_territory`, `register_merchant` con sus siete argumentos). Una subida o un despliegue
  sin valor devuelto falla.
- Saldos fuera de los pagos y del faucet: en la operación no cambia ninguno (ni XLM, ni una línea
  de confianza, ni un `Balance`, ni un claimable balance, un pool de liquidez o una oferta); solo
  nace, a 0, la línea de confianza de cada comercio en su transacción.
- En todas las transacciones, fuera de la operación solo cambia la cuenta origen, y solo en su XLM
  (antes de las operaciones, después y en total, como mucho en la comisión máxima del sobre) y su
  secuencia: el resto de la cuenta (subentradas, umbrales, firmantes, flags, patrocinios…) sigue
  igual. Ningún saldo leído es negativo ni mayor que un int64.
- El faucet: su origen no es el pagador y toda operación del pagador es un `changeTrust`, también
  si aparece como dirección muxed (M…); lleva dos firmas, la de su origen y la del pagador, y las dos
  valen; en ninguna operación baja un saldo del pagador, y termina con saldo del activo en su línea
  de confianza. Si toca una entrada `Balance` del pagador (su G… o una M… suya) en el contrato del
  activo, aunque solo la lea, falla: el contrato de un activo clásico guarda el saldo de una cuenta
  en su línea de confianza y solo usa entradas `Balance` para los contratos.
- Los dos pagos: valor devuelto y evento `payment_v2` (de tipo contrato, del Pool, con los temas
  y el mapa de datos de la sección 4 y de `contracts/vectors/`). Saldos: el pagador paga `P + c`,
  el comercio recibe `P` y el Pool `c`. Con listas cerradas:
  - cambios en la operación: las líneas de confianza del activo del pagador y del comercio, el
    `Balance` persistente del Pool en el contrato del activo, los datos y la instancia de los cinco
    contratos de RAÍZ y entradas TTL. Una entrada que aparece sin cambiar no cuenta: un `updated`
    igual al `state` que lleva delante (el host de Soroban devuelve un cambio por cada entrada de
    lectura y escritura de la huella, también si no cambió). Cualquier otro cambio falla (XLM, otro
    activo, otra cuenta, claimable balances, pools de liquidez, ofertas, datos de otros contratos y
    entradas del contrato del activo que no son ese `Balance`);
  - eventos de la operación: solo de tipo contract, el `payment_v2` del Pool y transferencias del
    contrato del activo (temas `[transfer, from, to, "<código>:<emisor>"]`, datos i128, no
    negativas) entre el pagador, el comercio y el Pool, y lo que dan a cada uno es lo que cambia
    su saldo.
- Eventos de todas las transacciones: en los de la transacción (fuera de las operaciones) solo hay
  eventos de comisión del contrato del XLM (tipo contract, temas `[fee, <cuenta origen>]`, datos
  i128; sus importes no se comparan con `feeCharged`). Cada diagnóstico que no es de tipo
  diagnostic y es de una llamada que terminó bien es copia exacta de un evento de la operación o de
  la transacción.
- D-21, en todas las transacciones: ningún evento de los contratos de RAÍZ lleva al pagador, esté
  en las operaciones, en los eventos de la transacción o en los diagnósticos; ni como dirección
  (G…, o M… con su clave), ni como su G… o una M… suya dentro de un texto, un símbolo o unos bytes
  (en mayúsculas o en minúsculas), ni como su clave en hexadecimal, ni como los 32 bytes de su
  clave seguidos dentro de cualquier valor (también un U256 o un I256), en temas y datos, dentro
  de vectores y mapas. Quedan fuera los diagnósticos de tipo diagnostic (la traza de llamadas del
  nodo: `fn_call`, `fn_return`…): los auténticos llevan los argumentos de `pay_merchant`, y el
  pagador va en ellos.
- Los saldos del activo encadenan: en cada transacción, el «antes» de una línea de confianza del
  activo o de un `Balance` en su contrato es el «después» de la última transacción anterior de la
  evidencia que lo tocó; si ninguna lo tocó y su titular es nuevo (el desplegador, los comercios,
  el pagador y los cinco contratos), la entrada no existía.
- `fees`: cada comisión cobrada se compara, por nombre y hash, con el `feeCharged` del resultado y
  el `rentFeeCharged` de los metadatos de su transacción. Las simulaciones de TTL y los
  vencimientos leídos tras el despliegue no están en ninguna transacción: se exige que sean
  coherentes (contrato, Wasm e ID del manifiesto; ledgers entre la subida y el primer despliegue,
  o entre el último despliegue y la siembra; vencimientos posteriores al ledger leído; el del
  código, no menor que el que vio ninguna simulación de ese contrato). Todas las frases tienen que
  ser las que salen de sus números (`src/fees.ts`).
- Los tres JSON en forma canónica: dos espacios, LF, salto de línea final y las claves en el orden
  del esquema.

Si todo cuadra escribe `evidence/e2/REPORT.md`, que genera sus frases a partir de los números
verificados: las comisiones cobradas, «comprobadas contra la evidencia», y el TTL, «medido por
deploy, no verificado». Cada frase del REPORT dice algo que comprobó `verify` o va rotulada como no
verificada (en `src/report.ts`, cada frase nueva necesita su comprobación en `src/verify.ts`). Con
`--check` no escribe y falla si el que hay no es el que saldría.

Sale con 0 si todo cuadra o si todavía no hay ni manifiesto ni evidencia ("todavía no hay
despliegue de v2 que verificar"); con 1 y un problema por línea (`archivo: motivo`) si algo no
cuadra, también si un valor no se puede leer; con 2 si las opciones están mal.

Lo que `verify` no puede ver sin red:

- La firma del operador (siembra) no se exige: su cuenta puede ser multifirma y sin red no se
  sabe quién firma por ella. Solo se comprueba que, si una firma lleva la pista de su clave
  maestra, valga.
- Que la cuenta que origina el faucet sea la del faucet de Blend, que el pool de Blend lo sea y
  que sus direcciones salgan del archivo de la procedencia: el REPORT lo rotula como no verificado.
- Que el desplegador y el pagador sean cuentas de un solo uso, y el XLM que les da friendbot.
- El ledger y la hora de cierre de cada transacción (los de `getTransaction`): solo se comprueba
  su orden.
- El commit, la imagen, la versión de la CLI y la orden de compilación: los comprueba
  `evidence.yml` (compila ese commit y compara los Wasm con los del manifiesto), no `verify`.
  `keyClassesSha256` lo anota `deploy` y nadie lo comprueba.
- Una evidencia falsificada entera con las claves de las cuentas de un solo uso (que `deploy` tira
  al terminar) no se distingue sin preguntar a la red; los hashes de `REPORT.md` enlazan al
  explorador para eso.
- Las simulaciones de TTL y los vencimientos (`fees.ttlExtension`, `fees.ttlAfterDeploy`).
- Los importes de los eventos de comisión del contrato del XLM.

Y lo que puede hacer fallar una evidencia buena:

- Que alguien mande el activo al pagador, a un comercio o al Pool entre dos transacciones del
  despliegue: los saldos dejan de encadenar. Las cuentas son nuevas y la ventana es corta, pero
  cualquiera puede hacerlo.
- Que el pago tenga que restaurar algo archivado que no está en su lista cerrada (la instancia del
  contrato del activo): sale como cambio no permitido. El código de los contratos de RAÍZ se acaba
  de subir y no puede estar archivado.
- Que los metadatos reales tengan otra forma que la de la red falsa de los tests (dónde van los
  eventos de comisión y los diagnósticos): no se pudo mirar una transacción real (nada contra
  ninguna red en este bloque). Si `verify` falla al final de un despliegue real, la evidencia queda
  en la carpeta parcial y se puede volver a verificar sin red después de corregir.
- Que la red dé los cambios con otra forma. `verify` exige la de stellar-core v30.0.0 (commit
  `0e49751aa9ddf892302cca02cea7f3f5d97df9f1`), leída en su código: `LedgerTxn::Impl::getChanges`
  (`src/ledger/LedgerTxn.cpp`, líneas 1355-1393) da cada entrada una vez por lista, como
  `CREATED` o como `STATE` (el valor más nuevo del padre, `getNewestVersion`) seguido de `UPDATED`
  o `REMOVED`, nunca un `STATE` solo; `src/transactions/TransactionFrame.cpp` da un
  `OperationMeta` por operación (líneas 2337, 2356 y 2388; Soroban, 2226 y 2243), que solo se
  llena si la transacción sale bien (`src/transactions/TransactionMeta.cpp`, 1051);
  `txChangesBefore` se llena una vez (2177 o 2515) y `txChangesAfter` también (2415 o 2585); y
  `processOpLedgerEntryChanges` (`TransactionMeta.cpp`, 40-342), desde
  `AUTO_RESTORE_PROTOCOL_VERSION` (el Protocolo 23: `src/util/ProtocolVersion.h`, 73),
  pone el `RESTORED` de una entrada justo delante de su `UPDATED` o su `REMOVED` (302-304).
  CAP-66 (stellar-protocol `8b1533dd56e35ba1d2504c4a778bbae62eddf621`,
  `core/cap-0066.md`, líneas 445-477) solo restaura datos o código de un contrato y su TTL, como
  `RESTORE` solo, `RESTORE` + `UPDATED` o `RESTORE` + `REMOVED`. Si una versión posterior de la
  red cambiara esa forma, `verify` fallaría con evidencia buena hasta adaptarlo.

## `deploy`: con red y con la clave del operador

```bash
OPERATOR_SECRET=S… node src/cli.ts deploy --wasm-dir <dir> --admin <G…> --release <vX.Y.Z> \
  --commit <sha> --build-image <imagen@sha256:…> --cli-version <X.Y.Z> --build-command <orden> \
  --out <dir> [--rpc-url …] [--network testnet] [--network-passphrase …] [--friendbot-url …] \
  [--blend-faucet-url …] [--asset-contract C…] [--asset-code USDC] [--asset-issuer G…] \
  [--blend-pool C…] [--key-classes contracts/key-classes.json]
```

La clave del operador solo entra por `OPERATOR_SECRET`: no hay opción para ella, y no sale en
ningún archivo ni en ninguna línea de salida. Solo despliega en testnet: `--network` tiene que ser
`testnet`, la passphrase la de testnet, y el activo y el pool de Blend los de
`blend-capital/blend-utils` (archivo y commit en `src/constants.ts`), que son los de por omisión.

Antes de tocar la red valida las entradas y lee de cada Wasm la interfaz de la sección 4: si el
Pool no la tiene, se detiene ahí. Después crea en memoria la cuenta que despliega, sube los
cinco Wasm, mide el TTL, despliega con los IDs calculados de antemano, comprueba en cadena el
ejecutable y `config()`, siembra un territorio y dos comercios de prueba, fondea un pagador con
friendbot y el faucet de Blend y hace los dos pagos. El sobre del faucet solo se firma si su
origen no es el pagador, si todas las operaciones del pagador son `changeTrust` y si trae una sola
firma, la de su origen; una dirección muxed (M…) del pagador cuenta como el pagador. Cada pago lo
origina el pagador, sin fee bump: la comisión en XLM sale de su cuenta y de ninguna otra.

Cada envío comprueba que la red devuelve la transacción que se firmó (mismo hash) y que se aplicó;
si no, se detiene en ese paso, sin reintentar y sin escribir su evidencia. Cada petición al RPC, a
friendbot y al faucet tiene un plazo de 30 s, y la espera de cada transacción, 180 s: una
consulta que falla no corta la espera, pero ninguna respuesta que no llega la alarga. Si
`sendTransaction` no contesta, se detiene con el hash firmado (`SIN_RESPUESTA`), porque pudo
llegar a la red: no se reenvía. Escribe en
`<out>/.deploy-parcial-…/` y solo al final, si `verify` pasa, lo lleva a `<out>`: comprueba otra
vez que `manifest.json`, `deployments.json` y `evidence/e2/` no existen, mueve la evidencia y
copia los dos JSON sin sobrescribir; si algo falla, deshace lo movido. La carpeta parcial queda
para mirarla (no es evidencia válida). Las claves de las cuentas de prueba no se guardan.

En CI lo corre `.github/workflows/deploy-testnet.yml`, que compila con
`contracts/scripts/build-wasm.sh`, atesta los Wasm y abre el PR con lo que escribe. Si el job de
despliegue falla o se cancela (también cuando agota su `timeout-minutes`: GitHub lo cancela), sube
la carpeta de salida entera, con la parcial, como artefacto `salida-parcial`: sirve para ver qué
pasó, no es evidencia válida y no va a ningún PR.

## `deploy-pocket` y `verify-pocket`: el pago diferido

```bash
node src/cli.ts deploy-pocket --wasm-dir <dir> --release <vX.Y.Z> --commit <sha> \
  --build-image <imagen@sha256:…> --cli-version <X.Y.Z> --build-command <orden> --out <dir> \
  [--v2-manifest manifest.json] [--rpc-url …] [--network testnet] [--network-passphrase …] \
  [--friendbot-url …] [--blend-faucet-url …]
node src/cli.ts verify-pocket [--dir evidence/s3/d1] [--deployment deployments.pocket.json] \
  [--v2-manifest manifest.json] [--check]
```

`deploy-pocket` despliega `pocket` contra el Pool que dice el `manifest.json` de v2, sin cambiar nada
de v2, y hace la vuelta entera de un bolsillo:

1. un pagador lo abre con dos sobres de hasta 20 USDC;
2. una tercera cuenta cobra uno a favor de un comercio de la siembra de v2;
3. cuando pasa el plazo, 72 ledgers después (unos 6 minutos), esa misma cuenta pide el reembolso.

Tras cada paso llama a `status` en su propia transacción, para que lo que devuelve quede en la red. No
necesita ninguna clave: crea en memoria las tres cuentas y las llaves P-256 del bolsillo, y no las
guarda. La `--release` no puede ser la del despliegue de v2, porque `verify-tag.sh` rechaza un tag que
sea la de los dos.

Se detiene y escribe como `deploy`, con dos diferencias:

- Simula cada llamada y no la firma si no devolvería lo que tiene que devolver.
- Aguanta un corte, porque el RPC público son varios nodos. Repite una lectura hasta 30 veces, cada 2 s,
  si falla o si contesta un nodo que va por detrás de lo ya visto. Y envía hasta 5 veces la misma
  transacción firmada si la red no llegó a aceptarla (`TRY_AGAIN_LATER`, `txBadSeq` o `txNoAccount`).
  Con cualquier otro fallo se detiene.

`verify-pocket` comprueba cada transacción con las mismas reglas que `verify` y, además:

- Cada llamada, con la tabla de `src/pocket/calls.ts`: quién la firma, los argumentos, lo que devuelve,
  los eventos y los saldos que mueve. El despliegue usa esa misma tabla, así que por sí sola no probaría
  nada: los tests la comparan con `contracts/vectors/pocket/contract-v1.json`, que escribe el contrato al
  ejecutarse.
- El código que corrió: la huella, que va firmada, trae en cada llamada el Wasm de `pocket` y, en el
  cobro, también los del Pool y Rewards.
- Que el resultado y los metadatos, que el RPC da por separado, dicen lo mismo: el hash de lo que
  devolvió la llamada y de sus eventos, la comisión y el ledger.
- La firma P-256 del sobre, los límites del contrato (llaves, monto y plazos), que el cobro entró en
  plazo y que el reembolso llegó después.
- Que `deployments.pocket.json` dice lo mismo que la evidencia, y que el Pool, Rewards, el activo, el
  admin y el comercio son los del `manifest.json` de v2. Esto último, mientras ese archivo sea el de la
  release contra la que se desplegó: si después hay otra v2, lo avisa y no los compara.

Lo que no puede saber sin red está al final de `REPORT.md`.

En CI lo corre `.github/workflows/deploy-pocket.yml`, sin secretos. Para ensayarlo basta con el Wasm
compilado en local, porque el SHA-256 solo se compara con el de la imagen fijada en CI:

```bash
# Desde la raíz del repositorio.
(cd contracts && stellar contract build --locked --package pocket --out-dir target/wasm)
node tools/evidence/src/cli.ts deploy-pocket \
  --wasm-dir contracts/target/wasm \
  --release v0.0.0-ensayo.1 \
  --commit "$(git rev-parse HEAD)" \
  --build-image "$(bash contracts/scripts/build-wasm.sh --print-image)" \
  --cli-version "$(bash contracts/scripts/build-wasm.sh --print-cli-version)" \
  --build-command "$(bash contracts/scripts/build-wasm.sh --print-command)" \
  --out "$HOME/ensayo-pocket"
```

## Protección del entorno `testnet` (la configura el dueño del repositorio)

Con `workflow_dispatch`, el workflow y esta herramienta salen de la rama elegida, así que el paso
que recibe `OPERATOR_SECRET` corre el código de esa rama. Ninguna condición del YAML lo impide,
porque esa rama puede cambiarla. Lo impide la regla del entorno:

- Settings → Environments → `testnet` → «Deployment branches and tags»: «Selected branches and
  tags» con la regla `main`, para que solo `main` llegue al entorno y a su secreto.
- «Required reviewers» en el mismo entorno, si se quiere que una persona apruebe cada despliegue.

El job `build` no usa el entorno y atesta lo que compila desde cualquier rama; por eso
`evidence.yml` verifica cada atestación con `gh attestation verify --source-ref refs/heads/main`,
además del workflow firmante y el commit.

## Ensayo contra testnet con claves de usar y tirar

Necesita Docker (para compilar como el despliegue), `stellar` 30.0.1, el Pool con la interfaz de
la sección 4 y `contracts/key-classes.json`; sin ellos, `deploy` se detiene antes de tocar la red.
En Linux, `build-wasm.sh` se ejecuta como root (`sudo -E env "PATH=$PATH" bash …`): lo explica
la cabecera del script.

```bash
# Desde la raíz del repositorio.
bash contracts/scripts/build-wasm.sh                      # deja los Wasm en contracts/wasm-out/
stellar keys generate ensayo-operador                     # el deploy lo fondea con friendbot
stellar keys generate ensayo-admin                        # el admin no firma nada en el despliegue
export OPERATOR_SECRET="$(stellar keys secret ensayo-operador)"
node tools/evidence/src/cli.ts deploy \
  --wasm-dir contracts/wasm-out \
  --admin "$(stellar keys address ensayo-admin)" \
  --release v0.0.0-ensayo.1 \
  --commit "$(git rev-parse HEAD)" \
  --build-image "$(bash contracts/scripts/build-wasm.sh --print-image)" \
  --cli-version "$(bash contracts/scripts/build-wasm.sh --print-cli-version)" \
  --build-command "$(bash contracts/scripts/build-wasm.sh --print-command)" \
  --out "$HOME/ensayo-e2"
node tools/evidence/src/cli.ts verify --check \
  --manifest "$HOME/ensayo-e2/manifest.json" \
  --deployments "$HOME/ensayo-e2/deployments.json" \
  --dir "$HOME/ensayo-e2/evidence/e2"
unset OPERATOR_SECRET
stellar keys rm ensayo-operador && stellar keys rm ensayo-admin
```

`--out` fuera del repositorio: lo de un ensayo no se versiona.
