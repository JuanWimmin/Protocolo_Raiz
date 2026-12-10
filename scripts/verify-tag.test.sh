#!/usr/bin/env bash
# Prueba de scripts/verify-tag.sh: la comprobación del tag de una versión (D-02 y D-49 del plan
# del SOW 2). Es lo primero que hace el workflow release y lo que corre quien recibe la versión.
#
# Uso:  bash scripts/verify-tag.test.sh        (desde cualquier directorio)
#
# Con git y ssh-keygen de verdad, sobre repositorios temporales: las llaves son de usar y tirar,
# se crean en un directorio temporal y se borran al terminar, y los tags se firman con
# `git tag -s` y gpg.format=ssh. No usa la red ni la configuración de git de quien lo corre.
# Sale con 1 si alguna comprobación falla.
#
# El repositorio de prueba queda como el del workflow, o peor: HEAD es un commit que no está en
# la rama principal, y la carpeta de trabajo trae otro versionName, otra release y otra lista de
# llaves. El script no puede fiarse de nada de eso: todo lo lee del objeto del tag, de su commit
# y de la rama principal.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
script="$here/verify-tag.sh"
root="$(cd "$here/.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# Ni la configuración de quien lo corre ni la del sistema, ni las salidas del job de GitHub
# Actions que lo esté corriendo: solo lo que se dice aquí.
: > "$tmp/gitconfig"
export GIT_CONFIG_GLOBAL="$tmp/gitconfig" GIT_CONFIG_NOSYSTEM=1
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE GITHUB_ACTIONS GITHUB_OUTPUT

passed=0
failed=0

ok() {
  passed=$((passed + 1))
  echo "ok   $1"
}

ko() {
  failed=$((failed + 1))
  echo "FALLA $1"
  shift
  [ "$#" -eq 0 ] || printf '      %s\n' "$@"
}

# Si no se puede preparar el repositorio de prueba, no tiene sentido seguir.
die() {
  echo "FALLA preparando el repositorio de prueba: $*" >&2
  exit 1
}

# --- Ayudas sobre el repositorio de prueba ($repo).

g() { git -C "$repo" "$@"; }
# Con la identidad de prueba, que no es la de nadie.
gi() { git -C "$repo" -c user.name=Test -c user.email=test@example.invalid -c advice.nestedTag=false "$@"; }

# La ruta de un archivo del repositorio, con su carpeta ya creada.
at() {
  mkdir -p "$(dirname "$repo/$1")"
  printf '%s' "$repo/$1"
}

# Confirma todo lo que haya en la carpeta de trabajo y deja el commit en $last.
commit_all() {
  g add -A || die "git add ($1)"
  gi commit -q -m "$1" || die "git commit ($1)"
  last="$(g rev-parse HEAD)" || die "git rev-parse ($1)"
}

# signed_tag <nombre> <llave> <objeto>: firma un tag anotado con la llave, como lo hace una persona.
signed_tag() {
  gi -c gpg.format=ssh -c "user.signingkey=$keys/$2" tag -s "$1" -m "$1" "$3" || die "git tag -s $1"
}

# hang_tag <nombre> <archivo>: cuelga de refs/tags/<nombre> el objeto tag del archivo, byte a byte.
hang_tag() {
  local id
  id="$(g hash-object -t tag -w --stdin < "$2")" || die "git hash-object ($1)"
  g update-ref "refs/tags/$1" "$id" || die "git update-ref ($1)"
}

# tag_body <nombre> <commit> [<mensaje>]: el cuerpo de un objeto tag que apunta a un commit, que
# es lo que firma `git tag -s`.
tag_body() {
  printf 'object %s\ntype commit\ntag %s\ntagger Test <test@example.invalid> 1780000000 +0000\n\n%s' \
    "$2" "$1" "${3:-$1$'\n'}"
}

# sign_file <archivo>: la firma SSH de la mantenedora sobre ese archivo, como la escribe git.
sign_file() {
  ssh-keygen -Y sign -f "$keys/mantenedora" -n git "$1" > /dev/null 2>&1 || die "ssh-keygen -Y sign"
  cat "$1.sig"
}

# Un bloque con la forma de una firma OpenPGP. No lo comprueba nadie: basta con que esté.
pgp_block=$'-----BEGIN PGP SIGNATURE-----\n\niHUEABYKAB0WIQRZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZ\n=ZZZZ\n-----END PGP SIGNATURE-----\n'

