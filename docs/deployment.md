# Del commit al despliegue

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Cómo llega el código de este repositorio a la red, al servidor y al teléfono, y cómo puede comprobar cualquiera que lo publicado salió de ese código.

Los contratos, el relayer y la app siguen las mismas reglas:

- **Compila un workflow, no una persona.** Cada archivo publicado lleva una atestación de GitHub, que dice qué workflow lo produjo y desde qué commit.
- **Las versiones son tags firmados** con una llave SSH de [`allowed_signers`](../allowed_signers).
- **Publica una persona.** El workflow deja el Release en borrador. Cómo se firma, se publica y se protege de cambios está en [release.md](release.md).

| | Contratos | Relayer | App |
|---|---|---|---|
| Qué se publica | Cinco contratos en testnet y su evidencia | Una imagen de contenedor | Un APK |
| Qué workflow | [`deploy-testnet.yml`](../.github/workflows/deploy-testnet.yml) | `release.yml`, en su repositorio | [`android-release.yml`](../.github/workflows/android-release.yml) |
| Cómo empieza | Una persona lo lanza desde `main` | Con un tag `vX.Y.Z` | Con un tag `vX.Y.Z-beta.N`, `vX.Y.Z-rc.N` o `vX.Y.Z` |
| Dónde queda | `deployments.json`, `manifest.json` y `evidence/e2/` | Un registro de contenedores y un Release | Un Release |

Van en ese orden, porque el relayer y la app toman las direcciones del archivo que escribe el despliegue de los contratos.

## Los contratos

1. **Cada pull request** pasa por dos workflows. [`contracts.yml`](../.github/workflows/contracts.yml) corre los tests y mide los Wasm. [`evidence.yml`](../.github/workflows/evidence.yml) los compila dos veces, en carpetas distintas, y exige los mismos bytes.
2. **Una persona lanza el despliegue** desde `main`, con el nombre de la versión:

   ```bash
   gh workflow run deploy-testnet.yml --ref main -f release=v0.5.0-alpha.1
   ```

3. **El workflow compila y despliega.** Compila en una imagen fijada por su huella, atesta cada Wasm y despliega con una cuenta de un solo uso. Después registra un territorio y dos comercios de prueba, y hace dos pagos: uno con aporte y otro sin él.
4. **Abre un pull request** con las direcciones, el manifiesto, la evidencia de cada transacción y la copia de las direcciones para la app.
5. **Una persona firma el tag** `vX.Y.Z-alpha.N` cuando ese pull request está en `main`. Con él, [`release.yml`](../.github/workflows/release.yml) prepara el Release.

De las claves del proyecto, el workflow solo usa la del operador, y solo en el paso que despliega. Del admin necesita la dirección, nunca la clave.

