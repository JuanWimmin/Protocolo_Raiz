# CLAUDE.md — Proyecto RAÍZ

> Guía corta para orientarse y no romper nada. Describe la **versión 2**. Manda el código, y lo explica [`docs/README.md`](docs/README.md), que también dice qué documentos son históricos.
> Si este archivo y el código no coinciden, gana el código: avisa y propón la corrección.

## Qué es RAÍZ

Una red de pagos a comercios sobre **Stellar**. Quien paga puede añadir un **aporte del 2 %** para el fondo del territorio, y los residentes con credencial votan en qué se gasta.

**Flujo central:** el pagador paga el precio completo al comercio, y el aporte, si lo deja encendido, va al fondo → un residente propone un gasto → los residentes votan → al cerrar, cualquiera pide a la tesorería que pague → Transparencia lo enseña todo.

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.** Ese aviso va en la app, en el README y en cada Release: no lo quites.

## Los dos repositorios

| Repositorio | Qué tiene |
|---|---|
| `Protocolo_Raiz` (este) | Los contratos, la app de Android, las herramientas, la landing y la documentación |
| [`raiz-relayer`](https://github.com/JuanWimmin/raiz-relayer) | El servicio (TypeScript, Fastify) que firma por quien opera: registra comercios, emite credenciales con un código de invitación y reparte USDC de prueba. Guarda un diario y un índice de eventos en SQLite |

```
contracts/      5 contratos de v2, pocket (pago diferido) y raiz-common (biblioteca); vectors/, key-classes.json
android/        la app: Kotlin, Compose, Hilt. data/ habla con la red; ui/ son las pantallas
tools/          evidence (despliegue), ttl, metric, seed, acceptance (índice de evidencia) y pocket-vectors. Node 24
scripts/        verificadores (APK, tag, documentos, textos) y evidencia del teléfono. deploy_testnet.sh y seed_testnet.sh son de la v1
docs/           la documentación. docs/contracts/ es la referencia de los contratos
evidence/       la evidencia por entregable; de index.json salen EVIDENCE.md y EVIDENCE.en.md
fixtures/       el territorio de muestra, La Candelaria
landing/        copia de raizapp.xyz. La que se publica, a mano, es la del repositorio JuanWimmin.github.io, con dos páginas más y los videos: no copies esta encima
deployments.json, manifest.json   el despliegue de v2. deployments.v1.json es el de la v1; deployments.pocket.json, el de pocket
```

## Qué leer según lo que vayas a tocar

- **Los contratos:** [`docs/contracts/reference.md`](docs/contracts/reference.md) (cada función, evento y error), [`keys.md`](docs/contracts/keys.md) (qué guardan y cuánto vive), [`roles.md`](docs/contracts/roles.md) (admin, operador y `upgrade`).
- **El pago diferido, sin señal:** [`docs/protocol/pocket-envelope-v1.md`](docs/protocol/pocket-envelope-v1.md), la especificación común del contrato `pocket`, la app y el relayer.
- **La app:** [`docs/architecture.md`](docs/architecture.md) y [`docs/data-inventory.md`](docs/data-inventory.md).
- **El relayer:** su repositorio. [`docs/relayer-api.md`](docs/relayer-api.md) es una copia fijada.
- **Cualquier cosa:** [`CONTRIBUTING.md`](CONTRIBUTING.md), [`docs/limits.md`](docs/limits.md) y [`docs/threat-model.md`](docs/threat-model.md).

## Convenciones críticas

### Vocabulario de v2

Territorio, comercio, pagador, aporte, credencial, operador. No "barrio", "turista", "Tip Barrio" ni "soulbound" en textos nuevos: lo vigila un test de la app.

### Montos

- Siempre en stroops: `i128` en Rust, `Long` en Kotlin. 1 USDC = 10 000 000. Nunca floats para calcular ni para firmar.
- Para enseñarlos, `UsdcFormat` (en `ui/i18n`): cada idioma tiene su separador.

### El aporte

- `aporte = piso(precio × 200 / 10 000)`. El comercio recibe el precio completo. No hay comisión.
- **En el pago normal, con señal, la app no lo calcula.** Lo pregunta al contrato, lo enseña y firma exactamente eso. Lo prueba `ContributionBindingTest`.
- **En el pago con un sobre lo calcula, solo para enseñarlo**, porque se firma sin señal y no hay a quién preguntar. Lo hace una única función que no usa nada más, y la pantalla lo dice. El sobre firma el monto y el sí o no, nunca la cifra: la pone el contrato al cobrar, y desde entonces la app enseña esa. Lo prueba `ContributionTest`.
- Antes de abrir un bolsillo, la app comprueba con los dos contratos que su cuenta da lo mismo. Si no, no lo abre.
- El porcentaje no se cambia en ningún contrato mientras haya bolsillos abiertos.
- Da un punto por cada 100 000 stroops. Los puntos no se transfieren, y solo los suma el Pool. Los de un sobre van al contrato `pocket`, no a la persona.

### Identificadores y ubicación

- `territory_id`: `SHA-256("raiz/territory/<slug>")`, 32 bytes; en Kotlin, 64 caracteres hex.
- Coordenadas en milésimas de grado (`lat_e3`, `lng_e3`): una celda de unos 111 m. La calcula el teléfono, y al relayer y a la cadena solo va la celda, nunca el punto exacto.

### Votación

- Una credencial por dirección, que no se transfiere. Una persona, un voto por propuesta.
- El censo se fija al crear la propuesta. Quórum del 30 % de ese censo y más votos a favor que en contra. De 3 a 14 días.
- Quien recibió su credencial después de crearse la propuesta no puede votarla.

### Errores y eventos

- Cada contrato numera sus errores en su centena: Pool 1xx, Governance 2xx, Treasury 3xx, Rewards 4xx, adaptador 5xx, `pocket` 6xx.
- Ningún evento de RAÍZ lleva la dirección de quien paga. La app tampoco la busca en la red: los recibos viven en el teléfono. Quién abrió un bolsillo lo lee solo para saber si es suyo.

### La app

- Cada texto visible va en `res/values` (inglés) y `res/values-es` (español). Lo revisa `scripts/check_ui_literals.py`.
- Los riesgos del pago sin señal (`strings_risks.xml`) se repiten en el README y en los límites con las mismas palabras. Se cambian en la app y se copian con `python3 -I scripts/sync_risks.py`.
- Un fallo de la capa de datos llega a la pantalla como `RaizErrorCode`, y la pantalla lo traduce.
- **La rama passkey nunca usa `WalletManager.currentKeyPair()`**: es la clave de la frase semilla, otra cuenta.
- Las pantallas con la frase semilla no se pueden capturar (`SecureWindow`). El registro no escribe direcciones enteras.
- Las dependencias están bloqueadas. Para cambiar una, desde `android/`: `bash ./gradlew dependencies :app:dependencies :buildSrc:dependencies --write-locks --no-configuration-cache`.

### Paleta (no negociable)

| Color | Hex | Uso |
|---|---|---|
| Negro principal | `#1a1a1a` | Tarjetas primarias, saldo |
| Amarillo | `#FBBF24` | Llamada a la acción principal |
| Púrpura | `#534AB7` | Acentos secundarios |
| Verde | `#0F6E56` | Aporte, estados de éxito |
| Fondo | `#FAFAF7` | Fondo general |

## Comandos

```bash
# Contratos: compila los Wasm y corre todos los tests, como CI
cd contracts && bash scripts/test.sh
cargo test -p pool                                        # uno solo

# App: JDK 17 y el SDK de Android
cd android && bash ./gradlew :app:testDebugUnitTest :app:lintDebug

# Herramientas (en tools/<nombre>)
npm ci --ignore-scripts && npm run typecheck && npm test

# Documentos e índice de evidencia
python3 scripts/check_docs.py
cd tools/acceptance && node src/cli.ts check
```

El Wasm se compila con la CLI de Stellar 30 o posterior, desde `contracts/`: `stellar contract build --locked --out-dir target/wasm`. Sin `--out-dir` sale sin optimizar, con otro hash. Nunca con `cargo build --target wasm32-unknown-unknown`: Soroban rechaza lo que emite.

## Cómo entra un cambio

- Un PR por cambio contra `main`, con squash y el CI en verde. Nadie empuja directo a `main`.
- Primero el test, después el código. En el PR, una sección "Lo que no se probó".
- Comentarios y documentación en español; identificadores en inglés.

**Lo que solo hace una persona:** firmar y empujar los tags, publicar los Releases, crear llaves y tocar los ajustes y los secretos de GitHub y de Fly. [`docs/release.md`](docs/release.md) y [`docs/deployment.md`](docs/deployment.md) lo explican. Un Release publicado no se puede cambiar.

## Lo que NO hacer

- ❌ Inventar campos en los structs. Si falta algo, **propónlo** y actualiza la referencia antes.
- ❌ Crear archivos .md de planificación o decisiones a menos que el usuario lo pida.
- ❌ Cambiar la paleta o el flujo de las pantallas sin avisar: ya están aprobados.
- ❌ Implementar `transfer()` en Governance. La credencial no se transfiere.
- ❌ Llamar a Blend directamente desde Pool. SIEMPRE vía la interfaz `YieldAdapter`.
- ❌ Escribir `pk.*` o `sk.*` de Mapbox en el repositorio. El `pk.*` va en `android/local.properties` (`mapbox.access.token`); el `sk.*`, en `~/.gradle/gradle.properties`.
- ❌ Meter un secreto en el repositorio, en los logs, en los fixtures o en las capturas. La clave del admin de v2 nunca entra en CI ni en el relayer.
- ❌ Versionar o publicar una grabación sin mirarla. Las del formulario del anchor pasan antes por `scripts/mask_video_autofill.py`: el teclado enseña datos personales.

## Decisiones tomadas (no volver a discutir)

1. Mapas: **Mapbox**, no Google Maps.
2. SDK de Stellar en la app: **kmp-stellar-sdk, de Soneso**.
3. Wallet: **passkey, con frase semilla como alternativa**.
4. Imágenes de los premios: una referencia de texto, sin IPFS por ahora.
5. El aporte es el 2 %, fijo en el contrato. Cambiarlo exige actualizarlo.

## Trampas conocidas

- **TTL.** Lo que guarda un contrato vence, y leerlo no lo alarga. Los contratos de v2 alargan lo que se usa; lo demás, `tools/ttl` ([`docs/ttl.md`](docs/ttl.md)). Lo vencido se archiva, no se pierde: la app lo lee igual, y lo restaura la siguiente transacción que lo toque, que cuesta más. La app de v1 no puede leerlo: falla con "Signer required for write call".
- **Una wallet passkey es un contrato de su dueño** y nace con 7 días de vida. RAÍZ no se la alarga.
- **`getEvents`.** El RPC guarda unos 7 días. Recorre unos 10 000 ledgers por llamada y devuelve cursor aunque la página venga vacía: se sigue hasta que deje de avanzar.
- **Testnet se reinicia** unas pocas veces al año y borra todo. La evidencia archivada se comprueba sin red.
- **El depósito con el anchor de prueba depende de terceros:** que el anchor tenga USDC y que el pool de conversión esté equilibrado. Antes de una demo, `node scripts/rebalance_anchor_pool.js` lo mira sin cambiar nada; con `--apply` lo reequilibra.
- **El USDC del fondo es el de prueba de Blend**, no el del anchor. La app convierte uno en otro al depositar.
- **Kotlin, KSP y Hilt van juntos:** Kotlin 2.1.21, KSP 2.1.21-2.0.2 y Hilt 2.56. Si sube uno, suben los tres.
- **Algunos teléfonos rechazan el certificado de `*.stellar.org`.** Pasó en un Vivo V2110 con Android 13: prueba antes en otro. En esos mismos Vivo, los logs no salen sin `adb shell setprop log.tag.RAIZ VERBOSE`.
- **En testnet, las ráfagas fallan.** Los envíos y los despliegues se reintentan: "Contract not found" recién desplegado suele ser propagación.

## La versión 1, que sigue en la red

La usa quien tenga la app 0.4.0. Sus contratos están en [`deployments.v1.json`](deployments.v1.json), y su historia, en [`docs/evidencia_sow/README.md`](docs/evidencia_sow/README.md).

- **No se toca.** Su relayer es la app de Fly `raiz-relayer`, que se queda en la 0.3.1. No despliegues ahí el `main` de raiz-relayer.
- **La clave maestra de su cuenta admin está filtrada** desde el APK 0.1.0, y por eso tiene peso 0. NUNCA volver a darle peso. Firma otra clave, `raiz-admin-signer`: si se pierde, se pierde el admin de v1.
- Sus contratos no alargan el TTL. Las propuestas 5 a 8 vencen a fin de diciembre de 2026, y los contratos, hacia el 21 de enero de 2027.

## El comando de `.claude/`

`/test-contracts` compila los Wasm y corre todos los tests de los contratos. Para desplegar y sembrar no hay ninguno: son los workflows `deploy-testnet`, `deploy-pocket` y `seed-territory`, y los lanza una persona.
