#!/usr/bin/env bash
# Prueba de scripts/wasm-size.sh: la puerta de presupuesto de los Wasm (D-46).
#
# Uso:  bash scripts/wasm-size.test.sh        (desde contracts/, o con cualquier ruta)
#
# Fabrica Wasm de mentira con tamaños exactos y comprueba el código de salida, la tabla y
# los mensajes. No compila nada ni usa la red. Sale con 1 si alguna comprobación falla.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
script="$here/wasm-size.sh"
workspace="$(cd "$here/.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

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

# Crea un archivo de exactamente $2 bytes.
make_wasm() {
  head -c "$2" /dev/zero >"$1"
}

# Ejecuta la puerta y deja el código en $code, la salida en $out y los errores en $err.
run() {
  out="$("$BASH" "$script" "$@" 2>"$tmp/stderr")"
  code=$?
  err="$(cat "$tmp/stderr")"
}

expect_code() {
  if [ "$code" -eq "$2" ]; then ok "$1"; else ko "$1" "código $code, se esperaba $2" "salida: $out" "errores: $err"; fi
}

expect_in() {
  case "$3" in
    *"$2"*) ok "$1" ;;
    *) ko "$1" "no aparece «$2» en:" "$3" ;;
  esac
}

expect_not_in() {
  case "$3" in
    *"$2"*) ko "$1" "aparece «$2» en:" "$3" ;;
    *) ok "$1" ;;
  esac
}

# --- Presupuesto de prueba: límites 1150 y 10129 (8808 × 1,15 = 10129,2: se redondea hacia abajo).
budget="$tmp/budget.txt"
printf '# comentario\n\nalfa 1000\nbeta 8808   # con comentario al final\n' >"$budget"

dir="$tmp/dentro"
mkdir "$dir"
make_wasm "$dir/alfa.wasm" 900
make_wasm "$dir/beta.wasm" 9000
run "$dir" "$budget"
expect_code "dentro del límite: sale con 0" 0
expect_in "dentro del límite: fila de alfa con tamaño, v1, límite y margen" "| \`alfa\` | 900 | 1000 | 1150 | 250 |" "$out"
expect_in "dentro del límite: fila de beta con tamaño, v1, límite y margen" "| \`beta\` | 9000 | 8808 | 10129 | 1129 |" "$out"
expect_in "dentro del límite: la fila lleva el SHA-256 del archivo" "\`$(sha256sum "$dir/alfa.wasm" | cut -d ' ' -f 1)\`" "$out"
expect_in "dentro del límite: la tabla tiene cabecera" "| Contrato | Bytes | Wasm de v1 | Límite | Margen | SHA-256 |" "$out"
expect_not_in "dentro del límite: no dice que algo se sale" "Fuera de presupuesto" "$out"
[ -z "$err" ] && ok "dentro del límite: no escribe errores" || ko "dentro del límite: no escribe errores" "$err"

dir="$tmp/justo"
mkdir "$dir"
make_wasm "$dir/alfa.wasm" 1150
make_wasm "$dir/beta.wasm" 10129
run "$dir" "$budget"
expect_code "justo en el límite: sale con 0" 0
expect_in "justo en el límite: margen 0" "| \`alfa\` | 1150 | 1000 | 1150 | 0 |" "$out"
expect_in "justo en el límite: el 15 % se redondea hacia abajo (10129)" "| \`beta\` | 10129 | 8808 | 10129 | 0 |" "$out"

dir="$tmp/uno-mas"
mkdir "$dir"
make_wasm "$dir/alfa.wasm" 1150
make_wasm "$dir/beta.wasm" 10130
run "$dir" "$budget"
expect_code "un byte de más: sale con 1" 1
expect_in "un byte de más: el error nombra el contrato y los bytes" "Error: beta supera su límite por 1 bytes (10130 > 10129)" "$err"
expect_in "un byte de más: la tabla lo marca" "| \`beta\` | 10130 | 8808 | 10129 | **supera por 1** |" "$out"
expect_in "un byte de más: la tabla sigue mostrando el que sí cabe" "| \`alfa\` | 1150 | 1000 | 1150 | 0 |" "$out"
expect_in "un byte de más: el resumen dice que está fuera de presupuesto" "Fuera de presupuesto" "$out"

dir="$tmp/los-dos"
mkdir "$dir"
make_wasm "$dir/alfa.wasm" 2000
make_wasm "$dir/beta.wasm" 20000
run "$dir" "$budget"
expect_code "los dos de más: sale con 1" 1
expect_in "los dos de más: error del primero" "Error: alfa supera su límite por 850 bytes (2000 > 1150)" "$err"
expect_in "los dos de más: error del segundo" "Error: beta supera su límite por 9871 bytes (20000 > 10129)" "$err"

dir="$tmp/falta"
mkdir "$dir"
make_wasm "$dir/alfa.wasm" 900
run "$dir" "$budget"
expect_code "falta un Wasm: sale con 2" 2
expect_in "falta un Wasm: dice cuál" "falta «beta.wasm»" "$err"