# deployments.json y manifest.json como los escribe tools/evidence (JSON.stringify con dos
# espacios, las claves en el orden del esquema). El script solo lee "release".
deployments_json() {
  printf '{\n  "schema": "raiz-deployments/2",\n  "network": "testnet",\n  "networkPassphrase": "Test SDF Network ; September 2015",\n  "release": "%s",\n  "admin": "GAAA",\n  "asset": {\n    "contract": "CAAA",\n    "code": "USDC",\n    "issuer": "GBBB"\n  },\n  "contracts": {\n    "pool": {\n      "id": "CCCC",\n      "wasmHash": "%064d"\n    }\n  }\n}\n' "$1" 0
}
manifest_json() {
  printf '{\n  "schema": "raiz-manifest/1",\n  "network": "testnet",\n  "networkPassphrase": "Test SDF Network ; September 2015",\n  "release": "%s",\n  "commit": "%040d",\n  "build": {\n    "image": "docker.io/stellar/stellar-cli@sha256:%064d",\n    "cliVersion": "30.0.1",\n    "command": "cd contracts && stellar contract build --locked"\n  },\n  "payments": [\n    {\n      "name": "pago con aporte"\n    }\n  ],\n  "keyClassesSha256": "%064d"\n}\n' "$1" 0 0 0
}
# El deployments.json de v1, que es el que hay en main hasta el despliegue de v2: no lleva release.
deployments_v1_json() {
  printf '{\n  "network": "testnet",\n  "admin": "GAAA",\n  "pool": "CCCC",\n  "protocol_fee_bps": 50\n}\n'
}

# android/app/build.gradle.kts con el bloque defaultConfig como el de la app y el versionName que
# se diga. El segundo argumento, si lo hay, va dentro de defaultConfig en lugar de la línea del
# versionName, y el tercero, al final del bloque android.
gradle_kts() {
  local version_line="${2:-        versionName = \"$1\"}"
  printf 'android {\n    namespace = "com.raiz.app"\n    compileSdk = 35\n\n    defaultConfig {\n        applicationId = "com.raiz.app"\n        minSdk = 26\n        versionCode = 5\n%s\n\n        vectorDrawables { useSupportLibrary = true }\n    }\n%s}\n' \
    "$version_line" "${3:-}"
}

# --- Ayudas para correr el script.

# Corre el script desde $repo y deja el código en $code, la salida en $out, los errores en $err y
# lo que escribió en las salidas del paso (GITHUB_OUTPUT) en $outputs.
run() {
  : > "$tmp/salidas"
  out="$(cd "$repo" && GITHUB_OUTPUT="$tmp/salidas" "$BASH" "$script" "$@" 2> "$tmp/stderr")"
  code=$?
  err="$(cat "$tmp/stderr")"
  outputs="$(cat "$tmp/salidas")"
}

expect_code() {
  if [ "$code" -eq "$2" ]; then ok "$1"; else ko "$1" "código $code, se esperaba $2" "salida: $out" "errores: $err"; fi
}

expect_in() {
  case "$3" in
    *"$2"*) ok "$1" ;;
    *) ko "$1" "no aparece \"$2\" en:" "$3" ;;
  esac
}

expect_not_in() {
  case "$3" in
    *"$2"*) ko "$1" "aparece \"$2\" en:" "$3" ;;
    *) ok "$1" ;;
  esac
}

expect_eq() {
  if [ "$3" = "$2" ]; then ok "$1"; else ko "$1" "se esperaba:" "$2" "y es:" "$3"; fi
}

expect_match() {
  if [[ "$3" =~ $2 ]]; then ok "$1"; else ko "$1" "no casa con /$2/:" "$3"; fi
}

# rejects <qué> <mensaje> <argumentos del script...>: no vale. Sale con 1, dice el motivo en los
# errores y no da nada por bueno: ni la línea de la firma en la salida ni salidas del paso.
rejects() {
  local what="$1" message="$2"
  shift 2
  run "$@"
  expect_code "si $what, no vale: sale con 1" 1
  expect_in "si $what, no vale: dice por qué" "$message" "$err"
  expect_not_in "si $what, no vale: no da la firma por buena" "firma:" "$out"
  expect_eq "si $what, no vale: no escribe salidas del paso" "" "$outputs"
}