Esto crea contratos nuevos. Cambiar el código de uno que ya existe lo firma el admin, a mano: [contracts/roles.md](contracts/roles.md#b-actualizar-un-contrato).

### Comprobar los contratos

**La evidencia.** No hace falta red. Recalcula cada hash, cada dirección y los saldos de los dos pagos a partir de los archivos guardados, y falla si algo no cuadra. Si todavía no hay un despliegue, lo dice y termina bien.

```bash
cd tools/evidence
npm ci --ignore-scripts
npm run verify -- --check
```

Qué comprueba y qué no, en [tools/evidence/README.md](../tools/evidence/README.md).

**El código que corre en la red.** Se descarga con la dirección que dice `deployments.json`. Su SHA-256 tiene que ser el `wasmSha256` de ese contrato en `manifest.json`.

```bash
stellar contract fetch --network testnet --id <dirección del Pool> --out-file pool.wasm
sha256sum pool.wasm
```

**De dónde salió ese código.** La atestación dice que ese archivo lo compiló el workflow del despliegue, desde `main`:

```bash
gh attestation verify pool.wasm --repo JuanWimmin/Protocolo_Raiz \
  --signer-workflow JuanWimmin/Protocolo_Raiz/.github/workflows/deploy-testnet.yml \
  --source-ref refs/heads/main
```

**Sin fiarse de GitHub.** Se puede volver a compilar, en el commit que dice `manifest.json`. Hacen falta Docker, Rust y `stellar` 30.0.1; en Linux, además, correrlo como root.

```bash
bash contracts/scripts/build-wasm.sh
sha256sum contracts/wasm-out/*.wasm
```

Las huellas tienen que ser las del manifiesto. Es lo que hace el job `verify-build` de `evidence.yml` en cada pull request.

### El contrato del pago diferido

`pocket` se despliega aparte y no cambia nada de lo anterior: usa el Pool que ya está en la red. Su dirección está en [`deployments.pocket.json`](../deployments.pocket.json), y lo que se probó con él en la red, en [su informe](../evidence/s3/d1/REPORT.md).

1. **Una persona lanza [`deploy-pocket.yml`](../.github/workflows/deploy-pocket.yml)** desde `main`, con una versión que no tenga ya su tag:

   ```bash
   gh workflow run deploy-pocket.yml --ref main -f release=v0.6.0-alpha.1
   ```

2. **El workflow compila, atesta y despliega** como el de arriba, y hace la vuelta entera de un bolsillo de prueba: lo abre, una tercera cuenta cobra un sobre a favor de un comercio y, pasado el plazo, pide el reembolso. No usa ninguna clave del proyecto: todas las cuentas que firman son de un solo uso.
3. **Deja una rama** con `deployments.pocket.json`, la copia que lee la app y `evidence/s3/d1/`, y en el resumen de la ejecución el enlace para abrir el pull request. Lo abre una persona, porque en este repositorio los workflows no pueden. En el mismo pull request va el manifiesto de los plazos con la dirección nueva: `npm run manifest:fill:pocket`, desde `tools/ttl`. Si falta, el CI falla.
4. **Con ese pull request en `main`, una persona firma el tag** de la misma versión, y `release.yml` prepara el Release.

Se comprueba de la misma manera, con su propia orden:

```bash
cd tools/evidence
npm ci --ignore-scripts
npm run verify-pocket -- --check
```

Al comprobar la atestación, el workflow que firma es `deploy-pocket.yml`.

## El relayer

Vive en [su propio repositorio](https://github.com/JuanWimmin/raiz-relayer). Al empujar un tag firmado, su workflow corre los tests, construye la imagen y la atesta. Después hace con ella una prueba completa en testnet y deja el Release en borrador. Ponerla en marcha es trabajo de quien opera, en una máquina con Docker o en Fly.io.

Cómo se instala y se configura está en [su guía de despliegue](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/deployment.md). Para correr uno propio que solo cobre pagos sin señal, sin operar los contratos: [gateway.md](gateway.md).

### Comprobar el relayer

Desde un clon de su repositorio, con la versión que se quiera comprobar en lugar de `v0.6.0`:

```bash relayer
bash scripts/verify-tag.sh v0.6.0
gh release download v0.6.0 --repo JuanWimmin/raiz-relayer --dir release-v0.6.0
gh attestation verify "oci://$(cat release-v0.6.0/image-digest.txt)" \
  --repo JuanWimmin/raiz-relayer \
  --signer-workflow JuanWimmin/raiz-relayer/.github/workflows/release.yml \
  --source-ref refs/tags/v0.6.0
```

Qué prueba cada paso, y cómo reconstruir la imagen, está en [su guía de comprobación](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/build.md).

Un relayer en marcha dice qué versión es y qué despliegue usa:

```bash
curl https://<relayer>/v1/health
```

## La app

1. **Cada pull request que toca la app** pasa por [`android.yml`](../.github/workflows/android.yml): los tests, los textos en español y en inglés, y que ninguna posición llegue a los contratos ni al relayer sin redondear.
2. **Una persona firma y empuja el tag** de la versión. [`release.yml`](../.github/workflows/release.yml) comprueba la firma, como en todos los tags `v*`.
3. **[`android-release.yml`](../.github/workflows/android-release.yml) compila el APK** y lo firma con la llave de release, que está en el entorno `release` de GitHub y nunca en el repositorio. No empieza si el tag no está firmado o si esa llave no es la que declara [`android/signing-cert.sha256`](../android/signing-cert.sha256). Después comprueba que el APK lo firma esa llave y que no lleva claves privadas. Deja el Release en borrador, con el APK, su SHA-256 y la lista de componentes.
4. **Una persona lo publica.** Entonces [`verify-apk.yml`](../.github/workflows/verify-apk.yml) descarga el APK publicado y le hace ocho comprobaciones: de dónde salió, la firma del tag, su SHA-256, que no lleve secretos, quién lo firma, las dependencias bloqueadas, la lista de componentes y que abre en un emulador. Qué mira cada una está en [release.md](release.md#el-apk-android-release-y-verify-apk).

La app toma su versión del tag. La llave de firma, los ajustes del entorno y los números de versión están en [el README](../README.md#4-release-de-la-app).

**La 0.5.0 no se instala encima de la 0.4.0**, porque va firmada con otra llave. Hay que desinstalar la 0.4.0, y con ella se borra la wallet del teléfono. Una wallet de frase semilla se recupera con las 12 palabras que se anotaron al crearla; la app no las vuelve a enseñar.

### Comprobar la app

Con la versión que se quiera comprobar en lugar de `v0.5.0-beta.1`:

```bash
gh release download v0.5.0-beta.1 --repo JuanWimmin/Protocolo_Raiz
sha256sum --check raiz-0.5.0-beta.1.apk.sha256
gh attestation verify raiz-0.5.0-beta.1.apk --repo JuanWimmin/Protocolo_Raiz \
  --signer-workflow JuanWimmin/Protocolo_Raiz/.github/workflows/android-release.yml \
  --source-ref refs/tags/v0.5.0-beta.1
```

Desde la raíz de este repositorio se puede repetir la búsqueda de claves privadas:

```bash
python3 scripts/verify_apk_no_secrets.py raiz-0.5.0-beta.1.apk
```

La huella de la llave que lo firmó tiene que ser la de [`android/signing-cert.sha256`](../android/signing-cert.sha256), la misma en todas las versiones desde la 0.5.0. Se ve con la herramienta del SDK de Android:

```bash
apksigner verify --print-certs raiz-0.5.0-beta.1.apk
```

## Lo que no se afirma

- **La imagen del relayer y el APK no se pueden reconstruir bit a bit.** Los Wasm sí, y lo comprueba `verify-build`.
- **Una atestación no dice que el código sea correcto ni seguro.** Dice de qué commit y de qué workflow salió un archivo.
- **Quien puede escribir en `main` puede cambiar los workflows y la lista de llaves.** Las firmas y las atestaciones no protegen de esa persona.
