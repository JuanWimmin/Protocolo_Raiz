<!-- Generado de evidence/index.json por tools/acceptance (`node src/cli.ts render`). No se edita a mano. -->

# Evidencia de RAÍZ

[English](EVIDENCE.en.md)

> Solo testnet, sin auditoría, no apta para dinero real.

Una fila por cada verificación de la tabla de aceptación de cada SOW (sección 6.1). Las filas «Automática» las vuelve a comprobar el CI con las órdenes que están debajo de cada tabla. Las filas «Persona» hay que mirarlas.

## SOW 2

### E1 · Estado durable del relayer y residencia por código de invitación

Repositorio [JuanWimmin/raiz-relayer](https://github.com/JuanWimmin/raiz-relayer) · versión [`v0.4.0`](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.4.0) · commit [`aed197e02c4694351f30f71f8d2cb6e7bf2ac507`](https://github.com/JuanWimmin/raiz-relayer/commit/aed197e02c4694351f30f71f8d2cb6e7bf2ac507)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| E1.1 | El tag firmado resuelve al SHA del commit | [Release `v0.4.0`](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.4.0)<br>[Run de `release`](https://github.com/JuanWimmin/raiz-relayer/actions/runs/49982503356) | Automática |
| E1.2 | El CI del commit está en verde: tipos, tests y construcción de la imagen | [Run de `ci`](https://github.com/JuanWimmin/raiz-relayer/actions/runs/48396322478) | Automática |
| E1.3 | Cada afirmación del modelo de amenazas tiene un test nombrado que pasa, incluidos los cuatro de durabilidad | [Modelo de amenazas, con sus afirmaciones](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/docs/threat-model.md)<br>[Informe de afirmaciones, con el test de cada una](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.4.0/claims-report.json)<br>[Resultados de los tests, en JUnit](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.4.0/junit.xml) | Automática |
| E1.4 | El arranque con Compose contra testnet está en verde | [Run de `compose-boot`](https://github.com/JuanWimmin/raiz-relayer/actions/runs/48396322452)<br>[Archivo de Compose](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/compose.yaml)<br>[Interfaz de despliegue](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/docs/deployment.md) | Automática |
| E1.5 | La imagen de contenedor está publicada con su digest y su procedencia | [Imagen `ghcr.io/juanwimmin/raiz-relayer`](https://github.com/JuanWimmin/raiz-relayer/pkgs/container/raiz-relayer)<br>[Digest y SBOM en el Release](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.4.0) | Automática |
| E1.6 | Una credencial emitida en testnet con un código canjeado *(complementaria)* | [Transacción que emite la credencial](https://stellar.expert/explorer/testnet/tx/8f8b8458cf6c058949c9c67e4f712eb84fdc23196d87b023e5de6206fd9e165d)<br>[Run que canjeó el código, con la imagen publicada](https://github.com/JuanWimmin/raiz-relayer/actions/runs/49982503356) | Automática |
| E1.7 | Licencia, avisos, política de seguridad y build reproducible en `main` de los dos repositorios | [Relayer: LICENSE](https://github.com/JuanWimmin/raiz-relayer/blob/main/LICENSE)<br>[NOTICE](https://github.com/JuanWimmin/raiz-relayer/blob/main/NOTICE)<br>[SECURITY.md](https://github.com/JuanWimmin/raiz-relayer/blob/main/SECURITY.md)<br>[Build reproducible](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/build.md)<br>[App y contratos: LICENSE](LICENSE)<br>[NOTICE](NOTICE)<br>[SECURITY.md](SECURITY.md) | Automática: los enlaces abren |

<details>
<summary>Órdenes para repetirlo</summary>

**E1.1**, desde `raiz-relayer`:

```bash
bash scripts/verify-tag.sh v0.4.0
```

Resultado esperado: lo firma una llave de `allowed_signers` y apunta a ese commit de `main` (`aed197e02c4694351f30f71f8d2cb6e7bf2ac507`)

**E1.2**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 48396322478 --workflow ci.yml --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507 --job 'typecheck + test' --job 'docker build'
```

Resultado esperado: el run está en verde y es de ese commit

**E1.3**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts claims --repo JuanWimmin/raiz-relayer --tag v0.4.0 --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507
```

Resultado esperado: cada afirmación del modelo de ese commit tiene un test que pasó

**E1.4**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 48396322452 --workflow compose-boot.yml --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507 --job 'arranque con Compose (testnet, sin secretos)'
```

Resultado esperado: el run está en verde y es de ese commit

**E1.5**, desde `raiz-relayer`:

```bash
gh attestation verify oci://ghcr.io/juanwimmin/raiz-relayer@sha256:d66c25bdd2db4df85574d5dfdb8234d6af23ab8edf42480800dde2703f960427 --repo JuanWimmin/raiz-relayer --signer-workflow JuanWimmin/raiz-relayer/.github/workflows/release.yml --source-ref refs/tags/v0.4.0
```

Resultado esperado: ese digest lo construyó el workflow `release` desde el tag

**E1.5**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/raiz-relayer --tag v0.4.0
```

Resultado esperado: el Release está publicado, es inmutable y sus adjuntos tienen los SHA-256 que publica

**E1.6**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 8f8b8458cf6c058949c9c67e4f712eb84fdc23196d87b023e5de6206fd9e165d
```

Resultado esperado: está en testnet y salió bien

</details>

### E2 · Contratos v2

Repositorio [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · versión [`v0.5.0-alpha.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-alpha.1) · commit [`a8cf664bb601bb912b1e3e5ac2107562a210f844`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/a8cf664bb601bb912b1e3e5ac2107562a210f844)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| E2.1 | El tag firmado resuelve al SHA del commit | [Release `v0.5.0-alpha.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-alpha.1)<br>[Run de `release`](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/49982595949) | Automática |
| E2.2 | El manifiesto y `deployments.json` están en su ruta, con los IDs de los contratos v2 | [Manifiesto](manifest.json)<br>[`deployments.json`](deployments.json)<br>[Informe del despliegue](evidence/e2/REPORT.md) | Automática |
| E2.3 | El CI está en verde: vectores del pago, atadura del aporte, revocación, actualización y TTL | [Run de `contracts`](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/49982026750)<br>[Run de `evidence`, que recompila los Wasm](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/49982026713)<br>[Los vectores](contracts/vectors) | Automática |
| E2.4 | Dos pagos en testnet, sin aporte y con el 2 %: el comercio recibe P y el fondo recibe c, en los eventos y en los saldos | [Los dos pagos, con sus eventos y sus saldos](evidence/e2/REPORT.md)<br>[Pago con el 2 %](https://stellar.expert/explorer/testnet/tx/9f02fee8dd2be3db099c86ffb316f45f1cdc2e14a99dfcb7e1c584f86df6da6c)<br>[Pago sin aporte](https://stellar.expert/explorer/testnet/tx/8f200af1757cc0d5e66b09ab650c5dd169b97777ab18459ae4dfb662b553b60d) | Automática |
| E2.5 | Cada clave de almacenamiento está enumerada con su durabilidad y su ciclo de vida | [Claves y TTL](docs/contracts/keys.md)<br>[Clases que declara el código](contracts/key-classes.json) | Automática: los enlaces abren |

**Contratos en testnet** (`Test SDF Network ; September 2015`):

- pool: [`CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N`](https://stellar.expert/explorer/testnet/contract/CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N)
- governance: [`CAH4G6PX3GIKUJ5XQ3XOCQ5SV4VL4VFFUQXPDESCDIU5MQDWSAESFYVS`](https://stellar.expert/explorer/testnet/contract/CAH4G6PX3GIKUJ5XQ3XOCQ5SV4VL4VFFUQXPDESCDIU5MQDWSAESFYVS)
- treasury: [`CC5KGCOMIRC4CM5V4BBOAEJ2D2W4A3WQNI7KUZPMTTYKC436XJZVRAUA`](https://stellar.expert/explorer/testnet/contract/CC5KGCOMIRC4CM5V4BBOAEJ2D2W4A3WQNI7KUZPMTTYKC436XJZVRAUA)
- rewards: [`CAVS33D7LB56FXQBHMVLNKSOKMZBOTHNFC2QXGXWNJXPE2OSKJXHULWQ`](https://stellar.expert/explorer/testnet/contract/CAVS33D7LB56FXQBHMVLNKSOKMZBOTHNFC2QXGXWNJXPE2OSKJXHULWQ)
- yield_adapter: [`CACGUKZJXGLKJGUHAIVIP24MCK3AH56G5RRXXNHP6WKUQNV4454G5QRX`](https://stellar.expert/explorer/testnet/contract/CACGUKZJXGLKJGUHAIVIP24MCK3AH56G5RRXXNHP6WKUQNV4454G5QRX)

<details>
<summary>Órdenes para repetirlo</summary>

**E2.1**, desde `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.5.0-alpha.1
```

Resultado esperado: lo firma una llave de `allowed_signers`, apunta a ese commit de `main` y es la versión de los dos JSON (`a8cf664bb601bb912b1e3e5ac2107562a210f844`)

**E2.1**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.5.0-alpha.1
```

Resultado esperado: el Release está publicado, es inmutable y sus adjuntos tienen los SHA-256 que publica

**E2.2**, desde `Protocolo_Raiz/tools/evidence`:

```bash
node src/cli.ts verify --check
```

Resultado esperado: los IDs salen del desplegador y su salt, y los hashes, de los bytes de cada Wasm; sin red (`todo cuadra`)

**E2.3**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 49982026750 --workflow contracts.yml --commit a8cf664bb601bb912b1e3e5ac2107562a210f844 --job test --job 'wasm (tamaño y SHA-256)'
```

Resultado esperado: el run está en verde y es de ese commit

**E2.3**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 49982026713 --workflow evidence.yml --commit a8cf664bb601bb912b1e3e5ac2107562a210f844 --job evidence --job verify-build
```

Resultado esperado: los Wasm desplegados salen del código de ese commit

**E2.4**, desde `Protocolo_Raiz/tools/evidence`:

```bash
node src/cli.ts verify --check
```

Resultado esperado: P y c se recalculan desde las transacciones archivadas, en los eventos y en los saldos; sin red (`todo cuadra`)

**E2.4**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 9f02fee8dd2be3db099c86ffb316f45f1cdc2e14a99dfcb7e1c584f86df6da6c 8f200af1757cc0d5e66b09ab650c5dd169b97777ab18459ae4dfb662b553b60d
```

Resultado esperado: las dos están en testnet y salieron bien

</details>

### E3 · App lista para territorio

Repositorio [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · versión [`v0.5.0-beta.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-beta.1) · commit [`57d41a824d27ee029e9e4aececcc35aafb2a140a`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/57d41a824d27ee029e9e4aececcc35aafb2a140a)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| E3.1 | El tag firmado resuelve al SHA del commit | [Release `v0.5.0-beta.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-beta.1)<br>[Run de `android-release`: construyó, firmó y atestiguó el APK](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50100447349) | Automática |
| E3.2 | El Release pasa `verify-apk`: procedencia, tag firmado, SHA-256, sin secretos, lockfiles, SBOM, instalación y prueba de humo | [Run de `verify-apk` sobre el Release](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50106392988)<br>[Qué comprueba y cómo se repite](docs/release.md) | Automática |
| E3.3 | El CI está en verde: frontera de privacidad, atadura del aporte y textos en español e inglés | [Run de `android`](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50037829896) | Automática |
| E3.4 | El script de la métrica da, desde la cadena, el mismo valor que el panel | [La métrica archivada: 3 de 6 pagos](evidence/e3/metric/metric.json)<br>[Definición y cómo se recalcula](docs/metric.md)<br>[El script](tools/metric)<br>[Run que la midió en testnet y la comparó con el relayer, de donde lee el panel](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50014801182) | Automática |
| E3.5 | Fixture sintético de La Candelaria y protocolo para incorporar un territorio | [Fixture](fixtures/la-candelaria.testnet.json)<br>[Protocolo de onboarding](docs/onboarding-territorio.md) | Automática: los enlaces abren |
| E3.6 | La app corre en un teléfono físico: modelo, versión de Android, guion, resultados y límites | [El teléfono, el guion, los resultados y los límites](evidence/e3/device/README.md)<br>[Lo que se leyó del teléfono: modelo, Android, APK instalado y firma](evidence/e3/device/device.json) | Automática<br>Persona: lo que se ve en el teléfono solo lo puede mirar alguien |
| E3.7 | Capturas de la invitación, el consentimiento, el control del aporte y el recibo | [Las capturas, por flujo](evidence/e3/device/README.md)<br>[Los archivos](evidence/e3/device/capturas) | Persona: lo que se ve en el teléfono solo lo puede mirar alguien |

<details>
<summary>Órdenes para repetirlo</summary>

**E3.1**, desde `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.5.0-beta.1
```

Resultado esperado: lo firma una llave de `allowed_signers` y apunta a ese commit de `main` (`57d41a824d27ee029e9e4aececcc35aafb2a140a`)

**E3.1**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.5.0-beta.1
```

Resultado esperado: el Release está publicado, es inmutable y sus adjuntos tienen los SHA-256 que publica

**E3.2**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50106392988 --workflow verify-apk.yml --commit 57d41a824d27ee029e9e4aececcc35aafb2a140a --job 'Tests de los verificadores' --job 'Procedencia, tag, SHA-256, secretos, firma y SBOM' --job 'Humo en emulador' --job Lockfiles --job Resumen
```

Resultado esperado: las comprobaciones de `verify-apk` están en verde sobre ese commit

**E3.3**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50037829896 --workflow android.yml --commit 57d41a824d27ee029e9e4aececcc35aafb2a140a --job 'test (tests JVM)' --job 'privacy (frontera de privacidad)' --job 'i18n (textos ES/EN)' --job 'a11y (etiquetas de accesibilidad)'
```

Resultado esperado: el run está en verde y es de ese commit

**E3.4**, desde `Protocolo_Raiz/tools/metric`:

```bash
node src/cli.ts verify --dir ../../evidence/e3/metric/ --deployments ../../deployments.json
```

Resultado esperado: el valor sale otra vez de los eventos archivados, y son del Pool desplegado; sin red

**E3.4**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50014801182 --workflow metric.yml --commit 4468e5e58a7b61ae70b3384ddda752193cbbcad3 --job 'testnet (rango declarado, contra el relayer)'
```

Resultado esperado: el run que la comparó con el relayer está en verde

**E3.6**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx d69972df1fcdb344fde7bd6a805e9bcb65d06ee67d083197357ff9f350869f37 992a790ddee5e754ceb9c03c24dee7534381a532890d451973803f95561e7ad2 0efc581a0aed62d8031230778c29bed37aa1d1e9dab1ab06282e1b7994130edc 473336d1efd8b6004b7f0e634c7aafef65b9feff0c18955b76ef22d0ed3775ef da3939dadc9a4b09bcb52d47fdb53760fb4290a07894bf8d8b5ecff6ac488d64 3a82621352f7b58c0ceccdacfc2aa039eda0ea5fb5704a6f81369b3bb380c5d0 3c5ab27254b80c0e48421a0413ac5ee5473c22c8d5a2bf95b1ebc6d82095c5e7 eee0001c7f4190b96f373192e68fc6a69c466137b5dfc398bc29336d435f591d 1679c00c9f67bbfe5fe6ac0ca6aa7ea81121791b616c9aea3ed14891883a785c
```

Resultado esperado: las transacciones del guion están en testnet y tuvieron éxito

</details>

### E4 · Documentación, herramienta de TTL y versión candidata

Repositorio [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · versión [`v0.5.0-rc.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-rc.1) · commit [`6ae61b64c083825932f052b756cd07ff38c16605`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/6ae61b64c083825932f052b756cd07ff38c16605)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| E4.1 | La documentación está en `main` | [Índice de la documentación](docs/README.md)<br>[Índice en inglés](docs/README.en.md)<br>[Arquitectura, con diagrama](docs/architecture.md)<br>[Referencia de los contratos](docs/contracts/reference.md)<br>[API del relayer](docs/relayer-api.md)<br>[Modelo de amenazas](docs/threat-model.md)<br>[Inventario de datos](docs/data-inventory.md)<br>[Límites de SEP-10 y SEP-24](docs/sep10-sep24-limits.md)<br>[Despliegue y reproducibilidad](docs/deployment.md)<br>[Cómo se incorpora un territorio](docs/onboarding-territorio.md)<br>[Límites](docs/limits.md)<br>[Límites, en inglés](docs/limits.en.md) | Automática |
| E4.2 | El CI de la herramienta de TTL está en verde, incluidos los casos de fallo y la completitud del manifiesto | [Run de `ttl`, en el commit de la beta](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50037830034)<br>[La herramienta y sus pruebas](tools/ttl/README.md) | Automática |
| E4.3 | Su ejecución en testnet tiene transacciones de extensión | [Informe: plan, envío y huellas](evidence/e4/ttl/REPORT.md)<br>[La transacción: 24 entradas hasta 120 días](https://stellar.expert/explorer/testnet/tx/c84c3533a1810a7dc1cc6c04994a653c6c94e4e08e00eca78e32924f720664c3)<br>[Manifiesto de claves](tools/ttl/ttl-manifest.json)<br>[La orden, paso a paso](tools/ttl/README.md)<br>[Run de `ttl-testnet`](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50013691625) | Automática |
| E4.4 | La versión candidata, con su tag firmado y sus notas, pasa `verify-apk` | [Release `v0.5.0-rc.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-rc.1)<br>[Run de `android-release`: construyó, firmó y atestiguó el APK](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50122311552)<br>[Run de `verify-apk` sobre el Release](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50385199958) | Automática |
| E4.5 | La versión candidata pasa la lista de punta a punta en un teléfono: pago, invitación, propuesta, voto y ejecución | [La lista, con la transacción de cada paso](docs/checklist-rc.md)<br>[El teléfono, los resultados y las capturas](evidence/e4/device/README.md)<br>[La ejecución de la propuesta](https://stellar.expert/explorer/testnet/tx/c5fb34abf9d13d5d14718b6bec03c6869e4aeac27b9b4463cefb8e583cc105c1) | Automática<br>Persona: lo que se ve en el teléfono solo lo puede mirar alguien |
| E4.6 | Video de la lista, con subtítulos en español e inglés *(complementaria)* | [El video, de 1 minuto y 44 segundos](evidence/e4/device/lista-de-punta-a-punta.mp4)<br>[Qué se aceleró y qué no sale](evidence/e4/device/README.md) | Persona: un video solo lo puede mirar alguien |

<details>
<summary>Órdenes para repetirlo</summary>

**E4.1**, desde `Protocolo_Raiz`:

```bash
python3 scripts/check_docs.py
```

Resultado esperado: los enlaces, los comandos y los tests que citan los documentos existen (`Documentación: OK`)

**E4.2**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50037830034 --workflow ttl.yml --commit 57d41a824d27ee029e9e4aececcc35aafb2a140a --job ttl
```

Resultado esperado: el run está en verde y es de ese commit

**E4.3**, desde `Protocolo_Raiz/tools/ttl`:

```bash
node src/cli.ts verify --dir ../../evidence/e4/ttl --deployments ../../deployments.json
```

Resultado esperado: el plan, el envío y el informe cuadran entre sí y con el despliegue; sin red (`el resultado de submit (complete) es de ese plan`)

**E4.3**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx c84c3533a1810a7dc1cc6c04994a653c6c94e4e08e00eca78e32924f720664c3
```

Resultado esperado: la transacción está en testnet y tuvo éxito

**E4.4**, desde `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.5.0-rc.1
```

Resultado esperado: lo firma una llave de `allowed_signers` y apunta a ese commit de `main` (`6ae61b64c083825932f052b756cd07ff38c16605`)

**E4.4**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.5.0-rc.1
```

Resultado esperado: el Release está publicado, es inmutable y sus adjuntos tienen los SHA-256 que publica

**E4.4**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50385199958 --workflow verify-apk.yml --commit 6ae61b64c083825932f052b756cd07ff38c16605 --job 'Tests de los verificadores' --job 'Procedencia, tag, SHA-256, secretos, firma y SBOM' --job 'Humo en emulador' --job Lockfiles --job Resumen
```

Resultado esperado: las comprobaciones de `verify-apk` están en verde sobre ese commit

**E4.5**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 7ff9b91ee7bc543f1186e0e89fe909fa11fce4e7c62475ac08df465517e4dfa2 9f2b26073e9c33053c0a6ee4b80b1d38066ad0d1c14c929fbc55c1e5021b56dc 9e3d0eb04c8df6a75a78750b3b8b0f7257bb608875decc7662ed1ff818c0b3df b77e9039f7bd50f6f4d6cc3e3efda54157da742c651e9a35eae3a97c34c884e9 be867bcff5de568dd03e6e3983edc8658fc5f54e14d5ef8df610d0405354d009 eba7f5d263a9e9c90908db9946078a4684bcf53d601138da93f3a37329eb57c4 e82eade3f669d03c813cbcf2452a6f3b2a8cd84a071eb693cd7f74245bbbb3af 56cd9a2a7e6358da27a346b43b5680058084a13962de9acc4994eb2dbfab727e c5fb34abf9d13d5d14718b6bec03c6869e4aeac27b9b4463cefb8e583cc105c1
```

Resultado esperado: las transacciones de los pasos están en testnet y tuvieron éxito

</details>

## SOW 3

### D1 · Contrato del pago diferido y su especificación

Repositorio [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · versión [`v0.6.0-alpha.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.6.0-alpha.1) · commit [`82f32c067e970268537a4c69dbdd1c4345a9702f`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/82f32c067e970268537a4c69dbdd1c4345a9702f)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| D1.1 | El tag firmado resuelve al SHA del commit | [Release `v0.6.0-alpha.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.6.0-alpha.1)<br>[Run de `release`](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52187536194) | Automática |
| D1.2 | El CI está en verde y nombra los 52 tests de `pocket`. Conservación: `conservation_over_random_sequences`. Un cobro por llave: `key_redeems_once`. Dos comercios con sobres de la misma llave: `two_merchants_one_paid_status_shows_winner`. Repetición: `replay_other_pocket`, `replay_other_contract` y `replay_other_network`. Alteración: `tampered_merchant`, `tampered_amount`, `tampered_flag` y `tampered_key_index`. Tope: `amount_over_cap_rejected`. Plazos: `redeem_after_redeem_until` y `refund_at_redeem_until`. Vectores del aporte: `contribution_vectors_v2` | [Run de `contracts`. Su resumen nombra los tests, y GitHub lo enseña con sesión iniciada](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52047009195)<br>[El código de los tests](contracts/pocket/src/test)<br>[Cómo correrlos](docs/contracts/README.md) | Automática |
| D1.3 | La especificación está publicada, y sus vectores dan los mismos bytes en Node, en el contrato (Rust, `envelope_fixture_v1_matches`) y en la app (Kotlin, `PocketVectorsTest`) | [Especificación](docs/protocol/pocket-envelope-v1.md)<br>[Vectores](contracts/vectors/pocket/envelope-v1.json)<br>[Run de `pocket-vectors`, en Node](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52047009240)<br>[Run de `android`, en Kotlin](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52047009199) | Automática |
| D1.4 | El manifiesto del despliegue y el inventario de claves están en su ruta, y el Wasm desplegado sale del código | [`deployments.pocket.json`](deployments.pocket.json)<br>[Manifiesto](evidence/s3/d1/manifest.json)<br>[Inventario de claves](contracts/vectors/pocket/key-classes.json)<br>[Qué guarda cada contrato y cuánto vive](docs/contracts/keys.md)<br>[Run de `evidence`, que recompila el Wasm](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52047009428) | Automática |
| D1.5 | En testnet, un bolsillo abierto, un sobre cobrado por una tercera cuenta y un reembolso pasado el plazo, con sus eventos y los saldos de antes y después del pagador, el comercio, el fondo y el contrato | [Las tres, con sus eventos y sus saldos](evidence/s3/d1/REPORT.md)<br>[Abrir el bolsillo](https://stellar.expert/explorer/testnet/tx/10e98dd3a993f81e1a3e209440c81c753fb8aa111c2f796c73eb574a596e9162)<br>[Cobrar un sobre](https://stellar.expert/explorer/testnet/tx/ba18111ee8301d52a56fa805cf8b90c2a5d7c360127bcee7e0c60486a975e4c7)<br>[Reembolsar lo que queda](https://stellar.expert/explorer/testnet/tx/9331390a33648c2bd8ede615f92fa12ce4aa989196dd85decf12ece67068c389) | Automática |

**Contratos en testnet** (`Test SDF Network ; September 2015`):

- pocket: [`CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3`](https://stellar.expert/explorer/testnet/contract/CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3)

<details>
<summary>Órdenes para repetirlo</summary>

**D1.1**, desde `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.6.0-alpha.1
```

Resultado esperado: lo firma una llave de `allowed_signers`, apunta a ese commit de `main` y es la versión de `deployments.pocket.json` y de su manifiesto (`82f32c067e970268537a4c69dbdd1c4345a9702f`)

**D1.1**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.6.0-alpha.1
```

Resultado esperado: el Release está publicado, es inmutable y sus adjuntos tienen los SHA-256 que publica

**D1.2**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52047009195 --workflow contracts.yml --commit 82f32c067e970268537a4c69dbdd1c4345a9702f --job test --job 'wasm (tamaño y SHA-256)'
```

Resultado esperado: el run está en verde y es de ese commit

**D1.3**, desde `Protocolo_Raiz/tools/pocket-vectors`:

```bash
node src/cli.ts check
```

Resultado esperado: el archivo publicado es, byte a byte, el que sale del código; sin red

**D1.3**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52047009240 --workflow pocket-vectors.yml --commit 82f32c067e970268537a4c69dbdd1c4345a9702f --job pocket-vectors
```

Resultado esperado: el run está en verde y es de ese commit

**D1.3**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52047009199 --workflow android.yml --commit 82f32c067e970268537a4c69dbdd1c4345a9702f --job 'test (tests JVM)'
```

Resultado esperado: el run está en verde y es de ese commit

**D1.4**, desde `Protocolo_Raiz/tools/evidence`:

```bash
node src/cli.ts verify-pocket --check
```

Resultado esperado: el ID sale del desplegador y su salt, y la huella, de los bytes del Wasm; sin red (`todo cuadra`)

**D1.4**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52047009428 --workflow evidence.yml --commit 82f32c067e970268537a4c69dbdd1c4345a9702f --job evidence --job 'verify-build de pocket / compilar y comparar'
```

Resultado esperado: el Wasm, recompilado en la imagen fijada, da la huella del manifiesto

**D1.5**, desde `Protocolo_Raiz/tools/evidence`:

```bash
node src/cli.ts verify-pocket --check
```

Resultado esperado: los eventos, los saldos y la firma del sobre se recalculan desde las transacciones archivadas; sin red (`todo cuadra`)

**D1.5**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 10e98dd3a993f81e1a3e209440c81c753fb8aa111c2f796c73eb574a596e9162 ba18111ee8301d52a56fa805cf8b90c2a5d7c360127bcee7e0c60486a975e4c7 9331390a33648c2bd8ede615f92fa12ce4aa989196dd85decf12ece67068c389
```

Resultado esperado: las tres están en testnet y salieron bien

</details>

### D2 · Pasarela, verificador de atestaciones y recibos del operador

Repositorio [JuanWimmin/raiz-relayer](https://github.com/JuanWimmin/raiz-relayer) · versión [`v0.6.0`](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.6.0) · commit [`f68d3a1db6618879e5ee883b7557f222fb615070`](https://github.com/JuanWimmin/raiz-relayer/commit/f68d3a1db6618879e5ee883b7557f222fb615070)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| D2.1 | El tag firmado resuelve al SHA del commit, y la imagen publicada tiene su digest y su procedencia | [Release `v0.6.0`](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.6.0)<br>[Run de `release`](https://github.com/JuanWimmin/raiz-relayer/actions/runs/52201680945)<br>[Digest de la imagen](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.6.0/image-digest.txt) | Automática |
| D2.2 | El CI está en verde con los tests que nombra el SOW. Reinicio a mitad de un cobro: `restart_mid_settlement_resumes_once`. El mismo sobre, repetido o a la vez: `duplicate_and_concurrent_same_envelope`. Otro sobre de una llave ya cobrada: `conflicting_envelope_reports_conflict`. Sobres inválidos, sin gastar comisión: `local_rejects_before_any_fee`. Carrera con otra cuenta: `race_with_other_submitter_single_payment`. Pasarela sin XLM: `fee_source_failure_then_other_gateway_settles`. Recibos negados: `receipt_refused_not_on_chain` y `receipt_refused_substitutions`. Verificador: `attest_vectors_*`, con una raíz de prueba, y `attest_real_chain_*`, con las cadenas de los teléfonos | [Run de `ci`](https://github.com/JuanWimmin/raiz-relayer/actions/runs/52190246447)<br>[Resultados de los tests, en JUnit](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.6.0/junit.xml)<br>[Modelo de amenazas, con el test de cada afirmación](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/threat-model.md)<br>[Informe de afirmaciones](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.6.0/claims-report.json)<br>[Vectores del verificador](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/vectors/raiz-attest-v1.json) | Automática |
| D2.3 | En testnet, dos sobres del mismo bolsillo: uno lo cobró el relayer y otro, la orden `raiz-relayer redeem`, desde una tercera cuenta | [El que cobró el relayer](https://stellar.expert/explorer/testnet/tx/7a1b7907f584ff62afe59a0b40302b3c92cc87561cc763dff6d044934e19cbb9)<br>[El que cobró la CLI](https://stellar.expert/explorer/testnet/tx/d60afc20842a61f7808a52f425932626f24d6f5d150ccc235fbcbfcfa9d4ae53)<br>[El bolsillo, los dos sobres y quién pagó cada comisión](evidence/s3/d2/settlements.json) | Automática |
| D2.4 | La salida del verificador, en JSON, para una llave de cada teléfono de prueba: moto g04, nivel B; Samsung Galaxy Tab S10 FE, nivel B; OPPO CPH2759, nivel A | [Cómo se hizo y cómo se repite](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/README.md)<br>[moto g04](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/moto-g04.json)<br>[Samsung Galaxy Tab S10 FE](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/samsung-tab-s10-fe.json)<br>[OPPO CPH2759](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/oppo-cph2759.json)<br>[Qué comprueba el verificador](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/attestation.md) | Automática |

<details>
<summary>Órdenes para repetirlo</summary>

**D2.1**, desde `raiz-relayer`:

```bash
bash scripts/verify-tag.sh v0.6.0
```

Resultado esperado: lo firma una llave de `allowed_signers` y apunta a ese commit de `main` (`f68d3a1db6618879e5ee883b7557f222fb615070`)

**D2.1**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/raiz-relayer --tag v0.6.0
```

Resultado esperado: el Release está publicado, es inmutable y sus adjuntos tienen los SHA-256 que publica

**D2.1**, desde `raiz-relayer`:

```bash
gh attestation verify oci://ghcr.io/juanwimmin/raiz-relayer@sha256:53ae46672832a2c7aa6af7a88f861b0fc668f6925da272b2c109a5af3560bf4e --repo JuanWimmin/raiz-relayer --signer-workflow JuanWimmin/raiz-relayer/.github/workflows/release.yml --source-ref refs/tags/v0.6.0
```

Resultado esperado: la procedencia de la imagen la firma ese workflow, para ese tag

**D2.2**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 52190246447 --workflow ci.yml --commit f68d3a1db6618879e5ee883b7557f222fb615070 --job 'typecheck + test' --job 'docker build'
```

Resultado esperado: el run está en verde y es de ese commit

**D2.2**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts claims --repo JuanWimmin/raiz-relayer --tag v0.6.0 --commit f68d3a1db6618879e5ee883b7557f222fb615070
```

Resultado esperado: cada afirmación del modelo de ese commit tiene un test que pasó

**D2.3**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 7a1b7907f584ff62afe59a0b40302b3c92cc87561cc763dff6d044934e19cbb9 d60afc20842a61f7808a52f425932626f24d6f5d150ccc235fbcbfcfa9d4ae53
```

Resultado esperado: las dos están en testnet y salieron bien

**D2.4**, desde `raiz-relayer`:

```bash
node node_modules/tsx/dist/cli.mjs src/cli.ts attest verify docs/evidencia/attest_2026-12-26/moto-g04.bundle --challenge c4b9531e67444e89ff6c8e8cbd10cee993ca9fc4f7c3ecf8fb8320882e1079ca --app com.raiz.sondeo:5f86cdccf5b1b5436cb943c4431650c7d183943ae76ce30013e2e364268ba36a --at 2026-12-27T03:21:23.965Z --revocation-list docs/evidencia/attest_2026-12-26/revocation-list.json
```

Resultado esperado: nivel B, con la fecha y la lista de revocación del informe; pide "npm ci" en esa carpeta (`"result": "B"`)

**D2.4**, desde `raiz-relayer`:

```bash
node node_modules/tsx/dist/cli.mjs src/cli.ts attest verify docs/evidencia/attest_2026-12-26/samsung-tab-s10-fe.bundle --challenge c4b9531e67444e89ff6c8e8cbd10cee993ca9fc4f7c3ecf8fb8320882e1079ca --app com.raiz.sondeo:5f86cdccf5b1b5436cb943c4431650c7d183943ae76ce30013e2e364268ba36a --at 2026-12-27T03:21:23.948Z --revocation-list docs/evidencia/attest_2026-12-26/revocation-list.json
```

Resultado esperado: nivel B, con la fecha y la lista de revocación del informe; pide "npm ci" en esa carpeta (`"result": "B"`)

**D2.4**, desde `raiz-relayer`:

```bash
node node_modules/tsx/dist/cli.mjs src/cli.ts attest verify docs/evidencia/attest_2026-12-26/oppo-cph2759.bundle --challenge c4b9531e67444e89ff6c8e8cbd10cee993ca9fc4f7c3ecf8fb8320882e1079ca --app com.raiz.sondeo:5f86cdccf5b1b5436cb943c4431650c7d183943ae76ce30013e2e364268ba36a --at 2026-12-27T03:21:24.049Z --revocation-list docs/evidencia/attest_2026-12-26/revocation-list.json
```

Resultado esperado: nivel A, con la fecha y la lista de revocación del informe; pide "npm ci" en esa carpeta (`"result": "A"`)

</details>

### D3 · Pagar y cobrar sin señal en la app

Repositorio [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · versión [`v0.6.0-beta.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.6.0-beta.1) · commit [`371c796a69f53d005ebb6db5880b2c7295628eef`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/371c796a69f53d005ebb6db5880b2c7295628eef)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| D3.1 | El tag firmado resuelve al SHA del commit | [Release `v0.6.0-beta.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.6.0-beta.1)<br>[Run de `android-release`: construyó, firmó y atestiguó el APK](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52449828006) | Automática |
| D3.2 | El Release pasa `verify-apk`: procedencia, tag firmado, SHA-256, sin secretos, lockfiles, SBOM, instalación y prueba de humo | [Run de `verify-apk` sobre el Release](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52456670225)<br>[Qué comprueba y cómo se repite](docs/release.md) | Automática |
| D3.3 | El CI está en verde con los 733 tests del pago sin señal. Estados de un bolsillo y de un pago: `PocketStatesTest`. El sobre, byte a byte: `PocketVectorsTest`. Recibo de otro bolsillo o de otra llave: `ReceiptCheckTest`. Sobres ya vistos, también tras reiniciar: `PocketStoreTest`. Plazo, y sin estimación del ledger: `OfflineReaderPhoneTest`. Textos en español e inglés: `StringResourcesTest`. Etiquetas de accesibilidad: `PocketA11yTest`, `EnvelopeInboxA11yTest` y `ReceiveEnvelopeA11yTest`. Lo que lleva el QR: `EnvelopePrivacyTest` | [Run de `android`. Su resumen nombra los tests uno a uno, y GitHub lo enseña con sesión iniciada](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52443967615)<br>[El recorrido entero, con una red de mentira](android/app/src/test/java/com/raiz/app/data/pocket/PocketJourneyTest.kt)<br>[Los vectores que comparten la app, el contrato y el relayer](contracts/vectors/pocket) | Automática |
| D3.4 | Entre un teléfono y una tableta, un pago firmado en modo avión se aceptó sin señal y se cobró en testnet al volver la señal. Otro lo cobró una tercera cuenta desde una terminal. Cobrar otra vez el primero se rechaza: su llave ya pagó. Con una wallet de passkey, solo en el teléfono, también se separó dinero y se cobró un pago firmado en modo avión | [El informe: qué pasó en cada paso](evidence/s3/d3/device/README.md#guion-y-resultados)<br>[Separar el dinero](https://stellar.expert/explorer/testnet/tx/1e8474beba8d501fd0a4b802e691ac9fdbeb67a414b68371c894a3d4d2e6bd72)<br>[El pago que se cobró solo al volver la señal](https://stellar.expert/explorer/testnet/tx/fb11115a56dfa75617e625dcaa37a41cba79d03cfc19712bffd6003ea1dd2323)<br>[El que cobró la tercera cuenta](https://stellar.expert/explorer/testnet/tx/c9078bbbe3b7175ae82b86713b20e663c113ef9f906e6174b8ffc931a3183279)<br>[El contrato rechaza el segundo cobro](evidence/s3/d3/device/reuso.txt)<br>[El test que repite ese rechazo, `key_redeems_once`](contracts/pocket/src/test/redeem.rs)<br>[Separar el dinero con passkey](https://stellar.expert/explorer/testnet/tx/08c160610826d22075d21e11865d6c5a6f96144a0b16c96ffc18f57707ddb308)<br>[El pago hecho con ese dinero](https://stellar.expert/explorer/testnet/tx/71c01474431b6ccfc70cfd91f795b41f9a099092a296adca2e70cc6479c3f4b2)<br>[Los dos aparatos, sin red](evidence/s3/d3/device/sin-red.json) | Automática<br>Persona: el modo avión, el rechazo y las pantallas solo los puede mirar alguien |
| D3.5 | Informe de cada aparato: modelo, versión de Android, funciones de su almacén de llaves, lo que decidió el verificador con las llaves de quien paga, la prueba de la segunda firma y los límites. Cobró una tableta Samsung en lugar del Redmi Note 13 del SOW, que el equipo ya no tiene | [Los dos aparatos y sus llaves](evidence/s3/d3/device/README.md#los-aparatos-y-la-app)<br>[Lo que no se probó, y límites](evidence/s3/d3/device/README.md#lo-que-no-se-probó-y-límites)<br>[El guion](docs/checklist-offline.md)<br>[La prueba de la segunda firma](android/app/src/androidTest/java/com/raiz/app/data/pocket/SecondSignatureTest.kt)<br>[El QR del primer pago: lleva el recibo firmado, con el nivel](evidence/s3/d3/device/pago-1.txt) | Automática<br>Persona: lo demás salió de dos aparatos, y para repetirlo también hacen falta dos |
| D3.6 | Capturas de separar el dinero, pagar y cobrar | [Las capturas, por flujo](evidence/s3/d3/device/README.md#capturas)<br>[Los archivos](evidence/s3/d3/device/capturas) | Persona: lo que se ve en una pantalla solo lo puede mirar alguien |

<details>
<summary>Órdenes para repetirlo</summary>

**D3.1**, desde `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.6.0-beta.1
```

Resultado esperado: lo firma una llave de `allowed_signers` y apunta a ese commit de `main` (`371c796a69f53d005ebb6db5880b2c7295628eef`)

**D3.1**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.6.0-beta.1
```

Resultado esperado: el Release está publicado, es inmutable y sus adjuntos tienen los SHA-256 que publica

**D3.2**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52456670225 --workflow verify-apk.yml --commit 371c796a69f53d005ebb6db5880b2c7295628eef --job 'Tests de los verificadores' --job 'Procedencia, tag, SHA-256, secretos, firma y SBOM' --job 'Humo en emulador' --job Lockfiles --job Resumen
```

Resultado esperado: las comprobaciones de `verify-apk` están en verde sobre ese commit

**D3.3**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52443967615 --workflow android.yml --commit 371c796a69f53d005ebb6db5880b2c7295628eef --job 'test (tests JVM)' --job 'privacy (frontera de privacidad)' --job 'i18n (textos ES/EN)' --job 'a11y (etiquetas de accesibilidad)'
```

Resultado esperado: el run está en verde y es de ese commit

**D3.4**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 1e8474beba8d501fd0a4b802e691ac9fdbeb67a414b68371c894a3d4d2e6bd72 fb11115a56dfa75617e625dcaa37a41cba79d03cfc19712bffd6003ea1dd2323 c9078bbbe3b7175ae82b86713b20e663c113ef9f906e6174b8ffc931a3183279 08c160610826d22075d21e11865d6c5a6f96144a0b16c96ffc18f57707ddb308 71c01474431b6ccfc70cfd91f795b41f9a099092a296adca2e70cc6479c3f4b2
```

Resultado esperado: todas están en testnet y salieron bien

**D3.5**, desde `Protocolo_Raiz/tools/pocket-vectors`:

```bash
node src/cli.ts read ../../evidence/s3/d3/device/pago-1.txt
```

Resultado esperado: el recibo que firmó RAÍZ da nivel B a la llave que pagó, y las dos firmas son buenas; sin red. Pide `npm ci` en esa carpeta (`nivel B`)

</details>

## Cómo repetirlo todo

Hacen falta Node 24, Python 3, `git`, `bash` y `gh` con sesión iniciada.
Clona los dos repositorios en la misma carpeta, con sus tags, y corre esto desde `Protocolo_Raiz`:

```bash
for tool in evidence metric ttl pocket-vectors; do (cd tools/$tool && npm ci --ignore-scripts); done
node tools/acceptance/src/cli.ts verify --relayer ../raiz-relayer
```
