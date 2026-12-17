<!-- Generado de evidence/index.json por tools/acceptance (`node src/cli.ts render`). No se edita a mano. -->

# Evidencia del SOW 2 de RAÍZ

[English](EVIDENCE.en.md)

> Solo testnet, sin auditoría, no apta para dinero real.

Una fila por cada verificación de la tabla de aceptación del SOW 2 (sección 6.1). Las filas «Automática» las vuelve a comprobar el CI con las órdenes que están debajo de cada tabla. Las filas «Persona» hay que mirarlas.

## E1 · Estado durable del relayer y residencia por código de invitación

Repositorio [JuanWimmin/raiz-relayer](https://github.com/JuanWimmin/raiz-relayer) · versión `v0.4.0` (todavía sin publicar)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| E1.1 | El tag firmado resuelve al SHA del commit |  | **Pendiente**: falta firmar el tag; el código es el commit `aed197e` |
| E1.2 | El CI del commit está en verde: tipos, tests y construcción de la imagen | [Run de `ci`](https://github.com/JuanWimmin/raiz-relayer/actions/runs/48396322478) | Automática |
| E1.3 | Cada afirmación del modelo de amenazas tiene un test nombrado que pasa, incluidos los cuatro de durabilidad |  | **Pendiente**: el informe se adjunta al Release, que sale con el tag |
| E1.4 | El arranque con Compose contra testnet está en verde | [Run de `compose-boot`](https://github.com/JuanWimmin/raiz-relayer/actions/runs/48396322452)<br>[Archivo de Compose](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/compose.yaml)<br>[Interfaz de despliegue](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/docs/deployment.md) | Automática |
| E1.5 | La imagen de contenedor está publicada con su digest y su procedencia |  | **Pendiente**: la imagen la publica el workflow del tag |
| E1.6 | Una credencial emitida en testnet con un código canjeado *(complementaria)* |  | **Pendiente**: la hace el workflow del tag, con la imagen publicada |
| E1.7 | Licencia, avisos, política de seguridad y build reproducible en `main` de los dos repositorios | [Relayer: LICENSE](https://github.com/JuanWimmin/raiz-relayer/blob/main/LICENSE)<br>[NOTICE](https://github.com/JuanWimmin/raiz-relayer/blob/main/NOTICE)<br>[SECURITY.md](https://github.com/JuanWimmin/raiz-relayer/blob/main/SECURITY.md)<br>[Build reproducible](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/build.md)<br>[App y contratos: LICENSE](LICENSE)<br>[NOTICE](NOTICE)<br>[SECURITY.md](SECURITY.md) | Automática: los enlaces abren |

<details>
<summary>Órdenes para repetirlo</summary>

**E1.2**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 48396322478 --workflow ci.yml --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507 --job 'typecheck + test' --job 'docker build'
```

Resultado esperado: el run está en verde y es de ese commit

**E1.4**, desde `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 48396322452 --workflow compose-boot.yml --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507 --job 'arranque con Compose (testnet, sin secretos)'
```

Resultado esperado: el run está en verde y es de ese commit

</details>

## E2 · Contratos v2

Repositorio [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · versión `v0.5.0-alpha.1` (todavía sin publicar)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| E2.1 | El tag firmado resuelve al SHA del commit |  | **Pendiente**: el tag se firma sobre el commit que trae el despliegue |
| E2.2 | El manifiesto y `deployments.json` están en su ruta, con los IDs de los contratos v2 |  | **Pendiente**: falta el despliegue de v2 en testnet |
| E2.3 | El CI está en verde: vectores del pago, atadura del aporte, revocación, actualización y TTL |  | **Pendiente**: se enlaza el run del commit del tag |
| E2.4 | Dos pagos en testnet, sin aporte y con el 2 %: el comercio recibe P y el fondo recibe c, en los eventos y en los saldos |  | **Pendiente**: los hace el despliegue de v2 |
| E2.5 | Cada clave de almacenamiento está enumerada con su durabilidad y su ciclo de vida | [Claves y TTL](docs/contracts/keys.md)<br>[Clases que declara el código](contracts/key-classes.json) | Automática: los enlaces abren |

## E3 · App lista para territorio

Repositorio [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · versión `v0.5.0-beta.1` (todavía sin publicar)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| E3.1 | El tag firmado resuelve al SHA del commit |  | **Pendiente**: falta el tag de la beta |
| E3.2 | El Release pasa `verify-apk`: procedencia, tag firmado, SHA-256, sin secretos, lockfiles, SBOM, instalación y prueba de humo |  | **Pendiente**: sale con el Release de la beta |
| E3.3 | El CI está en verde: frontera de privacidad, atadura del aporte y textos en español e inglés |  | **Pendiente**: se enlaza el run del commit del tag |
| E3.4 | El script de la métrica da, desde la cadena, el mismo valor que el panel |  | **Pendiente**: se mide con v2 desplegado |
| E3.5 | Fixture sintético de La Candelaria y protocolo para incorporar un territorio | [Fixture](fixtures/la-candelaria.testnet.json)<br>[Protocolo de onboarding](docs/onboarding-territorio.md) | Automática: los enlaces abren |
| E3.6 | La app corre en un teléfono físico: modelo, versión de Android, guion, resultados y límites |  | **Pendiente**: se graba con la beta instalada |
| E3.7 | Capturas de la invitación, el consentimiento, el control del aporte y el recibo |  | **Pendiente**: se toman con la beta instalada |

## E4 · Documentación, herramienta de TTL y versión candidata

Repositorio [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · versión `v0.5.0-rc.1` (todavía sin publicar)

| | Qué se comprueba | Dónde está | Cómo se comprueba |
|---|---|---|---|
| E4.1 | La documentación está en `main` |  | **Pendiente**: falta el índice de `docs/` |
| E4.2 | El CI de la herramienta de TTL está en verde, incluidos los casos de fallo y la completitud del manifiesto |  | **Pendiente**: se enlaza el run del commit del tag |
| E4.3 | Su ejecución en testnet tiene transacciones de extensión |  | **Pendiente**: se ejecuta con v2 desplegado |
| E4.4 | La versión candidata, con su tag firmado y sus notas, pasa `verify-apk` |  | **Pendiente**: falta la versión candidata |
| E4.5 | La versión candidata pasa la lista de punta a punta en un teléfono: pago, invitación, propuesta, voto y ejecución |  | **Pendiente**: falta la versión candidata |
| E4.6 | Video de la lista, con subtítulos en español e inglés *(complementaria)* |  | **Pendiente**: se graba con la lista |

## Cómo repetirlo todo

Hacen falta Node 24, Python 3, `git`, `bash` y `gh` con sesión iniciada.
Clona los dos repositorios en la misma carpeta, con sus tags, y corre esto desde `Protocolo_Raiz`:

```bash
for tool in evidence metric ttl; do (cd tools/$tool && npm ci --ignore-scripts); done
node tools/acceptance/src/cli.ts verify --relayer ../raiz-relayer
```