dir="$tmp/sobra"
mkdir "$dir"
make_wasm "$dir/alfa.wasm" 900
make_wasm "$dir/beta.wasm" 9000
make_wasm "$dir/gamma.wasm" 10
run "$dir" "$budget"
expect_code "un Wasm sin línea en el presupuesto: sale con 2" 2
expect_in "un Wasm sin línea en el presupuesto: dice cuál" "«gamma.wasm» no tiene línea en el presupuesto" "$err"

dir="$tmp/dentro"
for bad in "alfa mil" "alfa 0" "alfa 1000 2000" "alfa -5" "Alfa 1000" "alfa" "alfa 01000" "alfa 1e3"; do
  printf '%s\nbeta 8808\n' "$bad" >"$tmp/malo.txt"
  run "$dir" "$tmp/malo.txt"
  expect_code "presupuesto mal escrito («$bad»): sale con 2" 2
  expect_in "presupuesto mal escrito («$bad»): lo dice" "mal escrita" "$err"
done

printf 'alfa 1000\nbeta 8808\nalfa 2000\n' >"$tmp/doble.txt"
run "$dir" "$tmp/doble.txt"
expect_code "contrato repetido en el presupuesto: sale con 2" 2
expect_in "contrato repetido en el presupuesto: lo dice" "nombra dos veces a «alfa»" "$err"

# Con el directorio también vacío: sin esta comprobación saldría una tabla sin filas y un 0.
printf '# solo comentarios\n\n' >"$tmp/vacio.txt"
mkdir "$tmp/nada"
run "$tmp/nada" "$tmp/vacio.txt"
expect_code "presupuesto vacío: sale con 2" 2
expect_in "presupuesto vacío: lo dice" "no nombra ningún contrato" "$err"

printf 'alfa 1000\r\nbeta 8808\r\n' >"$tmp/crlf.txt"
run "$dir" "$tmp/crlf.txt"
expect_code "presupuesto con fin de línea de Windows: sale con 0" 0
expect_in "presupuesto con fin de línea de Windows: mismos límites" "| \`beta\` | 9000 | 8808 | 10129 | 1129 |" "$out"

printf 'alfa 1000\nbeta 8808' >"$tmp/sin-salto.txt"
run "$dir" "$tmp/sin-salto.txt"
expect_code "presupuesto sin salto de línea final: sale con 0" 0
expect_in "presupuesto sin salto de línea final: lee la última línea" "| \`beta\` | 9000 |" "$out"

run "$tmp/no-existe" "$budget"
expect_code "directorio que no existe: sale con 2" 2
run "$dir" "$tmp/no-existe.txt"
expect_code "presupuesto que no existe: sale con 2" 2
run
expect_code "sin argumentos: sale con 2" 2

# --- El presupuesto de verdad nombra exactamente los crates del workspace que compilan a Wasm.
expected="$(
  for manifest in "$workspace"/*/Cargo.toml; do
    grep -q 'cdylib' "$manifest" || continue
    sed -n 's/^name *= *"\([^"]*\)".*/\1/p' "$manifest" | tr -d '\r' | head -n 1
  done | sort
)"
listed="$(sed -e 's/\r$//' -e 's/#.*//' "$workspace/wasm-budget.txt" | awk 'NF { print $1 }' | sort)"
if [ -n "$expected" ] && [ "$expected" = "$listed" ]; then
  ok "el presupuesto de verdad nombra los crates que compilan a Wasm, y solo esos"
else
  ko "el presupuesto de verdad nombra los crates que compilan a Wasm, y solo esos" "crates con cdylib: $(echo $expected)" "presupuesto: $(echo $listed)"
fi

# --- Con el presupuesto de verdad (el que se usa si no se pasa otro): cada contrato justo en
# su límite pasa, y con un byte más no.
dir="$tmp/real"
mkdir "$dir"
while read -r name base; do
  make_wasm "$dir/$name.wasm" $((base * 115 / 100))
done < <(sed -e 's/\r$//' -e 's/#.*//' "$workspace/wasm-budget.txt" | awk 'NF { print $1, $2 }')
run "$dir"
expect_code "presupuesto de verdad, todos justo en su límite: sale con 0" 0
expect_in "presupuesto de verdad: el Pool cabe hasta 24232 bytes" "| \`pool\` | 24232 | 21072 | 24232 | 0 |" "$out"
expect_in "presupuesto de verdad: el Treasury cabe hasta 10129 bytes" "| \`treasury\` | 10129 | 8808 | 10129 | 0 |" "$out"
make_wasm "$dir/pool.wasm" 24233
run "$dir"
expect_code "presupuesto de verdad, el Pool con un byte de más: sale con 1" 1
expect_in "presupuesto de verdad, el Pool con un byte de más: lo dice" "Error: pool supera su límite por 1 bytes (24233 > 24232)" "$err"

echo
echo "$passed comprobaciones pasan, $failed fallan"
[ "$failed" -eq 0 ]