# accepts <qué> <tag> <rama> <tipo> <versión> <prerelease> <origen de la versión> <commit>: vale.
# Sale con 0, sin errores, dice tag, tipo, versión, commit y firma, y deja las cinco salidas.
accepts() {
  local what="$1" tag="$2" main="$3" kind="$4" version="$5" prerelease="$6" source="$7" commit="$8"
  run "$tag" "$main"
  expect_code "$what: sale con 0" 0
  expect_eq "$what: no escribe errores" "" "$err"
  expect_in "$what: dice el tag" "tag:      $tag" "$out"
  expect_in "$what: dice el tipo" "tipo:     $kind" "$out"
  expect_in "$what: dice la versión y de dónde sale" "versión:  $version ($source)" "$out"
  expect_in "$what: dice el commit y que está en la rama principal" "commit:   $commit (está en $main)" "$out"
  expect_match "$what: dice quién firma y con qué llave" 'firma:    Good "git" signature for mantenedora with ED25519 key SHA256:' "$out"
  expect_eq "$what: deja en las salidas del paso tag (sin la v), version, commit, prerelease y kind" \
    "tag=${tag#v}"$'\n'"version=$version"$'\n'"commit=$commit"$'\n'"prerelease=$prerelease"$'\n'"kind=$kind" "$outputs"
}

# --- Las llaves, de usar y tirar.
keys="$tmp/llaves"
mkdir -p "$keys"
# key <nombre>: crea la llave y deja su línea de allowed_signers en la salida.
key() {
  ssh-keygen -q -t ed25519 -N "" -C "$1" -f "$keys/$1" > /dev/null || die "ssh-keygen -t ed25519 ($1)"
  local type body
  read -r type body _ < "$keys/$1.pub"
  printf '%s namespaces="git" %s %s' "$1" "$type" "$body"
}
maintainer="$(key mantenedora)" && [ -n "$maintainer" ] || die "la llave de la mantenedora"
stranger="$(key otra-persona)" && [ -n "$stranger" ] || die "la llave de otra persona"

# --- El repositorio de prueba.
repo="$tmp/repo"
git init -q -b main "$repo" || die "git init"
g config core.autocrlf false

# El primer commit no tiene lista de llaves.
gradle_kts 0.5.0 > "$(at android/app/build.gradle.kts)"
deployments_json v0.5.0-alpha.1 > "$(at deployments.json)"
manifest_json v0.5.0-alpha.1 > "$(at manifest.json)"
commit_all "sin llaves todavía"
without_keys="$last"
g branch sin-llaves

# El segundo trae la llave de quien firma las versiones: es el de las versiones que valen.
printf '%s\n' "$maintainer" > "$(at allowed_signers)"
commit_all "llaves de quien firma las versiones"
released="$last"

signed_tag v0.5.0-alpha.1 mantenedora "$released"
signed_tag v0.5.0-beta.1 mantenedora "$released"
signed_tag v0.5.0-rc.1 mantenedora "$released"
signed_tag v0.5.0 mantenedora "$released"
signed_tag v0.5.0-alpha.2 mantenedora "$released" # firmado, pero el despliegue es la release v0.5.0-alpha.1
signed_tag v0.6.0-beta.1 mantenedora "$released"  # firmado, pero la app dice 0.5.0
signed_tag v0.6.0-rc.1 mantenedora "$released"
signed_tag v0.6.0 mantenedora "$released"
gi tag -a v0.5.0-rc.2 -m "anotado y sin firma" "$released" || die "git tag -a"
g tag v0.5.0-rc.3 "$released" || die "git tag (ligero)"
signed_tag v0.5.0-rc.4 otra-persona "$released" # firma válida, de una llave que no está en la lista
signed_tag 0.5.0 mantenedora "$released"         # sin la v
# El mismo objeto firmado, colgado de otro nombre: `git tag v0.5.0-rc.7 v0.5.0-rc.1` no firma nada.
g tag v0.5.0-rc.7 refs/tags/v0.5.0-rc.1 || die "git tag v0.5.0-rc.7"
# La firma del alpha colgada del nombre de una beta.
g tag v0.5.0-beta.2 refs/tags/v0.5.0-alpha.1 || die "git tag v0.5.0-beta.2"
# Firmado por quien debe, pero lo que firma es otro tag, no un commit.
signed_tag v0.5.0-rc.8 mantenedora refs/tags/v0.5.0-rc.1
# Con forma de firma OpenPGP: allowed_signers no la puede comprobar.
tag_body v0.5.0-rc.9 "$released" > "$tmp/cuerpo-rc9"
printf '%s' "$pgp_block" >> "$tmp/cuerpo-rc9"
hang_tag v0.5.0-rc.9 "$tmp/cuerpo-rc9"
# La firma SSH de la mantenedora, válida, sobre un cuerpo que ya trae otra firma.
tag_body v0.5.0-rc.10 "$released" "v0.5.0-rc.10"$'\n'"$pgp_block" > "$tmp/cuerpo-rc10"
sign_file "$tmp/cuerpo-rc10" > "$tmp/firma-rc10"
cat "$tmp/firma-rc10" >> "$tmp/cuerpo-rc10"
hang_tag v0.5.0-rc.10 "$tmp/cuerpo-rc10"
# La firma SSH de la mantenedora, válida, con las líneas de su bloque en CRLF: ssh-keygen la acepta.
tag_body v0.5.0-rc.14 "$released" > "$tmp/cuerpo-rc14"
sign_file "$tmp/cuerpo-rc14" > "$tmp/firma-rc14"
sed 's/$/\r/' "$tmp/firma-rc14" >> "$tmp/cuerpo-rc14"
hang_tag v0.5.0-rc.14 "$tmp/cuerpo-rc14"

