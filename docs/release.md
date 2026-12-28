# Publicar y comprobar una versión

> **Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Cómo se firma y se publica una versión del monorepo, qué comprueba el workflow
[`release`](../.github/workflows/release.yml), qué comprueba [`verify-apk`](../.github/workflows/verify-apk.yml)
en el APK de la app y cómo la comprueba quien la recibe, sin fiarse de GitHub. Plan del SOW 2: D-02 (tags firmados con una llave SSH, `allowed_signers` en el repositorio,
releases inmutables) y D-49 (una sola línea de versiones para contratos y app).

| Tag | Qué es | Qué tiene que decir su commit | Qué hace `release` |
|---|---|---|---|
| `v0.5.0-alpha.1` (E2) | El despliegue de los contratos en testnet | La `release` de `deployments.json` y de `manifest.json` es el tag | Comprueba el tag, la evidencia y los Wasm, y deja un Release en borrador |
| `v0.6.0-alpha.1` | El despliegue de `pocket`, el contrato del pago diferido, en testnet | La `release` de `deployments.pocket.json` y de `evidence/s3/d1/manifest.json` es el tag | Lo mismo, con su evidencia y su Wasm |
| `v0.5.0-beta.1` (E3), `v0.5.0-rc.1` (E4), `v0.5.0`, `v0.5.1`, `v0.6.0-beta.1` | La app | Trae el despliegue de v2 (`manifest.json` y `deployments.json`), desde la 0.6.0 también el de `pocket` (`deployments.pocket.json`), y las notas de la versión, como `docs/notas-0.6.0.md`, que comparten sus betas, su candidata y la final. La app toma del tag su `versionName` y su `versionCode` al compilar (plan, 9.2) | Solo comprueba el tag: el APK y su Release son de `android-release.yml` |

Hace falta `git` 2.34 o posterior con `ssh-keygen`. Los ejemplos usan `v0.5.0-alpha.1` y
`<dueño>/Protocolo_Raiz` por el repositorio en GitHub.

## La llave de firma (una vez)

1. Crear una llave SSH ed25519, con contraseña (`ssh-keygen` la pide), solo para firmar
   versiones, y decirle a git que firme con ella:

   ```bash
   ssh-keygen -t ed25519 -C "Protocolo_Raiz: firma de versiones" -f ~/.ssh/raiz-firma-versiones
   git config gpg.format ssh
   git config user.signingkey ~/.ssh/raiz-firma-versiones.pub
   ```

2. Añadir su clave **pública** a [`allowed_signers`](../allowed_signers), en `main` y por un pull
   request, en una línea: `<quién> namespaces="git" ssh-ed25519 AAAA…`. Mientras el archivo no
   tenga ninguna, ningún tag pasa la comprobación.
3. Registrarla en GitHub como llave de firma (en la cuenta: Settings → SSH and GPG keys → New SSH
   key, tipo "Signing Key"), para que GitHub muestre el tag como verificado. `verify-tag.sh` no
   lo usa: lo que cuenta para él es `allowed_signers`.
4. En el repositorio, Settings → sección "Releases" → "Enable release immutability". Es un ajuste
   que pone una persona, y solo vale para los Releases que se publiquen después.

**Retirar una llave** (se perdió, se comprometió o se cambia por otra): se borra su línea de
`allowed_signers`, en `main` y por un pull request. Ponerle `valid-before` no la retira: git
compara esa fecha con la que declara el propio tag, y esa la escribe quien firma. Los tags que
firmó esa llave dejan de pasar `verify-tag.sh`, porque la lista se lee siempre de la rama
principal de hoy. Si solo se cambió de llave, una versión anterior se comprueba contra la lista de
entonces: `git log refs/remotes/origin/main -- allowed_signers` dice el commit del cambio, `git
branch lista-anterior <commit>^` pone una rama local justo antes y `bash scripts/verify-tag.sh
<tag> lista-anterior` comprueba contra ella. Eso prueba que la llave estaba en la lista entonces,
no que siga siendo de fiar.

## Firmar y empujar un tag

