#!/usr/bin/env bash
# Comprueba el tag de una versión del monorepo antes de publicarla, o después, por quien la
# recibe (D-02 y D-49 del plan del SOW 2). No usa GitHub: solo git y ssh-keygen.
#
#   bash scripts/verify-tag.sh v0.5.0-alpha.1          # contra origin/main
#   bash scripts/verify-tag.sh v0.5.0-beta.1 main      # contra otra rama principal
#
# La rama principal se da por su nombre y nunca es un tag: con barra es la de un remoto
# (origin/main es refs/remotes/origin/main) y sin barra, una rama local (main es
# refs/heads/main). También vale el nombre completo: refs/heads/… o refs/remotes/….
#
# Tiene que cumplirse todo:
#   1. El tag tiene una de las formas de D-49: vX.Y.Z-alpha.N, vX.Y.Z-beta.N, vX.Y.Z-rc.N o
#      vX.Y.Z.
#   2. Es un tag anotado (un tag ligero no puede llevar firma).
#   3. Lo firma una llave SSH de `allowed_signers`, y esa es su única firma: una firma OpenPGP o
#      X.509 no vale, tenga el llavero que tenga quien comprueba. El archivo se lee de la rama
#      principal, no del tag: un tag no puede traer consigo la llave que lo da por bueno.
#   4. Lo firmado es ese tag: el objeto firmado lleva ese mismo nombre y apunta a un commit. La
#      firma de un alpha, una beta o una candidata no vale para otro tag.
#   5. Dice la versión de su commit:
#      - un alpha es el despliegue de los contratos: el tag es el campo "release" de
#        deployments.json y de manifest.json;
#      - en una beta, una candidata o la final, X.Y.Z es el versionName de la app
#        (android/app/build.gradle.kts).
#   6. El commit del tag está en la rama principal.
#
# Sale con 0 si todo se cumple, con 1 en cuanto algo no y con 2 si falta el tag. En GitHub
# Actions deja en las salidas del paso: tag (sin la v), version (X.Y.Z), commit, prerelease
# (true salvo en la final) y kind (alpha, beta, rc o final).
set -euo pipefail
# Lo que se compara aquí son bytes: el veredicto no depende del idioma de quien comprueba.
export LC_ALL=C

tag="${1:-}"
main="${2:-origin/main}"
if [ -z "$tag" ]; then
  echo "Uso: bash scripts/verify-tag.sh <tag> [rama principal, por defecto origin/main]" >&2
  exit 2
fi

fail() {
  echo "verify-tag: $1" >&2
  if [ -n "${GITHUB_ACTIONS:-}" ]; then echo "::error::$1"; fi
  exit 1
}

# Lee el campo "release" de deployments.json o de manifest.json sin un lector de JSON (aquí solo
# hay git y ssh-keygen): da por buena solo la forma en que los escribe tools/evidence
# (JSON.stringify con dos espacios) y, ante cualquier otra, no dice nada y sale con 1.
#   - La primera línea es "{".
#   - "release" está una sola vez en todo el archivo, y el archivo no lleva ningún \u, ni
#     siquiera dentro de un texto: con un escape, otra clave se llamaría igual sin parecerlo, y
#     distinguir un escape de una barra escapada seguida de una u pide un lector de JSON.
#   - Está en su propia línea de primer nivel: dos espacios, la clave y su valor.
#   - Antes de ella solo hay claves de primer nivel con un valor simple: ningún objeto ni lista
#     que pudiera seguir abierto.
json_release() {
  local text="$1" rest line first=1
  local simple='^  "[^"\\]+": ("([^"\\]|\\.)*"|-?[0-9][0-9.eE+-]*|true|false|null),$'
  local wanted='^  "release": "([0-9A-Za-z.+-]+)",?$'
  rest="${text#*\"release\"}"
  if [ "$rest" = "$text" ]; then return 1; fi
  case "$rest" in *'"release"'*) return 1 ;; esac
  case "$text" in *'\u'*) return 1 ;; esac
  while IFS= read -r line; do
    if [ "$first" = 1 ]; then
      first=0
      if [ "$line" != "{" ]; then return 1; fi
    elif [[ "$line" =~ $wanted ]]; then
      printf '%s' "${BASH_REMATCH[1]}"
      return 0
    elif ! [[ "$line" =~ $simple ]]; then
      return 1
    fi
  done <<< "$text"
  return 1
}

