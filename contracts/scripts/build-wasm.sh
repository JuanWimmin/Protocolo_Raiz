#!/usr/bin/env bash
# Compila los contratos dentro de la imagen de stellar-cli fijada por digest. Es el único
# sitio donde viven la imagen y la orden de la compilación que se despliega: los leen el
# despliegue (.github/workflows/deploy-testnet.yml), la comprobación de compilación
# reproducible (verify-build en .github/workflows/evidence.yml) y quien quiera repetir la
# compilación que nombra un manifest.json.
#
# Uso (desde cualquier directorio):
#   build-wasm.sh                      compila y deja en contracts/wasm-out/ un .wasm por cada
#                                      contrato de wasm-budget.txt
#   build-wasm.sh --print-image        imprime la imagen
#   build-wasm.sh --print-cli-version  imprime la versión de stellar-cli que tiene que haber instalada
#   build-wasm.sh --print-command      imprime la orden exacta, desde la raíz del repositorio
#
# Necesita Docker, stellar-cli en la versión de abajo y cargo en el anfitrión: la CLI corre
# `cargo metadata` fuera del contenedor para saber qué paquetes compilar, y dentro compila con
# el toolchain por defecto de la imagen (RUSTUP_TOOLCHAIN=1.100.1 en la de la 30.0.1), no con
# el de contracts/rust-toolchain.toml. Monta contracts/ en /source: la ruta del anfitrión no
# entra en la compilación.
#
# En Linux, como root (los workflows usan `sudo -E env "PATH=${PATH}"`): la CLI lanza el
# contenedor con el uid:gid de quien la ejecuta, sin forma de cambiarlo, y en la imagen oficial
# el registro de cargo (/stellar/.cargo) solo lo escribe root. Con otro usuario, cargo no puede
# descargar las dependencias. Con Docker Desktop (macOS, Windows) no hace falta.
set -euo pipefail

# Etiqueta 30.0.1 de docker.io/stellar/stellar-cli: digest de la lista de manifiestos
# (linux/amd64 y linux/arm64). La etiqueta se mueve; el digest no.
readonly IMAGE="docker.io/stellar/stellar-cli@sha256:64719baf40d73d2eaada518b3e8e71612324716fb199966a4d82ee602af05fe3"
readonly CLI_VERSION="30.0.1"
readonly OUT_DIR="wasm-out"
# Se ejecuta en contracts/.
readonly COMMAND=(stellar contract build --locked --image "${IMAGE}" --out-dir "${OUT_DIR}")

case "${1:-}" in
  --print-image)
    printf '%s\n' "${IMAGE}"
    ;;
  --print-cli-version)
    printf '%s\n' "${CLI_VERSION}"
    ;;
  --print-command)
    printf 'cd contracts && %s\n' "${COMMAND[*]}"
    ;;
  "")
    cd "$(dirname "$0")/.."
    installed="$(stellar --version | head -n 1 | cut -d ' ' -f 2)"
    if [ "${installed}" != "${CLI_VERSION}" ]; then
      echo "build-wasm.sh: hay stellar-cli ${installed} y hace falta la ${CLI_VERSION}" >&2
      exit 2
    fi
    rm -rf "${OUT_DIR}"
    "${COMMAND[@]}"
    # Ni uno de más ni uno de menos: los que tienen presupuesto.
    expected="$(sed 's/#.*//' wasm-budget.txt | awk 'NF { print $1 }' | sort | xargs)"
    built="$(find "${OUT_DIR}" -maxdepth 1 -name '*.wasm' -exec basename {} .wasm \; | sort | xargs)"
    if [ -z "${expected}" ] || [ "${built}" != "${expected}" ]; then
      echo "build-wasm.sh: en contracts/${OUT_DIR} hay «${built}» y wasm-budget.txt nombra «${expected}»" >&2
      exit 1
    fi
    ;;
  *)
    echo "uso: build-wasm.sh [--print-image | --print-cli-version | --print-command]" >&2
    exit 2
    ;;
esac