# Un commit que no está en main: firmado por quien debe, pero fuera de la rama principal.
g checkout -q -b aparte || die "git checkout -b aparte"
printf 'trabajo sin fusionar\n' > "$(at nota.txt)"
commit_all "trabajo sin fusionar"
aside="$last"
signed_tag v0.5.0-rc.5 mantenedora "$aside"
# Un commit que se añade a sí mismo como firmante: el tag trae consigo la llave que lo daría por bueno.
printf '%s\n%s\n' "$maintainer" "$stranger" > "$(at allowed_signers)"
commit_all "me añado a la lista"
self_signed="$last"
signed_tag v0.5.0-rc.6 otra-persona "$self_signed"
g checkout -q main || die "git checkout main"

# build.gradle.kts de los que no se puede leer el versionName sin adivinar. Están en la rama
# principal y los firma quien debe: lo único que falla en ellos es cómo dicen su versión.
gradle_variant() {
  printf '%s\n' "$2" > "$(at android/app/build.gradle.kts)"
  commit_all "build.gradle.kts raro ($1)"
  signed_tag "$1" mantenedora "$last"
}
gradle_variant v0.5.0-rc.11 "$(gradle_kts x '        versionName = tagVersion')"
gradle_variant v0.5.0-rc.12 "$(gradle_kts 0.5.0 "" $'    buildTypes {\n        release {\n            versionNameSuffix = "-beta"\n        }\n    }\n')"
gradle_variant v0.5.0-rc.13 "$(gradle_kts x '        // la versión va en el sabor' $'    productFlavors {\n        create("demo") {\n            versionName = "0.5.0"\n        }\n    }\n')"
gradle_variant v0.5.0-rc.15 "$(gradle_kts x '        versionName = "0.5.$patch"')"
gradle_variant v0.5.0-rc.16 "$(gradle_kts x $'        // versionName: lo sube la pista de la app\n        versionName = "0.5.0"')"
gradle_variant v0.5.0-rc.18 "$(gradle_kts x '        versionName = "0.5.0" + suffix')"
gradle_variant v0.5.0-rc.19 "$(gradle_kts 0.5.0 "" $'    defaultConfig.setVersionName("0.6.0")\n')"
# Este sí se lee: un comentario de línea detrás del literal no cambia la versión.
gradle_variant v0.5.0-rc.20 "$(gradle_kts x '        versionName = "0.5.0" // sube con la app')"
commented="$last"
git -C "$repo" rm -q android/app/build.gradle.kts || die "git rm build.gradle.kts"
commit_all "sin build.gradle.kts"
signed_tag v0.5.0-rc.17 mantenedora "$last"
gradle_kts 0.5.0 > "$(at android/app/build.gradle.kts)"
commit_all "build.gradle.kts otra vez"

