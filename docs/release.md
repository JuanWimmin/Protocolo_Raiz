# Publicar y comprobar una versión

> **Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Cómo se firma y se publica una versión del monorepo, qué comprueba el workflow
[`release`](../.github/workflows/release.yml) y cómo la comprueba quien la recibe, sin fiarse de
GitHub. Plan del SOW 2: D-02 (tags firmados con una llave SSH, `allowed_signers` en el repositorio,
releases inmutables) y D-49 (una sola línea de versiones para contratos y app).

| Tag | Qué es | Qué tiene que decir su commit | Qué hace `release` |
|---|---|---|---|
| `v0.5.0-alpha.1` (E2) | El despliegue de los contratos en testnet | La `release` de `deployments.json` y de `manifest.json` es el tag | Comprueba el tag, la evidencia y los Wasm, y deja un Release en borrador |
| `v0.5.0-beta.1` (E3), `v0.5.0-rc.1` (E4), `v0.5.0` | La app | El `versionName` de `android/app/build.gradle.kts` es `0.5.0` | Solo comprueba el tag: el APK y su Release son de `android-release.yml` (plan, 9.2) |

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
Una beta, una candidata o la final, cuando el `versionName` de `main` ya dice `X.Y.Z`.

```bash
git fetch origin "+refs/heads/main:refs/remotes/origin/main"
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
4. `draft`: el Release **en borrador**, marcado como prelanzamiento, con esos adjuntos y notas que
   enlazan el REPORT, el manifiesto y el commit. Es el único job que puede escribir en el
   repositorio. Lo publica una persona; si se repite la pasada, el borrador anterior se sustituye.

Antes de publicar el borrador, quien lo publica mira que el run de `contracts` sobre el commit
etiquetado esté en verde (plan, 7.5): el workflow `release` no lo comprueba.

## Comprobar una versión sin GitHub

**El tag.** Desde la copia de la rama principal, como queda al clonar, y no después de hacer
`git checkout` del tag: la copia del script que trae el tag la escribe quien lo crea.

```bash
git clone https://github.com/<dueño>/Protocolo_Raiz && cd Protocolo_Raiz
git fetch origin "+refs/heads/main:refs/remotes/origin/main" "+refs/tags/v0.5.0-alpha.1:refs/tags/v0.5.0-alpha.1"
bash scripts/verify-tag.sh v0.5.0-alpha.1
```

Sale con 0 solo si el tag tiene una de las formas de D-49, es anotado, su única firma es SSH y de
una llave del `allowed_signers` de la rama principal (no del tag), lo firmado es ese tag y apunta a
un commit, ese commit dice la versión (la `release` de los dos JSON en un alpha, el `versionName`
en lo demás) y está en la rama principal. Lee los archivos sin un lector de JSON ni de Kotlin: si
no puede leer la versión sin ambigüedad, falla y dice por qué. Lo que prueba es que quien tiene la
clave secreta de una llave de la lista firmó ese tag sobre ese commit; no prueba quién controla el
repositorio, porque quien puede escribir en `main` puede cambiar la lista.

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

El tar sale igual en cualquier máquina: `git archive` de un commit pone a cada entrada la fecha
del commit y dueño root, guarda el commit en la cabecera y no comprime; y la orden fija el fin de
línea, que si no dependería de la configuración de git de cada uno. Los Wasm se pueden
recompilar con `contracts/scripts/build-wasm.sh` en el commit que nombra el manifiesto
(`tools/evidence/README.md`), y la evidencia se vuelve a verificar con `verify --check` de
`tools/evidence`, también sin red.

Con GitHub, además: `gh attestation verify pool.wasm --repo <dueño>/Protocolo_Raiz
--signer-workflow <dueño>/Protocolo_Raiz/.github/workflows/deploy-testnet.yml --source-ref
refs/heads/main` para cada Wasm, y `gh release verify v0.5.0-alpha.1` y
`gh release verify-asset v0.5.0-alpha.1 <archivo>` para el Release.

## Releases inmutables

Los Releases se publican inmutables (D-02), con el ajuste "Enable release immutability" que pone
una persona en el repositorio (ver arriba). Una vez publicado un Release, su tag no se puede mover
y sus adjuntos no se pueden cambiar ni borrar; aunque se borre el Release, ese nombre de tag no se
puede volver a usar. Un borrador no es inmutable: por eso lo publica una persona después de
revisarlo, y si algo sale mal después de publicar, lo que sigue es otra versión. `SHA256SUMS` lo
escribe el mismo workflow que sube los adjuntos: detecta una descarga a medias o un archivo
cambiado por error, no a alguien que controle el Release; eso lo impide que el Release sea
inmutable.