# Lee el versionName de android/app/build.gradle.kts sin un intérprete de Kotlin: da por bueno
# solo un literal en su sitio y, ante cualquier otra forma, no dice nada y sale con 1.
#   - "versionName" está una sola vez en todo el archivo, sin distinguir mayúsculas: ni
#     versionNameSuffix, ni setVersionName, ni un comentario que lo nombre.
#   - Está en su propia línea, como versionName = "X.Y.Z": un texto entre comillas sin $ ni
#     barras, con un comentario // detrás si se quiere, y no una expresión que lo calcule (por
#     ejemplo, desde el tag).
#   - Está directamente en el bloque defaultConfig: entre "defaultConfig {" y su línea no se
#     abre ni se cierra ningún otro bloque.
gradle_version_name() {
  local text="$1" lower="${1,,}" rest line in_block=""
  local opening='^[[:space:]]*defaultConfig[[:space:]]*\{[[:space:]]*$'
  local wanted='^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([0-9A-Za-z.+-]+)"[[:space:]]*(//.*)?$'
  rest="${lower#*versionname}"
  if [ "$rest" = "$lower" ]; then return 1; fi
  case "$rest" in *versionname*) return 1 ;; esac
  while IFS= read -r line; do
    if [[ "$line" =~ $opening ]]; then
      in_block=1
    elif [[ "${line,,}" == *versionname* ]]; then
      if [ -n "$in_block" ] && [[ "$line" =~ $wanted ]]; then
        printf '%s' "${BASH_REMATCH[1]}"
        return 0
      fi
      return 1
    elif [[ "$line" == *[{}]* ]]; then
      in_block=""
    fi
  done <<< "$text"
  return 1
}

form='^v([0-9]+\.[0-9]+\.[0-9]+)(-(alpha|beta|rc)\.[0-9]+)?$'
if ! [[ "$tag" =~ $form ]]; then
  fail "el tag $tag no tiene ninguna de las formas de D-49: vX.Y.Z-alpha.N, vX.Y.Z-beta.N, vX.Y.Z-rc.N o vX.Y.Z"
fi
base="${BASH_REMATCH[1]}"
kind="${BASH_REMATCH[3]:-final}"

# Cada nombre se resuelve UNA vez, por su referencia completa, y de ahí en adelante se trabaja
# con el objeto y no con el nombre. Para git un nombre corto es antes un tag que una rama: un tag
# llamado `main` u `origin/main` se haría pasar por la rama principal, y de él saldrían la lista
# de llaves y el "está en la rama principal".
if ! tag_object="$(git show-ref --verify --hash "refs/tags/$tag" 2> /dev/null)"; then
  fail "no existe el tag $tag en este repositorio (¿falta git fetch --tags?)"
fi

case "$main" in
  refs/heads/* | refs/remotes/*) main_ref="$main" ;;
  refs/*) fail "la rama principal tiene que ser una rama (refs/heads/… o refs/remotes/…), y $main no lo es" ;;
  */*) main_ref="refs/remotes/$main" ;;
  *) main_ref="refs/heads/$main" ;;
esac
if ! main_commit="$(git show-ref --verify --hash "$main_ref" 2> /dev/null)" ||
  ! main_commit="$(git rev-parse --quiet --verify "$main_commit^{commit}" 2> /dev/null)"; then
  fail "no existe la rama principal $main ($main_ref) en este repositorio"
fi

# El objeto del tag se lee una vez: de él salen la firma y lo que la firma cubre.
if ! object="$(git cat-file tag "$tag_object" 2> /dev/null)"; then
  fail "el tag $tag es ligero: no lleva firma. Hay que crearlo con git tag -s"
fi

# Los archivos se leen tal cual los guarda git (cat-file), sin filtros ni conversiones.
signers="$(mktemp)"
trap 'rm -f "$signers"' EXIT
if ! git cat-file blob "$main_commit:allowed_signers" > "$signers" 2> /dev/null; then
  fail "no hay archivo allowed_signers en $main: sin él no se puede decir quién firma las versiones"
fi

# Solo vale una firma, y SSH. git elige con qué programa comprueba una firma por cómo empieza, y
# una firma OpenPGP la da por buena el llavero de quien comprueba, sin mirar `allowed_signers`:
# aquí no llega a comprobarse.
unsigned="el tag $tag no lleva una firma válida de una llave de allowed_signers ($main)"
# Los bytes tal cual, para que el mismo tag dé el mismo veredicto en Windows y en Linux: con -U,
# el grep de Git Bash no quita el CR del final de cada línea; y con el punto del final, la
# sustitución no se lleva el CR junto con el último salto de línea (Git Bash quita "\r\n" ahí, y
# Linux solo "\n").
armor="$(printf '%s\n' "$object" | grep -aU '^-----BEGIN ' || true; printf .)"
armor="${armor%.}"
armor="${armor%$'\n'}"
case "$armor" in
  "-----BEGIN SSH SIGNATURE-----") ;;
  "") fail "$unsigned: no lleva firma" ;;
  *$'\r'*) fail "$unsigned: su firma lleva fines de línea CRLF, y git los escribe con LF" ;;
  *) fail "$unsigned: solo vale una firma SSH, y lleva otra o más de una" ;;
esac