Un alpha se etiqueta cuando el PR que abre `deploy-testnet` ya está en `main`: su commit trae
`deployments.json`, `manifest.json` y `evidence/e2/`, y la `release` de los dos JSON es el tag.
El de `pocket`, cuando ya está el PR de la rama que deja `deploy-pocket`, con
`deployments.pocket.json` y `evidence/s3/d1/`. Cada despliegue lleva su propio tag. Una beta, una
candidata o la final, cuando `main` tiene lo que va en esa versión: la app toma la suya del tag al
compilar.

El `verify-tag.sh` que corre es el de tu carpeta, así que primero se pone al día con `main`: uno
anterior no conoce el despliegue de `pocket` y rechaza su tag.

```bash
git fetch origin "+refs/heads/main:refs/remotes/origin/main"
git switch main && git merge --ff-only refs/remotes/origin/main
git tag -s v0.5.0-alpha.1 -m "RAÍZ 0.5.0-alpha.1" refs/remotes/origin/main
bash scripts/verify-tag.sh v0.5.0-alpha.1     # antes de empujarlo
git push origin refs/tags/v0.5.0-alpha.1
```

Los tags se empujan de uno en uno: si se empujan más de tres a la vez, GitHub no lanza ningún
workflow por ellos. Cada versión lleva su propio `git tag -s`: colgar otro nombre de un tag ya
firmado (`git tag v0.5.0-beta.1 v0.5.0-alpha.1`) no firma nada, y la comprobación lo rechaza
porque el objeto firmado se llama de otra manera.

## Qué comprueba el workflow

[`release`](../.github/workflows/release.yml), al empujar un tag `v*`:

1. `test`: los tests de `scripts/verify-tag.sh` (`scripts/verify-tag.test.sh`), que corren
   también en cada pull request y en cada push a `main`.
2. `tag`: `scripts/verify-tag.sh` contra `origin/main`, con toda la historia, y que el tag no se
   movió después de empujarlo. En una beta, una candidata o la final, el workflow termina aquí y
   lo dice en el log.
3. `alpha`: el commit del tag trae `deployments.json`, `manifest.json` y `evidence/e2/`;
   `verify --check` de [`tools/evidence`](../tools/evidence/README.md) pasa, sin red; los cinco
   Wasm, recompilados como en `verify-build` de `evidence.yml` (el commit y la imagen del
   manifiesto, como root), dan los SHA-256 del manifiesto; y cada uno tiene la atestación de
   `deploy-testnet` ejecutado desde `main`. Reúne los adjuntos y `SHA256SUMS`.
4. `pocket`: en el alpha de `pocket`, lo mismo que `alpha` con `deployments.pocket.json`,
   `evidence/s3/d1/`, `verify-pocket --check` y la atestación de `deploy-pocket`. Su Wasm lo
   recompila antes el job `pocket-build`.
5. `draft`: el Release **en borrador**, marcado como prelanzamiento, con esos adjuntos y notas que
   enlazan el REPORT, el manifiesto y el commit. Es el único job que puede escribir en el
   repositorio. Lo publica una persona; si se repite la pasada, el borrador anterior se sustituye.

Antes de publicar el borrador, quien lo publica mira que el run de `contracts` sobre el commit
etiquetado esté en verde (plan, 7.5): el workflow `release` no lo comprueba.

## El APK: `android-release` y `verify-apk`

Una beta, una candidata o la final las compila
[`android-release`](../.github/workflows/android-release.yml), al empujar su tag:

1. Comprueba el tag con `scripts/verify-tag.sh`.
2. Exige que la variable `RAIZ_SIGNING_SHA256` del entorno `release` sea la huella declarada en
   [`android/signing-cert.sha256`](../android/signing-cert.sha256), y que `RAIZ_RECEIPT_KEYS` sean las
   claves de [`pocket-receipt-keys.txt`](../android/app/src/main/assets/pocket-receipt-keys.txt), las
   que la app acepta en los recibos de los pagos sin señal. Y que el commit traiga las notas de la
   versión, el despliegue de v2 y el de `pocket`, sobre el mismo Pool y con el mismo activo.
3. Corre los tests y firma el APK (la llave y el entorno: README.md, "Release de la app"). Comprueba su
   huella, que no lleve secretos, y que los contratos con los que habla y las claves de los recibos sean
   los del commit.