# Despliegues cuyo deployments.json o manifest.json no dicen el tag, o no lo dicen sin ambigüedad.
# release_variant <tag> <deployments.json o "-" para borrarlo> <manifest.json o "-">
release_variant() {
  local file content
  for file in deployments.json manifest.json; do
    if [ "$file" = deployments.json ]; then content="$2"; else content="$3"; fi
    if [ "$content" = "-" ]; then
      rm -f "$repo/$file"
    else
      printf '%s\n' "$content" > "$(at "$file")"
    fi
  done
  commit_all "despliegue raro ($1)"
  signed_tag "$1" mantenedora "$last"
}
release_variant v0.5.0-alpha.3 "$(deployments_json v0.5.0-alpha.3)" "$(manifest_json v0.5.0-alpha.9)"
release_variant v0.5.0-alpha.4 "$(deployments_v1_json)" "$(manifest_json v0.5.0-alpha.4)"
release_variant v0.5.0-alpha.5 "$(deployments_json v0.5.0-alpha.5)" -
release_variant v0.5.0-alpha.11 - "$(manifest_json v0.5.0-alpha.11)"
# JSON.parse se queda con la última de dos claves iguales; un lector que se fíe de la primera
# línea que se le parezca, con la primera.
release_variant v0.5.0-alpha.6 "$(deployments_json v0.5.0-alpha.6 | sed 's/^}$/  ,"\\u0072elease": "v6.6.6"\n}/')" "$(manifest_json v0.5.0-alpha.6)"
release_variant v0.5.0-alpha.7 "$(deployments_json v0.5.0-alpha.7 | sed 's/^  "admin": "GAAA",$/  "release": "v6.6.6",\n  "admin": "GAAA",/')" "$(manifest_json v0.5.0-alpha.7)"
release_variant v0.5.0-alpha.8 "$(printf '{\n  "schema": "raiz-deployments/2",\n  "asset": {\n    "code": "USDC"\n  },\n  "release": "v0.5.0-alpha.8"\n}')" "$(manifest_json v0.5.0-alpha.8)"
# Un \u que no es un escape (una barra escapada y una u): JSON.parse lo lee bien, pero aquí cuenta.
release_variant v0.5.0-alpha.10 "$(deployments_json v0.5.0-alpha.10 | sed 's/^  "admin": "GAAA",$/  "admin": "barra\\\\uno",/')" "$(manifest_json v0.5.0-alpha.10)"
release_variant v0.5.0-alpha.12 "$(deployments_json v0.5.0-alpha.12)" "$(manifest_json v0.5.0-alpha.12 | sed 's/^  "commit": /  "release": "v6.6.6",\n  "commit": /')"
deployments_json v0.5.0-alpha.1 > "$(at deployments.json)"
manifest_json v0.5.0-alpha.1 > "$(at manifest.json)"
commit_all "el despliegue otra vez"
tip="$last"

# Como en el workflow, o peor: HEAD en un commit de fuera de la rama principal, y en la carpeta de
# trabajo otra versión, otra release (sin confirmar) y la lista de llaves con la de otra persona.
g checkout -q --detach "$self_signed" || die "git checkout --detach"
gradle_kts 0.6.0 > "$(at android/app/build.gradle.kts)"
deployments_json v0.6.0-alpha.1 > "$(at deployments.json)"

# --- Las comprobaciones.

expect_eq "el repositorio de prueba tiene HEAD fuera de la rama principal" "$self_signed" "$(g rev-parse HEAD)"
if g merge-base --is-ancestor HEAD refs/heads/main; then
  ko "HEAD no está en la rama principal"
else
  ok "HEAD no está en la rama principal"
fi
expect_in "en la carpeta de trabajo hay otro versionName" 'versionName = "0.6.0"' "$(cat "$repo/android/app/build.gradle.kts")"
expect_in "en la carpeta de trabajo hay otra release" '"release": "v0.6.0-alpha.1"' "$(cat "$repo/deployments.json")"
expect_in "en la carpeta de trabajo, la lista de llaves trae la de otra persona" "otra-persona namespaces=" "$(cat "$repo/allowed_signers")"

# Lo que vale: las cuatro formas de D-49, firmadas por una llave de la lista, con su versión y en
# la rama principal.
deployed="el tag es la release de deployments.json y de manifest.json"
app="el versionName de android/app/build.gradle.kts"
accepts "un alpha, que es la release del despliegue" v0.5.0-alpha.1 main alpha 0.5.0 true "$deployed" "$released"
accepts "una beta, con el versionName de la app" v0.5.0-beta.1 main beta 0.5.0 true "$app" "$released"
accepts "una candidata" v0.5.0-rc.1 main rc 0.5.0 true "$app" "$released"
accepts "la versión final, que no es un prelanzamiento" v0.5.0 main final 0.5.0 false "$app" "$released"

# La forma del tag.
rejects "el tag no lleva la v" "el tag 0.5.0 no tiene ninguna de las formas de D-49: vX.Y.Z-alpha.N, vX.Y.Z-beta.N, vX.Y.Z-rc.N o vX.Y.Z" 0.5.0 main
rejects "al tag le falta el número de la beta" "no tiene ninguna de las formas" v0.5.0-beta main
rejects "el tag es un ensayo con otro nombre" "no tiene ninguna de las formas" v0.5.0-gamma.1 main
rejects "el tag está en mayúsculas" "no tiene ninguna de las formas" v0.5.0-RC.1 main
rejects "al tag le falta un número de la versión" "no tiene ninguna de las formas" v0.5-alpha.1 main
rejects "el tag trae algo más detrás" "no tiene ninguna de las formas" v0.5.0-alpha.1.1 main
rejects "el tag no existe" "no existe el tag v9.9.9" v9.9.9 main

