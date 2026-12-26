#!/usr/bin/env bash
# Informe de tamaño de los Wasm de los contratos y puerta de presupuesto (D-46 del plan del SOW 2).
#
# Uso:  wasm-size.sh <directorio con los .wasm> [<archivo de presupuesto>]
#
# Escribe en la salida estándar una tabla Markdown con una fila por contrato: tamaño, base,
# límite (la base más un 15 %, redondeado hacia abajo), margen y SHA-256. El presupuesto dice
# de dónde sale cada base.
#
# Códigos de salida:
#   0  todos los Wasm caben en su límite
#   1  algún Wasm supera su límite
#   2  no se puede decidir: falta un Wasm, hay uno que el presupuesto no nombra o el
#      presupuesto está mal escrito. Un contrato sin límite no pasa.
#
# Solo usa bash, wc y sha256sum: corre igual en CI y en Git Bash.
set -euo pipefail

readonly MARGIN_PERCENT=15

fail() {
  local code="$1"
  shift
  echo "Error: $*" >&2
  exit "$code"
}

[ "$#" -ge 1 ] && [ "$#" -le 2 ] || fail 2 "uso: wasm-size.sh <directorio con los .wasm> [<archivo de presupuesto>]"

dir="$1"
budget="${2:-$(dirname "$0")/../wasm-budget.txt}"

[ -d "$dir" ] || fail 2 "no existe el directorio «$dir»"
[ -f "$budget" ] || fail 2 "no existe el archivo de presupuesto «$budget»"

names=" "
rows=""
over=""

while IFS= read -r line || [ -n "$line" ]; do
  line="${line%$'\r'}"
  line="${line%%#*}"
  [ -n "${line//[[:space:]]/}" ] || continue

  read -r name base extra <<<"$line" || true
  if [ -n "${extra:-}" ] || ! [[ "${name:-}" =~ ^[a-z][a-z0-9_]*$ ]] || ! [[ "${base:-}" =~ ^[1-9][0-9]{0,8}$ ]]; then
    fail 2 "línea del presupuesto mal escrita: «$line» (se espera «<crate> <bytes de su base>»)"
  fi
  case "$names" in
    *" $name "*) fail 2 "el presupuesto nombra dos veces a «$name»" ;;
  esac
  names="$names$name "

  file="$dir/$name.wasm"
  [ -f "$file" ] || fail 2 "falta «$name.wasm» en «$dir»"

  size="$(wc -c <"$file" | tr -d '[:space:]')"
  limit=$((base * (100 + MARGIN_PERCENT) / 100))
  sha="$(sha256sum "$file" | cut -d ' ' -f 1)"

  if [ "$size" -gt "$limit" ]; then
    over="$over$name supera su límite por $((size - limit)) bytes ($size > $limit)"$'\n'
    margin="**supera por $((size - limit))**"
  else
    margin="$((limit - size))"
  fi
  rows="$rows| \`$name\` | $size | $base | $limit | $margin | \`$sha\` |"$'\n'
done <"$budget"

[ "$names" != " " ] || fail 2 "el presupuesto «$budget» no nombra ningún contrato"

for file in "$dir"/*.wasm; do
  [ -e "$file" ] || continue
  name="$(basename "$file" .wasm)"
  case "$names" in
    *" $name "*) ;;
    *) fail 2 "«$name.wasm» no tiene línea en el presupuesto «$budget»" ;;
  esac
done

echo "### Tamaño de los Wasm"
echo
echo "Límite de cada contrato: su base más un $MARGIN_PERCENT %, redondeado hacia abajo. La base es el Wasm de v1 o, en \`pocket\`, que no tiene v1, su tamaño al escribirlo. Tamaños en bytes."
echo
echo "| Contrato | Bytes | Base | Límite | Margen | SHA-256 |"
echo "|---|---:|---:|---:|---:|---|"
printf '%s' "$rows"

if [ -n "$over" ]; then
  echo
  echo "**Fuera de presupuesto.**"
  printf 'Error: %s\n' "${over%$'\n'}" | sed '2,$s/^/Error: /' >&2
  exit 1
fi