4. Escribe las notas del Release con [`scripts/release_notes.py`](../scripts/release_notes.py): el
   rótulo, el texto de las notas de la versión, como [`docs/notas-0.6.0.md`](notas-0.6.0.md)
   (qué trae, cómo se instala, la prueba rápida y los límites, en español y en inglés), el SHA-256 de
   cada adjunto, con qué se compiló y cómo se comprueba.
5. Deja el Release **en borrador** con la atestación de procedencia del APK y estos adjuntos: el APK, su
   `.sha256`, el SBOM, `manifest.json`, `deployments.json`, `deployments.pocket.json` y `vectors.tar`,
   los vectores de los contratos.

La beta, la candidata y la final de una versión comparten el archivo de notas, que se actualiza en `main`
antes de cada tag. Al publicar el Release una persona,
[`verify-apk`](../.github/workflows/verify-apk.yml) hace ocho comprobaciones y deja en el resumen de la
ejecución una línea por cada una, con su resultado y lo que miró:

| # | Comprobación | Con qué |
|---|---|---|
| 1 | Procedencia | `gh attestation verify` con `--signer-workflow` en `android-release.yml`, `--source-ref refs/tags/<tag>`, `--source-digest <commit>` y sin runners propios; y `scripts/verify_release.py provenance` mira en la atestación el repositorio, el workflow con el tag, el commit, el runner y que su sujeto sea el SHA-256 del APK |
| 2 | Tag firmado | `scripts/verify-tag.sh` contra `origin/main`, como arriba |
| 3 | SHA-256 | el del APK descargado es el de su `.sha256` publicado, que nombra ese APK |
| 4 | Sin secretos | `scripts/verify_apk_no_secrets.py`, solo si su autoprueba pasa: ninguna clave privada de Stellar válida y ningún token secreto de Mapbox (`sk.`); el público (`pk.`) puede estar |
| 5 | Firma | `apksigner verify --print-certs`: un solo firmante, con la huella de `android/signing-cert.sha256` del commit del tag, y `https://raizapp.xyz/.well-known/assetlinks.json` la autoriza para `com.raiz.app`. Sin huella declarada, falla |
| 6 | Lockfiles | en el commit del tag, la orden que regenera los lockfiles (`android/build.gradle.kts`) no cambia ninguno |
| 7 | SBOM | el `.cdx.json` adjunto es CycloneDX y lista `com.soneso.stellar:stellar-sdk` con la versión que pide `android/gradle/libs.versions.toml` |
| 8 | Humo | en un emulador Android 14 (API 34, imagen `google_apis` x86_64, con aceleración KVM): `adb install`, abrir la app desde el lanzador, llegar a la pantalla de bienvenida (su marca `raiz-welcome`, que no depende del idioma), seguir viva 10 s después y ningún cierre en el registro. La captura y el registro quedan en el artefacto `humo`, también si falla |

La lógica está en `scripts/verify_release.py` y `scripts/smoke_emulator.sh`, con sus tests en
`scripts/tests/`: el workflow solo descarga lo que se mira. Una comprobación que no se pudo hacer
(una descarga que falla, un emulador que no arranca) no pasa: el resumen lo dice y la ejecución falla.

- **Un Release anterior a la 0.5.0** (`v0.4.0` y los de antes) no tiene atestación, ni SBOM, ni tag
  firmado: solo se buscan secretos, como antes de la 0.5.0, y el resumen dice por qué no tocan las
  otras siete.
- **Un Release sin APK** (el alpha de los contratos) no tiene nada que comprobar: el resumen lo dice
  y la ejecución no falla.
- **A mano**: Actions → `verify-apk` → *Run workflow*, con el tag; sin tag, el último Release
  publicado que trae APK. También corre, sobre ese último, al cambiar en `main` lo que comprueba.
- **En un pull request que toca la verificación** (el workflow, sus scripts y tests,
  `android/signing-cert.sha256` o la pantalla de bienvenida), compila un APK de release firmado con
  una llave de usar y tirar, creada en el job, y le pasa las comprobaciones que no necesitan un
  Release (4, 6, 7 y 8), con el mismo código.

**Comprobarlo uno mismo.** Desde la raíz del clon, con el Release descargado junto a él:

```bash
gh release download v0.5.0-beta.1 --repo <dueño>/Protocolo_Raiz --dir ../release-v0.5.0-beta.1
d=../release-v0.5.0-beta.1
(cd "$d" && sha256sum --check raiz-0.5.0-beta.1.apk.sha256)
gh attestation verify "$d/raiz-0.5.0-beta.1.apk" --repo <dueño>/Protocolo_Raiz \
  --signer-workflow <dueño>/Protocolo_Raiz/.github/workflows/android-release.yml \
  --source-ref refs/tags/v0.5.0-beta.1 --deny-self-hosted-runners
python3 -I scripts/verify_apk_no_secrets.py "$d/raiz-0.5.0-beta.1.apk"
apksigner verify --print-certs "$d/raiz-0.5.0-beta.1.apk"   # su SHA-256, la de android/signing-cert.sha256
```

Que los otros tres adjuntos son los del tag, y que el APK habla con esos contratos:

```bash
t=refs/tags/v0.5.0-beta.1
git cat-file blob "$t:manifest.json" | cmp - "$d/manifest.json"
git cat-file blob "$t:deployments.json" | cmp - "$d/deployments.json"
git -c core.autocrlf=false -c core.eol=lf -c tar.umask=0002 \
  archive --format=tar "$t" contracts/vectors | cmp - "$d/vectors.tar"
unzip -p "$d/raiz-0.5.0-beta.1.apk" assets/deployments.v2.json | cmp - "$d/deployments.json"
```

Desde la 0.6.0, también el contrato de los pagos sin señal y las claves con que el relayer firma los
recibos. Con `d` y `t` de esa versión:

```bash
git cat-file blob "$t:deployments.pocket.json" | cmp - "$d/deployments.pocket.json"
unzip -p "$d"/raiz-*.apk assets/deployments.pocket.json | cmp - "$d/deployments.pocket.json"
git cat-file blob "$t:android/app/src/main/assets/pocket-receipt-keys.txt" > "$d/claves.txt"
unzip -p "$d"/raiz-*.apk assets/pocket-receipt-keys.txt | cmp - "$d/claves.txt"
```

`apksigner` está en las build-tools del SDK de Android. La prueba de humo se repite en un emulador
arrancado sin la app instalada (sin wallet, la app abre en la bienvenida): `bash
scripts/smoke_emulator.sh <APK> <carpeta>` deja en la carpeta la captura, el volcado de la interfaz y
el registro, y dice si pasa. Borra el registro del dispositivo: no es para un teléfono de uso diario.

## Comprobar una versión sin GitHub

**El tag.** Desde la copia de la rama principal, como queda al clonar, y no después de hacer
`git checkout` del tag: la copia del script que trae el tag la escribe quien lo crea. En un clon que
ya tenías, después del `git fetch`: `git switch main && git merge --ff-only refs/remotes/origin/main`.

```bash
git clone https://github.com/<dueño>/Protocolo_Raiz && cd Protocolo_Raiz
git fetch origin "+refs/heads/main:refs/remotes/origin/main" "+refs/tags/v0.5.0-alpha.1:refs/tags/v0.5.0-alpha.1"
bash scripts/verify-tag.sh v0.5.0-alpha.1
```

Sale con 0 solo si el tag tiene una de las formas de D-49, es anotado, su única firma es SSH y de
una llave del `allowed_signers` de la rama principal (no del tag), lo firmado es ese tag y apunta a
un commit de la rama principal y, en un alpha, ese commit dice la versión: la `release` de los dos
JSON de su despliegue. Los lee sin un lector de JSON: si no puede leer la versión sin ambigüedad,
falla y dice por qué. Lo que prueba es que quien tiene la clave secreta de una llave de la lista
firmó ese tag sobre ese commit; no prueba quién controla el repositorio, porque quien puede escribir
en `main` puede cambiar la lista.

**Los adjuntos de un alpha.** Se descargan del Release a una carpeta junto al clon, desde su
página o con `gh release download`. Todo lo que sigue se corre desde la raíz del clon: `git
archive` toma las rutas desde la carpeta en la que se corre.

```bash
gh release download v0.5.0-alpha.1 --repo <dueño>/Protocolo_Raiz --dir ../release-v0.5.0-alpha.1
(cd ../release-v0.5.0-alpha.1 && sha256sum --check SHA256SUMS)
```