# La firma.
rejects "el tag es anotado pero no lleva firma" "no lleva una firma válida de una llave de allowed_signers (main)" v0.5.0-rc.2 main
rejects "el tag es ligero" "el tag v0.5.0-rc.3 es ligero: no lleva firma" v0.5.0-rc.3 main
rejects "lo firma una llave que no está en la lista" "el tag v0.5.0-rc.4 no lleva una firma válida de una llave de allowed_signers (main)" v0.5.0-rc.4 main
rejects "lo firma una llave que su propio commit añade a la lista (la lista se lee de la rama principal, no del tag)" \
  "el tag v0.5.0-rc.6 no lleva una firma válida de una llave de allowed_signers (main)" v0.5.0-rc.6 main
rejects "lleva una firma OpenPGP" "no lleva una firma válida de una llave de allowed_signers (main): solo vale una firma SSH" v0.5.0-rc.9 main
rejects "lleva otra firma además de la SSH" "solo vale una firma SSH, y lleva otra o más de una" v0.5.0-rc.10 main
rejects "lleva la firma SSH con fines de línea CRLF (el mismo veredicto en Windows y en Linux)" \
  "su firma lleva fines de línea CRLF, y git los escribe con LF" v0.5.0-rc.14 main

# Lo firmado es ese tag.
rejects "es la firma de otro tag colgada de su nombre" \
  "el tag v0.5.0-rc.7 no es lo que se firmó: el objeto firmado es el tag v0.5.0-rc.1, y el nombre es parte de lo firmado" v0.5.0-rc.7 main
rejects "es la firma del alpha colgada del nombre de una beta" \
  "el tag v0.5.0-beta.2 no es lo que se firmó: el objeto firmado es el tag v0.5.0-alpha.1" v0.5.0-beta.2 main
rejects "apunta a otro tag y no a un commit" "el tag v0.5.0-rc.8 no apunta a un commit" v0.5.0-rc.8 main

# La versión de un alpha: la release del despliegue.
rejects "es un alpha que no es la release de deployments.json" \
  "el tag v0.5.0-alpha.2 no corresponde a la release v0.5.0-alpha.1 de deployments.json en su commit" v0.5.0-alpha.2 main
rejects "es un alpha que no es la release de manifest.json, aunque sí la de deployments.json" \
  "el tag v0.5.0-alpha.3 no corresponde a la release v0.5.0-alpha.9 de manifest.json en su commit" v0.5.0-alpha.3 main
rejects "es un alpha sobre un deployments.json de v1, sin release" \
  "el deployments.json del commit del tag v0.5.0-alpha.4 no lleva el campo \"release\"" v0.5.0-alpha.4 main
rejects "es un alpha sin manifest.json" "no hay manifest.json en el commit del tag v0.5.0-alpha.5" v0.5.0-alpha.5 main
rejects "es un alpha sin deployments.json" "no hay deployments.json en el commit del tag v0.5.0-alpha.11" v0.5.0-alpha.11 main
rejects "su deployments.json escribe la clave release con escapes" \
  "no se puede leer sin ambigüedad el campo \"release\" de deployments.json en el commit del tag v0.5.0-alpha.6" v0.5.0-alpha.6 main
rejects "su deployments.json lleva dos veces la clave release" \
  "no se puede leer sin ambigüedad el campo \"release\" de deployments.json" v0.5.0-alpha.7 main
rejects "su deployments.json pone la release detrás de un objeto" \
  "no se puede leer sin ambigüedad el campo \"release\" de deployments.json" v0.5.0-alpha.8 main
rejects "su deployments.json lleva un \\u en un texto, aunque no sea un escape" \
  "y sin ningún \\u en todo el archivo" v0.5.0-alpha.10 main
rejects "su manifest.json lleva dos veces la clave release" \
  "no se puede leer sin ambigüedad el campo \"release\" de manifest.json en el commit del tag v0.5.0-alpha.12" v0.5.0-alpha.12 main

# La versión de una beta, una candidata o la final: el versionName de la app.
rejects "es una beta de otra versión que la de la app" \
  "el tag v0.6.0-beta.1 no corresponde al versionName 0.5.0 de android/app/build.gradle.kts en su commit" v0.6.0-beta.1 main