if ! verified="$(git -c gpg.ssh.allowedSignersFile="$signers" verify-tag "$tag_object" 2>&1)"; then
  printf '%s\n' "$verified" >&2
  fail "$unsigned"
fi
# Lo que dice ssh-keygen al dar por buena la firma: quién firmó y con qué llave.
good='^Good "git" signature for [^ ]+ with [^ ]+ key [^ ]+$'
signature=""
while IFS= read -r line; do
  if [[ "$line" =~ $good ]]; then
    signature="$line"
    break
  fi
done <<< "$verified"
if [ -z "$signature" ]; then
  printf '%s\n' "$verified" >&2
  fail "$unsigned: git no la comprobó como una firma SSH"
fi

# Lo firmado es este tag y no otro. El objeto dice en sus tres primeras líneas a qué apunta y cómo
# se llama, y la firma las cubre; el nombre del que cuelga no lo cubre nadie:
# `git tag v0.5.0 v0.5.0-rc.1` no firma nada, cuelga de otro nombre el mismo objeto.
points_to="${object%%$'\n'*}"
rest="${object#*$'\n'}"
type_line="${rest%%$'\n'*}"
rest="${rest#*$'\n'}"
named="${rest%%$'\n'*}"
if [ "$named" != "tag $tag" ]; then
  signed="otro nombre"
  if [ "$named" != "${named#tag }" ] && [[ "${named#tag }" =~ $form ]]; then signed="el $named"; fi
  fail "el tag $tag no es lo que se firmó: el objeto firmado es $signed, y el nombre es parte de lo firmado"
fi
commit="$(git rev-parse --quiet --verify "$tag_object^{commit}" 2> /dev/null || true)"
if [ "$type_line" != "type commit" ] || [ -z "$commit" ] || [ "$points_to" != "object $commit" ]; then
  fail "el tag $tag no apunta a un commit: lo firmado tiene que ser el commit de la versión, no otro tag ni un archivo"
fi

if [ "$kind" = alpha ]; then
  # Un alpha es el despliegue: los dos archivos que deja deploy-testnet dicen su release.
  for file in deployments.json manifest.json; do
    if ! content="$(git cat-file blob "$commit:$file" 2> /dev/null)"; then
      fail "no hay $file en el commit del tag $tag: un alpha es un despliegue, y su commit trae deployments.json, manifest.json y evidence/e2/"
    fi
    case "$content" in
      *'"release"'*) ;;
      *) fail "el $file del commit del tag $tag no lleva el campo \"release\": un alpha se etiqueta sobre el commit que trae el despliegue de v2 que deja deploy-testnet" ;;
    esac
    if ! release="$(json_release "$content")"; then
      fail "no se puede leer sin ambigüedad el campo \"release\" de $file en el commit del tag $tag: tiene que estar como lo escribe tools/evidence, con \"release\" una sola vez en el archivo, en su línea de primer nivel y antes de cualquier objeto o lista, y sin ningún \\u en todo el archivo"
    fi
    if [ "$release" != "$tag" ]; then
      fail "el tag $tag no corresponde a la release $release de $file en su commit"
    fi
  done
  version="$base"
  source="el tag es la release de deployments.json y de manifest.json"
else
  # Una beta, una candidata o la final son de la app: X.Y.Z es su versionName.
  gradle="android/app/build.gradle.kts"
  if ! content="$(git cat-file blob "$commit:$gradle" 2> /dev/null)"; then
    fail "no hay $gradle en el commit del tag $tag"
  fi
  if ! version="$(gradle_version_name "$content")"; then
    fail "no se puede leer sin ambigüedad el versionName de $gradle en el commit del tag $tag: tiene que ser un literal, versionName = \"X.Y.Z\" en su propia línea dentro de defaultConfig, y \"versionName\" no puede aparecer más veces en el archivo (ni versionNameSuffix, ni setVersionName, ni en un comentario); si sale del tag o de otra expresión, este script no la adivina"
  fi
  if [ "$version" != "$base" ]; then
    fail "el tag $tag no corresponde al versionName $version de $gradle en su commit"
  fi
  source="el versionName de $gradle"
fi

if ! git merge-base --is-ancestor "$commit" "$main_commit"; then
  fail "el commit del tag $tag ($commit) no está en $main"
fi

prerelease=true
if [ "$kind" = final ]; then prerelease=false; fi

echo "tag:      $tag"
echo "tipo:     $kind"
echo "versión:  $version ($source)"
echo "commit:   $commit (está en $main)"
echo "firma:    $signature"

if [ -n "${GITHUB_OUTPUT:-}" ]; then
  {
    echo "tag=${tag#v}"
    echo "version=$version"
    echo "commit=$commit"
    echo "prerelease=$prerelease"
    echo "kind=$kind"
  } >> "$GITHUB_OUTPUT"
fi