Que son los del tag, rehechos sin red desde el repositorio:

```bash
t=refs/tags/v0.5.0-alpha.1
mkdir ../rehechos
git cat-file blob "$t:manifest.json" > ../rehechos/manifest.json
git cat-file blob "$t:deployments.json" > ../rehechos/deployments.json
git cat-file blob "$t:evidence/e2/REPORT.md" > ../rehechos/REPORT.md
git cat-file blob "$t:contracts/key-classes.json" > ../rehechos/key-classes.json
git -c core.autocrlf=false -c core.eol=lf -c tar.umask=0002 \
  archive --format=tar --output=../rehechos/evidence-e2.tar "$t" evidence/e2
(cd ../rehechos && grep -v '\.wasm$' ../release-v0.5.0-alpha.1/SHA256SUMS | sha256sum --check)
```

Y que los cinco Wasm son los del manifiesto (con `jq`):

```bash
(cd ../release-v0.5.0-alpha.1 && jq -r '.contracts | to_entries[] | "\(.value.wasmSha256)  \(.key).wasm"' manifest.json | sha256sum --check)
```

En el alpha de `pocket` cambian los archivos, y el Wasm es uno solo:

```bash
gh release download v0.6.0-alpha.1 --repo <dueño>/Protocolo_Raiz --dir ../release-v0.6.0-alpha.1
t=refs/tags/v0.6.0-alpha.1
mkdir ../rehechos-pocket
git cat-file blob "$t:deployments.pocket.json" > ../rehechos-pocket/deployments.pocket.json
git cat-file blob "$t:evidence/s3/d1/manifest.json" > ../rehechos-pocket/manifest.json
git cat-file blob "$t:evidence/s3/d1/REPORT.md" > ../rehechos-pocket/REPORT.md
git cat-file blob "$t:contracts/vectors/pocket/key-classes.json" > ../rehechos-pocket/key-classes.json
git -c core.autocrlf=false -c core.eol=lf -c tar.umask=0002 \
  archive --format=tar --output=../rehechos-pocket/evidence-s3-d1.tar "$t" evidence/s3/d1
(cd ../rehechos-pocket && grep -v '\.wasm$' ../release-v0.6.0-alpha.1/SHA256SUMS | sha256sum --check)
(cd ../release-v0.6.0-alpha.1 && jq -j '"\(.wasmHash)  pocket.wasm"' deployments.pocket.json | sha256sum --check)
```

El tar sale igual en cualquier máquina: `git archive` de un commit pone a cada entrada la fecha
del commit y dueño root, guarda el commit en la cabecera y no comprime; y la orden fija el fin de
línea, que si no dependería de la configuración de git de cada uno. Los Wasm se pueden
recompilar con `contracts/scripts/build-wasm.sh` en el commit que nombra el manifiesto
(`tools/evidence/README.md`), y la evidencia se vuelve a verificar con `verify --check` de
`tools/evidence`, también sin red.

Con GitHub, además: `gh attestation verify pool.wasm --repo <dueño>/Protocolo_Raiz
--signer-workflow <dueño>/Protocolo_Raiz/.github/workflows/deploy-testnet.yml --source-ref
refs/heads/main` para cada Wasm (el de `pocket` lo firma `deploy-pocket.yml`), y
`gh release verify v0.5.0-alpha.1` y `gh release verify-asset v0.5.0-alpha.1 <archivo>` para el
Release.

## Releases inmutables

Los Releases se publican inmutables (D-02), con el ajuste "Enable release immutability" que pone
una persona en el repositorio (ver arriba). Una vez publicado un Release, su tag no se puede mover
y sus adjuntos no se pueden cambiar ni borrar; aunque se borre el Release, ese nombre de tag no se
puede volver a usar. Un borrador no es inmutable: por eso lo publica una persona después de
revisarlo, y si algo sale mal después de publicar, lo que sigue es otra versión. `SHA256SUMS` lo
escribe el mismo workflow que sube los adjuntos: detecta una descarga a medias o un archivo
cambiado por error, no a alguien que controle el Release; eso lo impide que el Release sea
inmutable.