rejects "es una candidata de otra versión que la de la app" "no corresponde al versionName 0.5.0" v0.6.0-rc.1 main
rejects "es la final de otra versión que la de la app" "el tag v0.6.0 no corresponde al versionName 0.5.0" v0.6.0 main
unreadable="no se puede leer sin ambigüedad el versionName de android/app/build.gradle.kts en el commit del tag"
rejects "el versionName sale de una expresión y no de un literal" "$unreadable v0.5.0-rc.11" v0.5.0-rc.11 main
rejects "el archivo lleva además un versionNameSuffix" "$unreadable v0.5.0-rc.12" v0.5.0-rc.12 main
rejects "el versionName no está en defaultConfig, sino en un bloque dentro" "$unreadable v0.5.0-rc.13" v0.5.0-rc.13 main
rejects "el versionName lleva una plantilla" "$unreadable v0.5.0-rc.15" v0.5.0-rc.15 main
rejects "un comentario nombra también el versionName" "$unreadable v0.5.0-rc.16" v0.5.0-rc.16 main
rejects "el versionName es un literal con algo más detrás" "$unreadable v0.5.0-rc.18" v0.5.0-rc.18 main
rejects "otra línea cambia el versionName con setVersionName" "$unreadable v0.5.0-rc.19" v0.5.0-rc.19 main
run v0.5.0-rc.11 main
expect_in "si el versionName sale de una expresión, el motivo dice que el script no la adivina" \
  "si sale del tag o de otra expresión, este script no la adivina" "$err"
accepts "un comentario // detrás del versionName no cambia la versión" v0.5.0-rc.20 main rc 0.5.0 true "$app" "$commented"
rejects "no hay build.gradle.kts de la app" "no hay android/app/build.gradle.kts en el commit del tag v0.5.0-rc.17" v0.5.0-rc.17 main

# La rama principal.
rejects "su commit no está en la rama principal" "el commit del tag v0.5.0-rc.5 ($aside) no está en main" v0.5.0-rc.5 main
rejects "la rama principal no tiene lista de llaves" "no hay archivo allowed_signers en sin-llaves" v0.5.0 sin-llaves
rejects "la rama principal no existe" "no existe la rama principal origin/main (refs/remotes/origin/main)" v0.5.0 origin/main
rejects "la rama principal que se da es un tag" \
  "la rama principal tiene que ser una rama (refs/heads/… o refs/remotes/…), y refs/tags/v0.5.0 no lo es" v0.5.0 refs/tags/v0.5.0
rejects "la rama principal que se da solo existe como tag" "no existe la rama principal v0.5.0 (refs/heads/v0.5.0)" v0.5.0 v0.5.0

# Un tag llamado como la rama principal no la sustituye: ni da por bueno lo de fuera ni deja sin
# valer lo legítimo. Para git, "main" es antes el tag que la rama.
g tag main "$self_signed" || die "git tag main"
rejects "un tag llamado main apunta a un commit de fuera, con la llave de otra persona en su lista" \
  "el tag v0.5.0-rc.6 no lleva una firma válida de una llave de allowed_signers (main)" v0.5.0-rc.6 main
run v0.5.0 main
expect_code "con un tag llamado main, la versión legítima sigue valiendo" 0
g tag -f main "$without_keys" > /dev/null 2>&1 || die "git tag -f main"
run v0.5.0 main
expect_code "con un tag llamado main en un commit sin lista de llaves, la versión legítima sigue valiendo" 0
expect_eq "con un tag llamado main en un commit sin lista de llaves, no escribe errores" "" "$err"
expect_in "con un tag llamado main, la rama principal es la rama" "commit:   $released (está en main)" "$out"
g tag -d main > /dev/null || die "git tag -d main"

# La rama principal se puede dar por su nombre completo; con barra, es la de un remoto; y si no
# se da, es origin/main.
g update-ref refs/remotes/espejo/main "$tip" || die "git update-ref espejo/main"
run v0.5.0 refs/heads/main
expect_code "la rama principal por su nombre completo: sale con 0" 0
expect_in "la rama principal por su nombre completo: la nombra así" "commit:   $released (está en refs/heads/main)" "$out"
run v0.5.0 espejo/main
expect_code "la rama principal de un remoto: sale con 0" 0
expect_in "la rama principal de un remoto: la nombra así" "commit:   $released (está en espejo/main)" "$out"
g update-ref -d refs/remotes/espejo/main || die "git update-ref -d espejo/main"
g update-ref refs/remotes/origin/main "$tip" || die "git update-ref origin/main"
run v0.5.0-alpha.1
expect_code "sin rama principal, es origin/main: sale con 0" 0
expect_in "sin rama principal, es origin/main: la nombra" "commit:   $released (está en origin/main)" "$out"
g update-ref -d refs/remotes/origin/main || die "git update-ref -d origin/main"

