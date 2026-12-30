# 🌱 RAÍZ
> **Tu paga, el barrio crece.**

> ⚠️ **Solo testnet, sin auditoría, no apta para dinero real.**

🌐 [raizapp.xyz](https://raizapp.xyz) · 📦 [Versiones y APK](https://github.com/JuanWimmin/Protocolo_Raiz/releases) · ✅ [Evidencia](EVIDENCE.md) ([in English](EVIDENCE.en.md)) · 📚 [Documentación](docs/README.md) ([in English](docs/README.en.md)) · 🎤 [Entrevistas a comercios y residentes (Drive)](https://drive.google.com/drive/folders/1vd_3RpL_2eZphFwEavG5rx7ZF3PYScdp?usp=sharing) · 📽️ [Video demo (oct-2026, app 0.4.0)](https://www.youtube.com/watch?v=9nmfjS9q7GQ)

**RAÍZ** es una red de pagos turísticos sobre **Stellar**. Quien visita paga al comercio en USDC y puede añadir un **aporte del 2 %**, que va a un **fondo del territorio**. Los residentes con credencial proponen en qué se gasta ese fondo y votan, y un contrato paga lo que aprueban. Los pagos, los votos y las ejecuciones quedan en la cadena, a la vista de cualquiera.

Son una app Android nativa, seis contratos Soroban en Rust y un servicio propio, [`raiz-relayer`](https://github.com/JuanWimmin/raiz-relayer), que firma las altas de comercios y las credenciales para que la app no lleve ninguna clave del proyecto.

---

## 1. El problema y la solución 🧭

### El problema: turismo extractivo

El turismo **extrae** valor de los barrios con encanto. Las plataformas, las cadenas y la plusvalía se llevan el margen; quien **crea** el atractivo —los residentes, los artesanos, el comercio de esquina— captura una fracción mínima y **no decide nada** sobre cómo se reinvierte. El resultado: gentrificación, barrios vaciados de su gente y cero transparencia sobre a dónde fue el dinero.

### La solución: RAÍZ

| Pilar | Qué hace | Por qué importa |
|---|---|---|
| **Aporte voluntario** | Encima del precio, el 2 % va al fondo del territorio del comercio. Viene encendido y quien paga lo puede apagar. | El comercio cobra el precio entero y RAÍZ no cobra comisión. |
| **Gobernanza de residentes** | Una credencial, un voto. No se transfiere ni se vende. | Decide quien vive ahí, no quien más tiene. |
| **Ejecución sin permiso de nadie** | Si una propuesta pasa quórum y mayoría, cualquiera puede pedir que se ejecute, y el contrato la paga. | El fondo solo sale por una propuesta aprobada. Cada pago, voto y ejecución se puede comprobar en la cadena. |

Quien aporta gana **puntos** que se canjean por premios del territorio, y la parte del fondo que no se usa puede **rendir** en Blend v2 mientras tanto.

---

## 2. Cómo funciona 🔄

**Pagar.** La app lee el código QR del comercio y pregunta al contrato cuánto es el aporte y cuánto el total: lo que se ve en pantalla es lo que se firma. El Pool pasa el precio entero al comercio y el aporte al fondo, en la misma transacción, y la app guarda el recibo en el teléfono. El evento público no lleva la dirección de quien pagó, aunque la transacción sí la muestra.

**Pagar sin señal.** Con internet, quien paga separa dinero en el contrato `pocket`. Después, sin red, su teléfono firma el pago y lo enseña en un QR. El teléfono del comercio lo comprueba y lo cobra al volver la señal: hasta entonces es una promesa firmada. El aporte que se ve lo calcula el teléfono, y el definitivo lo pone el contrato al cobrar. Ese pago no da puntos a la persona. Tiene [sus propios límites](docs/limits.md#el-pago-sin-señal).

**Tener credencial.** Quien opera el territorio entrega un código de invitación a cada residente. El residente lo escribe en la app, el relayer lo comprueba y el contrato emite la credencial.

**Proponer, votar y ejecutar.**

```text
residente ── crea una propuesta (monto, destinatario, 3 a 14 días) ──▶ queda abierta
residentes ── votan, una vez por credencial ──▶ a favor / en contra
                 … vence el plazo …
cualquiera ── pide la ejecución ──▶ ¿votó al menos el 30 % del censo y ganó el "a favor"?
                 sí ──▶ el fondo paga al destinatario, en la misma transacción
                 no ──▶ no se paga nada
```

El censo se fija al crear la propuesta: una credencial emitida después no vota en ella.

**Registrar un comercio.** La app enseña el [consentimiento](docs/consent/README.md), en español y en inglés, y no sigue sin aceptarlo. La posición se redondea a una celda de unos 111 m antes de salir del teléfono.

Con más detalle, quién firma cada cosa y dónde queda cada dato: [docs/architecture.md](docs/architecture.md).

---

## 3. Las piezas 🏗️

| Pieza | Qué hace | Dónde |
|---|---|---|
| **App Android** | Pagar y cobrar, también sin señal, votar, canjear premios y ver el fondo. En español y en inglés | [`android/`](android) |
| **Pool** | Cobra los pagos, guarda el fondo de cada territorio y el registro de comercios | [`contracts/pool`](contracts/pool) |
| **Governance** | Credenciales, propuestas, votos y recuento. Sin `transfer()`: la credencial no se puede ceder | [`contracts/governance`](contracts/governance) |
| **Treasury** | Comprueba que la propuesta pasó y la paga. No custodia nada | [`contracts/treasury`](contracts/treasury) |
| **Rewards** | Puntos por aportar (1 por cada 0,01 USDC), premios y canjes | [`contracts/rewards`](contracts/rewards) |
| **`yield_adapter`** | Pone a rendir en Blend v2 la parte ociosa del fondo. Cambiar de fuente es desplegar otro adaptador | [`contracts/yield_adapter`](contracts/yield_adapter) |
| **`pocket`** | Pago diferido: paga a los comercios los sobres que alguien firmó sin señal, con fondos que bloqueó antes. La app lo usa desde la 0.6.0-beta.1, probada [entre un teléfono y una tableta](evidence/s3/d3/device/README.md) | [`contracts/pocket`](contracts/pocket), [especificación](docs/protocol/pocket-envelope-v1.md) |
| **`raiz-relayer`** | Firma las altas de comercios y las credenciales, reparte USDC de prueba y publica un índice de eventos. Del pago diferido, firma los recibos y cobra sobres | [su repositorio](https://github.com/JuanWimmin/raiz-relayer) |
| **Herramientas** | Desplegar con evidencia, mantener vivos los contratos, medir el aporte, sembrar un territorio | [`tools/`](tools) |

| Capa | Tecnología |
|---|---|
| Contratos | Rust 1.97.1, `soroban-sdk` 30 |
| App | Kotlin, Jetpack Compose, Material 3 y Hilt. Android 8 o posterior; las wallets passkey piden Android 9, y pagar sin señal, Android 12. La 0.6.0-beta.1 no abre en Android 8: arreglado en la versión que sigue |
| Stellar en la app | `kmp-stellar-sdk` 1.6.0 (Soneso): RPC de Soroban, Horizon y smart accounts |
| Wallet | Passkey (WebAuthn) o frase semilla de 12 palabras |
| Depósito | SEP-10 y SEP-24 contra el anchor de prueba del SDF: [qué hace y qué no](docs/sep10-sep24-limits.md) |
| Mapa | Mapbox Maps SDK 11 |
| Relayer y herramientas | TypeScript sobre Node 24 |

Los montos van siempre en enteros: 1 USDC son 10 000 000 stroops (`i128` en Rust, `Long` en Kotlin). Nunca en decimales.

---

## 4. Versiones y direcciones 📜

Hay dos despliegues en testnet, y no se mezclan:

| | v1 | v2 |
|---|---|---|
| App | 0.4.0 | desde la 0.5.0 |
| Contratos | [`deployments.v1.json`](deployments.v1.json) | [`deployments.json`](deployments.json) |
| Relayer | <https://raiz-relayer.fly.dev/v1/health> | <https://raiz-relayer-v2.fly.dev/v1/health> |
| Evidencia | [SOW Instaward](docs/evidencia_sow/README.md), cerrado en octubre de 2026 | [EVIDENCE.md](EVIDENCE.md) |
| Cómo funciona | [docs/ARQUITECTURA_TECNICA.md](docs/ARQUITECTURA_TECNICA.md) | [docs/architecture.md](docs/architecture.md) |

La v1 sigue en la red para quien use la 0.4.0. En la v1 el aporte se llamaba "Tip Barrio" y había una comisión del 0,5 %, que la v2 no tiene.

`pocket` se despliega aparte, sobre el Pool de v2. Su dirección está en [`deployments.pocket.json`](deployments.pocket.json), y lo que se probó con él en la red, en [su informe](evidence/s3/d1/REPORT.md).

El fondo usa el USDC de prueba de Blend, el que acepta su pool. No es dinero y no es el USDC del anchor de prueba; la app convierte uno en otro al depositar.

---

## 5. Comprobarlo ✅

[EVIDENCE.md](EVIDENCE.md) tiene una fila por cada cosa que piden los SOW 2 y 3, con su prueba y la orden que la vuelve a comprobar. Estas tres órdenes no necesitan ninguna clave:

```bash
# La evidencia de los dos despliegues, v2 y pocket: hashes, direcciones y saldos, sin red
(cd tools/evidence && npm ci --ignore-scripts && npm run verify -- --check && npm run verify-pocket -- --check)

# Todo el índice: firmas, atestaciones, workflows y transacciones
(cd tools/acceptance && npm ci --ignore-scripts && node src/cli.ts verify --relayer ../../../raiz-relayer)

# La firma de una versión, contra las llaves de allowed_signers
bash scripts/verify-tag.sh v0.5.0-alpha.1
```

La segunda necesita una copia de [`raiz-relayer`](https://github.com/JuanWimmin/raiz-relayer), con sus tags, al lado de la de este repositorio.

Cómo llega el código a la red, al servidor y al teléfono, y cómo comprobar cada paso: [docs/deployment.md](docs/deployment.md).

---

## 6. Compilar y correr 🚀

### 1) Contratos

Rust 1.97.1 (lo fija `contracts/rust-toolchain.toml`) y Stellar CLI 30 o posterior.

```bash
cd contracts
bash scripts/test.sh                                   # compila los Wasm y corre todos los tests
stellar contract build --locked --out-dir target/wasm  # los Wasm optimizados
bash scripts/wasm-size.sh target/wasm                  # su tamaño contra el presupuesto
```

No uses `cargo build --target wasm32-unknown-unknown`: emite instrucciones que Soroban rechaza.

### 2) Desplegar

El despliegue de v2 lo hace un workflow, `deploy-testnet`, que deja las direcciones, el manifiesto y la evidencia en un pull request: [docs/deployment.md](docs/deployment.md#los-contratos). Para montar un territorio con sus comercios: [docs/onboarding-territorio.md](docs/onboarding-territorio.md). Para que los contratos no se archiven: [docs/ttl.md](docs/ttl.md).

`scripts/deploy_testnet.sh` y `scripts/seed_testnet.sh` son de la v1.

### 3) App Android

JDK 17 y el SDK de Android.

```bash
cd android
bash ./gradlew :app:assembleDebug
bash ./gradlew :app:testDebugUnitTest
```

Crea `android/local.properties` con tus claves (no se versiona). Solo **nombres**, sin valores:

```properties
# Relayer (raiz-relayer): firma el alta de comercios y las credenciales y reparte USDC de prueba.
# Opcional: por defecto, https://raiz-relayer-v2.fly.dev. No lleva clave: el relayer es público
# y se protege con cupos del lado del servidor.
raiz.relayer.url=

# Ensayos con contratos desechables. Una carpeta con los archivos que tapan a los assets del mismo nombre
# (deployments.pocket.json, por ejemplo). Solo cuenta en el build debug.
raiz.debug.assets=

# Mapbox public token (pk.*) para descargar tiles del mapa.
# Si existe la variable de entorno RAIZ_MAPBOX_TOKEN, manda ella (así lo recibe el workflow de release).
mapbox.access.token=

# Passkey / smart account (WebAuthn). rpId debe coincidir con el dominio de
# assetlinks.json en producción. Vacío → el botón de passkey se oculta.
# Si existe la variable de entorno RAIZ_PASSKEY_RP_ID, manda ella.
passkey.rp.id=
passkey.rp.name=RAIZ
```

### 4) Release de la app

El APK de release solo sale de `.github/workflows/android-release.yml` (D-31), al empujar un tag `vX.Y.Z-beta.N`, `vX.Y.Z-rc.N` o `vX.Y.Z` (N de 1 a 19; un `-alpha.N` no compila APK). Comprueba que el tag lo firma una llave de `allowed_signers` (`scripts/verify-tag.sh`), corre los tests, firma el APK con la llave del entorno `release`, comprueba su huella, que no lleve claves privadas de Stellar ni tokens secretos de Mapbox y que hable con los contratos de `deployments.json` y `deployments.pocket.json`, y crea un **Release en borrador** con el APK, su `.sha256`, el SBOM CycloneDX, el manifiesto y las direcciones de los contratos, sus vectores y la atestación de procedencia. Publicarlo es a mano.

- **Notas**: las escribe `scripts/release_notes.py` con el archivo de notas de la versión del tag, que tiene que estar en `main` antes del tag: para la 0.6.0, [`docs/notas-0.6.0.md`](docs/notas-0.6.0.md).

- **Versión**: `versionName` es el tag sin la `v` (variable `RAIZ_VERSION_TAG`); `versionCode` = mayor × 1 000 000 + menor × 10 000 + parche × 100 + etapa (beta N: 20 + N; rc N: 60 + N; final: 99), así que beta < rc < final. Sin la variable el build es `0.6.0-dev`, por debajo de la primera beta.
- **Firma**: un release solo se firma con `RAIZ_KEYSTORE_FILE` (ruta del keystore), `RAIZ_KEYSTORE_PASSWORD`, `RAIZ_KEY_ALIAS` y `RAIZ_KEY_PASSWORD`; sin ellas, `assembleRelease` falla, y nunca usa la clave debug. El debug y los tests no las necesitan.

**La llave** la crea una vez el dueño del proyecto, en su equipo y fuera del repo, y la respalda fuera del equipo (D-30): sin ella ninguna versión nueva se instala encima de la anterior.

```bash
keytool -genkeypair -keystore raiz-release.jks -storetype PKCS12 -alias raiz-release \
  -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=RAIZ, O=Protocolo RAIZ"
keytool -list -v -keystore raiz-release.jks -alias raiz-release   # la línea "SHA256:" es la huella
base64 -w0 raiz-release.jks                                       # el valor de RAIZ_KEYSTORE_BASE64
```

En PKCS12 la llave lleva la contraseña del keystore: `RAIZ_KEY_PASSWORD` es la misma que `RAIZ_KEYSTORE_PASSWORD`.

**La huella declarada**: la línea `SHA256:` de `keytool -list -v` se anota tal cual (mayúsculas y dos puntos) en [`android/signing-cert.sha256`](android/signing-cert.sha256), en `main` y por un pull request. Es la de la llave con la que se firma la 0.5.0; sin ninguna, `android-release.yml` no compila y `verify-apk` falla.

**El entorno `release`** (Settings → Environments), limitado a los tags: en *Deployment branches and tags*, *Selected branches and tags* con una regla de tag `v*`.

| Tipo | Nombre | Valor |
|---|---|---|
| Secreto | `RAIZ_KEYSTORE_BASE64` | el keystore en base64 |
| Secreto | `RAIZ_KEYSTORE_PASSWORD` y `RAIZ_KEY_PASSWORD` | su contraseña |
| Secreto | `RAIZ_KEY_ALIAS` | `raiz-release` |
| Variable | `RAIZ_SIGNING_SHA256` | la huella SHA-256 de `keytool -list -v`, con o sin dos puntos: tiene que ser la de `android/signing-cert.sha256`, y si el APK sale con otra, el workflow falla |
| Variable | `RAIZ_MAPBOX_TOKEN` | el token público `pk.…` de Mapbox |
| Variable | `RAIZ_PASSKEY_RP_ID` | el dominio de las passkeys |
| Variable | `RAIZ_RECEIPT_KEYS` | las claves públicas con que el relayer firma los recibos de los pagos sin señal, una por línea: tienen que ser las de [`pocket-receipt-keys.txt`](android/app/src/main/assets/pocket-receipt-keys.txt), que van dentro del APK. Al cambiar de clave se ponen las dos mientras queden bolsillos con recibos de la anterior |

**`assetlinks.json`**: antes del primer release, la huella nueva (con dos puntos, como la da keytool) se añade a `sha256_cert_fingerprints` junto a la anterior, en el `assetlinks.json` del dominio de `RAIZ_PASSKEY_RP_ID`. Las passkeys dependen del dominio, no de la firma: siguen valiendo si el dominio autoriza la huella nueva (D-30). `verify-apk` comprueba que `https://raizapp.xyz/.well-known/assetlinks.json` la autoriza.

**Cómo se comprueba un Release**: al publicarlo, [`verify-apk.yml`](.github/workflows/verify-apk.yml) hace ocho comprobaciones y deja una línea por cada una en el resumen de la ejecución: la procedencia (la atestación es de este repositorio, de `android-release.yml` y de ese tag), el tag firmado, el SHA-256 publicado, que no haya secretos, la firma (la huella declarada, autorizada en `assetlinks.json`), los lockfiles, el SBOM con el SDK de Stellar y una prueba de humo en un emulador, que guarda la captura y el registro. Una comprobación que no se pudo hacer cuenta como fallida. Un Release anterior a la 0.5.0 solo pasa la búsqueda de secretos, y el resumen dice por qué. Se lanza también a mano con el tag (Actions → verify-apk → *Run workflow*). Qué mira cada una y cómo repetirlas en local: [`docs/release.md`](docs/release.md#el-apk-android-release-y-verify-apk).

**De 0.4.0 a 0.5.0** (D-30): la 0.4.0 se firmó con una clave debug y la 0.5.0 con la llave de release, así que Android no instala la 0.5.0 encima: hay que desinstalar la 0.4.0. Desinstalar borra lo que la app guarda en el teléfono, la wallet incluida. Una wallet de frase semilla se recupera con las 12 palabras que se apuntaron al crearla, porque la app no las vuelve a enseñar; una de passkey, con la misma passkey.

---

## 7. Seguridad 🔐

- **La app no lleva ninguna credencial del proyecto.** Las altas y las credenciales las firma el relayer; la app solo firma con claves creadas en el teléfono de la persona. Cada APK publicado se revisa: `python3 scripts/verify_apk_no_secrets.py <apk>`.
- **La frase semilla** se guarda cifrada con una clave del Android Keystore, fuera de las copias de seguridad, y sus pantallas no se pueden capturar ni grabar.
- **Bloqueo opcional** con huella, rostro o PIN: al abrir la app y antes de confirmar un pago. Desde la versión que sigue a la 0.6.0-beta.1, también para apagarlo, y se puede encender en Android 9 y 10.
- **La clave del admin** de los contratos está fuera de línea: nunca en CI ni en el relayer. Quien la tenga puede cambiar el código de los contratos.
- **Quién puede hacer qué**, función por función, y qué pasa si alguien toma el relayer: [docs/contracts/roles.md](docs/contracts/roles.md).
- **Quién puede atacar y hasta dónde llega**, con el test de cada promesa: [docs/threat-model.md](docs/threat-model.md).
- **Qué datos se guardan**, dónde, cuánto duran y cómo se borran: [docs/data-inventory.md](docs/data-inventory.md).

Lo que RAÍZ **no** hace ni garantiza está en [docs/limits.md](docs/limits.md) ([in English](docs/limits.en.md)). Para reportar una vulnerabilidad: [SECURITY.md](SECURITY.md).

### Lo que conviene saber del pago sin señal

La app lo enseña con las mismas palabras desde la versión que sigue a la 0.6.0-beta.1. Se abre desde «Pagar sin señal», «Mis cobros» y el Perfil. Los demás límites del pago sin señal están en [docs/limits.md](docs/limits.md#el-pago-sin-señal).

<!-- Desde aquí escribe scripts/sync_risks.py (es): no se edita a mano. -->

- **Es una prueba, no dinero real.** RAÍZ funciona en la red de pruebas de Stellar y nadie ha auditado su seguridad. Quien administra el contrato que guarda el dinero separado puede cambiar sus reglas en cualquier momento.
- **No es un pago privado.** Cualquiera puede ver en la red qué cuenta separó el dinero y qué comercios lo cobraron, cuánto y cuándo. No se puede borrar.

**Si pagas**

- **El dinero que separas queda bloqueado.** Solo sirve para pagar sin señal. Lo que sobre lo recuperas unos tres días después, con un botón, y antes no se puede. No desinstales la app mientras tanto.
- **Un pago firmado no se puede anular.** Vale hasta que acabe su plazo. Si el comercio dice que no le salió, enséñale el mismo QR, que está en Mis sobres: no se cobra dos veces. Si le firmas otro, puede cobrar los dos.
- **Con tu teléfono desbloqueado, otra persona puede pagar.** Puede gastar el dinero que tengas separado. Enciende el bloqueo biométrico en Perfil: cada pago pedirá tu huella, tu rostro o tu PIN.

**Si cobras**

- **Hasta que veas «Cobrado», es una promesa.** Si el pago no llega a la red antes de su plazo, ya no vale, y quien pagó recupera su dinero. Abre la app con internet cuanto antes. Lo que arriesgas es la suma de lo que has aceptado y aún no se ha cobrado.
- **Sin señal no se sabe si un pago ya se usó.** El mismo QR se puede enseñar en dos cajas tuyas, y solo se cobra una vez. En el nivel A, el hardware del teléfono que paga impide firmar otro pago con la misma llave. En el nivel B lo controla Android: un teléfono modificado podría firmar dos, y solo se paga el primero que llegue a la red.
- **El recibo de RAÍZ no confirma el pago.** Dice lo que RAÍZ vio al firmarlo: que el dinero estaba separado, y el nivel del teléfono. Puede ser viejo. Y podría ser falso si alguien robara la clave de RAÍZ, o la de un fabricante de teléfonos. Con internet, la app mira la red.

<!-- Hasta aquí escribe scripts/sync_risks.py. -->

### Offline payments: good to know

The app shows this in the same words, starting with the version after 0.6.0-beta.1. It opens from “Pay offline”, “My charges” and the Profile. The other limits of offline payments are in [docs/limits.en.md](docs/limits.en.md#offline-payments).

<!-- Desde aquí escribe scripts/sync_risks.py (en): no se edita a mano. -->

- **This is a test, not real money.** RAÍZ runs on Stellar's test network, and nobody has audited its security. Whoever administers the contract that holds the money set aside can change its rules at any time.
- **It isn't a private payment.** Anyone can see on the network which account set the money aside and which merchants collected it, how much and when. It can't be erased.

**If you're paying**

- **The money you set aside is locked.** You can only use it to pay offline. About three days later you can take back what's left, with a button, and not before. Don't uninstall the app until then.
- **A signed payment can't be cancelled.** It's good until its deadline. If the merchant says it didn't work, show them the same QR, in My envelopes: it can't be collected twice. If you sign another one, they can collect both.
- **With your phone unlocked, someone else can pay.** They can spend the money you've set aside. Turn on the biometric lock in Profile: every payment will ask for your fingerprint, face or PIN.

**If you're collecting**

- **Until you see “Collected”, it's a promise.** If the payment doesn't reach the network by its deadline, it's worth nothing and the payer gets the money back. Open the app with internet as soon as you can. What you risk is the total you've accepted that hasn't been collected yet.
- **Offline, you can't tell if a payment was already used.** The same QR can be shown at two of your tills, and it's collected only once. At level A, the paying phone's hardware won't sign another payment with the same key. At level B Android is in charge of that: a modified phone could sign two, and only the first to reach the network gets paid.
- **RAÍZ's receipt doesn't confirm the payment.** It says what RAÍZ saw when signing it: that the money was set aside, and the phone's level. It can be old. And it could be false if someone stole RAÍZ's key, or a phone maker's. With internet, the app checks the network.

<!-- Hasta aquí escribe scripts/sync_risks.py. -->

---

## 8. Estado y roadmap 📍

- **SOW Instaward** (sep–oct 2026), cerrado: el relayer sacó la clave del admin del APK, cada ejecución del fondo enlaza a su transacción y la app deposita con SEP-10 y SEP-24. [Evidencia](docs/evidencia_sow/README.md).
- **SOW 2** (dic 2026): contratos v2 con credenciales por invitación, aporte que se puede apagar, eventos sin la dirección de quien paga, consentimiento de comercios, app en dos idiomas, y despliegues y versiones que cualquiera puede comprobar. [Evidencia](EVIDENCE.md).
- **SOW 3**, en curso: pagar sin señal. El contrato `pocket` ya está en testnet, con [su especificación](docs/protocol/pocket-envelope-v1.md) y [su informe](evidence/s3/d1/REPORT.md). El relayer firma los recibos y cobra los sobres desde su versión 0.6.0. La app paga y cobra sin señal desde la 0.6.0-beta.1, probada [entre un teléfono y una tableta en modo avión](evidence/s3/d3/device/README.md). El [modelo de amenazas](docs/threat-model.md) lleva el test de cada promesa. Faltan las mediciones y la versión candidata. La prueba de cada entregable, en [EVIDENCE.md](EVIDENCE.md#sow-3).

El roadmap a largo plazo es **F1–F6**, en la propuesta de protocolo de ahorro ([`docs/NuevaPropuesta/`](docs/NuevaPropuesta)): **F1** Blend directo ✅ → **F2** Cadena de Barrio (círculos de ahorro) → **F3** custodia de enjambre y atestación vecinal → **F4** metas, retos y sorteo → **F5** enjambre frontera → **F6** voto secreto.

Antes de mainnet hacen falta, como mínimo:

- una auditoría de seguridad;
- que el admin no dependa de una sola clave;
- una forma de comprobar la residencia que no dependa de quien reparte las invitaciones;
- un anchor real, con retiro y cotización;
- autenticar las peticiones al relayer con la wallet de cada persona.

---

## 9. Estructura del repositorio 🗂️

```text
Protocolo_Raiz/
├── contracts/        # los contratos, la biblioteca raiz-common y los vectores de prueba
├── android/          # la app
├── tools/            # evidence (desplegar y verificar), ttl, metric, seed, acceptance y pocket-vectors
├── scripts/          # firma de versiones, revisión del APK, evidencia del teléfono; y los scripts de v1
├── docs/             # documentación; docs/README.md es el índice
├── evidence/         # la evidencia por entregable, de la que sale EVIDENCE.md
├── landing/          # raizapp.xyz (se publica en un repositorio aparte)
├── deployments.json  # direcciones de los contratos vigentes; la de pocket, en deployments.pocket.json
└── manifest.json     # de qué commit salieron y la huella de cada Wasm
```

Cómo contribuir: [CONTRIBUTING.md](CONTRIBUTING.md). Cómo se firma, se publica y se comprueba una versión: [docs/release.md](docs/release.md).

## Licencia

Apache 2.0: ver [LICENSE](LICENSE) y [NOTICE](NOTICE). Las versiones 0.4.0 y anteriores se publicaron bajo MIT.

---

> **"2 % de cada pago, gobernado por el barrio, verificable en la cadena."** 🌱
