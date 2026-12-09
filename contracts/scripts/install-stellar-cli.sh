#!/usr/bin/env bash
# Instala en un runner Linux x86_64 de GitHub Actions la stellar-cli fijada en el workflow y la
# añade al PATH de los pasos siguientes.
#
# Uso, en CI:  bash scripts/install-stellar-cli.sh
#
# Lee la versión de STELLAR_CLI_VERSION y comprueba el archivo publicado contra el SHA-256 de
# STELLAR_CLI_SHA256 antes de extraerlo: si no coincide, falla. Los dos los fija
# .github/workflows/contracts.yml, para todos sus jobs. En un equipo, la CLI se instala aparte.
set -euo pipefail

: "${STELLAR_CLI_VERSION:?falta STELLAR_CLI_VERSION}"
: "${STELLAR_CLI_SHA256:?falta STELLAR_CLI_SHA256}"
: "${RUNNER_TEMP:?falta RUNNER_TEMP: este script es para GitHub Actions}"
: "${GITHUB_PATH:?falta GITHUB_PATH: este script es para GitHub Actions}"

archive="stellar-cli-${STELLAR_CLI_VERSION}-x86_64-unknown-linux-gnu.tar.gz"
curl --fail --silent --show-error --location --retry 3 \
  --output "${RUNNER_TEMP}/${archive}" \
  "https://github.com/stellar/stellar-cli/releases/download/v${STELLAR_CLI_VERSION}/${archive}"
echo "${STELLAR_CLI_SHA256}  ${RUNNER_TEMP}/${archive}" | sha256sum --check --strict
mkdir -p "${RUNNER_TEMP}/stellar-cli"
tar -xzf "${RUNNER_TEMP}/${archive}" -C "${RUNNER_TEMP}/stellar-cli" stellar
echo "${RUNNER_TEMP}/stellar-cli" >> "${GITHUB_PATH}"
"${RUNNER_TEMP}/stellar-cli/stellar" --version
