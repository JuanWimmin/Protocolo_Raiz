#!/usr/bin/env bash
# Los tests de los contratos, como los corre CI: compila los cinco Wasm dos veces y después
# corre cargo test.
#
# Uso, desde contracts/:  bash scripts/test.sh [argumentos de cargo test]
#
# Sin argumentos corre todo el workspace (--workspace). Con argumentos se los pasa a cargo test
# tal cual, por ejemplo `bash scripts/test.sh -p raiz-upgrade`.
#
# Los dos juegos de Wasm:
#   target/wasm/          los cinco contratos (stellar contract build --locked)
#   target/wasm-fixture/  los mismos con la feature upgrade-fixture, que solo cambia version()
#
# Los tests de actualización (CT-UPG, crate upgrade/) registran cada contrato desde el primero y
# lo actualizan al segundo. Sin ellos, esos tests fallan diciendo qué Wasm falta. Si los dos
# juegos fueran iguales, también fallan: después de actualizar, cada contrato tiene que responder
# 3 a version(), y el Wasm que se despliega responde 2. Hace falta stellar-cli 30 o posterior; CI
# usa la versión fijada en .github/workflows/contracts.yml.
#
# Los dos juegos se compilan en target/wasm32v1-none/release antes de copiarse a su carpeta. El
# de target/wasm/ va al final, para que en esa carpeta quede el código sin la feature. El despliegue
# de v2 no usa ninguno de los dos: compila en la imagen fijada con scripts/build-wasm.sh.
set -euo pipefail

cd "$(dirname "$0")/.."

stellar contract build --locked --features upgrade-fixture --out-dir target/wasm-fixture
stellar contract build --locked --out-dir target/wasm

if [ "$#" -eq 0 ]; then
  set -- --workspace
fi
cargo test --locked "$@"