# En GitHub Actions el motivo sale además como anotación de error.
: > "$tmp/salidas"
out="$(cd "$repo" && GITHUB_ACTIONS=true GITHUB_OUTPUT="$tmp/salidas" "$BASH" "$script" v0.5.0-rc.3 main 2> /dev/null)"
code=$?
expect_code "en GitHub Actions, si no vale: sale con 1" 1
expect_in "en GitHub Actions, si no vale: el motivo sale como anotación de error" "::error::el tag v0.5.0-rc.3 es ligero" "$out"

run
expect_code "sin argumentos: sale con 2" 2
expect_in "sin argumentos: explica cómo se usa" "Uso: bash scripts/verify-tag.sh <tag>" "$err"

# --- Con los archivos de este repositorio: lo que el script sabe leer es lo que escriben la app y
# tools/evidence de verdad, no solo lo que fabrica este test.
repo="$tmp/real"
git init -q -b main "$repo" || die "git init (real)"
g config core.autocrlf false
# Como los guarda git: con `* text=auto`, sin CRLF aunque la copia de trabajo sea de Windows.
sed 's/\r$//' "$root/allowed_signers" > "$(at allowed_signers)"
sed 's/\r$//' "$root/android/app/build.gradle.kts" > "$(at android/app/build.gradle.kts)"
for file in deployments.json manifest.json; do
  if [ -f "$root/$file" ]; then sed 's/\r$//' "$root/$file" > "$(at "$file")"; fi
done
commit_all "los archivos de este repositorio"

# La lista de llaves de este repositorio no lleva la de este test: con ella, su firma no vale.
signed_tag v0.0.0-rc.91 mantenedora "$last"
rejects "lo firma una llave que no está en el allowed_signers de este repositorio" \
  "el tag v0.0.0-rc.91 no lleva una firma válida de una llave de allowed_signers (main)" v0.0.0-rc.91 main

# Con la llave de este test añadida al final, ssh-keygen lee bien el resto del archivo.
{ echo; printf '%s\n' "$maintainer"; } >> "$repo/allowed_signers"
commit_all "los archivos de este repositorio, con la llave de este test"
real="$last"

# El versionName como lo lee cualquiera, sin las reglas del script.
real_version="$(sed -n 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"\([^"]*\)"[[:space:]]*$/\1/p' "$repo/android/app/build.gradle.kts" | head -n 1)"
if [ -z "$real_version" ]; then
  ko "el build.gradle.kts de este repositorio escribe el versionName como un literal" \
    "ya no lo hace: verify-tag.sh no puede comprobar las betas, las candidatas ni la final (D-49) hasta que se decida de dónde sale la versión"
else
  signed_tag "v$real_version-rc.90" mantenedora "$real"
  run "v$real_version-rc.90" main
  expect_code "con el build.gradle.kts de este repositorio, una candidata de su versión vale" 0
  expect_in "con el build.gradle.kts de este repositorio, lee el mismo versionName que cualquiera" "versión:  $real_version ($app)" "$out"
fi

# La release como la lee cualquiera. Hasta que llega el despliegue de v2, deployments.json es el
# de v1, sin release: un alpha no pasa, y el script dice por qué.
real_release="$(sed -n 's/^  "release": "\([^"]*\)",$/\1/p' "$repo/deployments.json" 2> /dev/null | head -n 1)"
if [ -z "$real_release" ]; then
  signed_tag v0.0.0-alpha.90 mantenedora "$real"
  rejects "es un alpha sobre el deployments.json de este repositorio, que todavía es el de v1" \
    "el deployments.json del commit del tag v0.0.0-alpha.90 no lleva el campo \"release\"" v0.0.0-alpha.90 main
elif [[ "$real_release" =~ ^v[0-9]+\.[0-9]+\.[0-9]+-alpha\.[0-9]+$ ]]; then
  signed_tag "$real_release" mantenedora "$real"
  run "$real_release" main
  expect_code "con el deployments.json y el manifest.json de este repositorio, el alpha de su release vale" 0
  expect_in "con el deployments.json y el manifest.json de este repositorio, lee la release" "tag:      $real_release" "$out"
else
  ko "la release del deployments.json de este repositorio es un alpha" "es $real_release: el despliegue de contratos se etiqueta como alpha (D-49)"
fi

echo
echo "$passed comprobaciones pasan, $failed fallan"
[ "$failed" -eq 0 ]
