# Correr una pasarela y el verificador

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Cobrar un pago sin señal no depende del servidor de RAÍZ. El contrato `pocket` paga al comercio que nombra el sobre, lo mande quien lo mande. Y lo que RAÍZ comprueba de un teléfono lo puede comprobar cualquiera que tenga sus certificados. Aquí está cómo hacer tres cosas por tu cuenta:

| Qué | Qué necesita |
|---|---|
| [Cobrar un sobre desde una terminal](#cobrar-un-sobre-desde-una-terminal) | Una cuenta de testnet con XLM. Ningún servidor |
| [Correr una pasarela](#correr-una-pasarela), un servidor que cobra los sobres que le mandan | Lo mismo, y una máquina encendida |
| [Verificar los teléfonos](#verificar-los-teléfonos), es decir, qué nivel tienen las llaves de un bolsillo | Ni cuenta ni claves. Para compararlo con la red, la CLI de Stellar y una cuenta |

Las tres usan [`raiz-relayer`](https://github.com/JuanWimmin/raiz-relayer), el mismo programa que corre RAÍZ. Hace falta Node 24:

```bash relayer
git clone --branch v0.6.0 https://github.com/JuanWimmin/raiz-relayer
cd raiz-relayer && npm ci
```

Para las dos primeras hace falta también la [CLI de Stellar](https://developers.stellar.org/docs/tools/cli) y una cuenta que pague la comisión de cada cobro. Esta orden crea una y Friendbot le da XLM de prueba:

```bash relayer
stellar keys generate pasarela --network testnet --fund
```

Las palabras *bolsillo*, *sobre* y *recibo* están definidas en la [especificación](protocol/pocket-envelope-v1.md#1-términos).

Esta guía se siguió el 29 de diciembre de 2026 desde un clon nuevo, con una cuenta recién creada. En contratos de ensayo, con el mismo código que los de RAÍZ, esa cuenta cobró [un sobre con su pasarela](https://stellar.expert/explorer/testnet/tx/f6232e3c96a5b2d90ca6198ef65a9aac8ca261657e3795780b98ebb1309bc7c1) y [otro desde la terminal](https://stellar.expert/explorer/testnet/tx/245c6a71c656ea9376ebde2c56d23e8f2162b00e19af6991974659d7807b641f).

## Cobrar un sobre desde una terminal

```bash relayer
npm run -s cli -- redeem --envelope sobre.txt --source pasarela
```

`sobre.txt` es el texto del QR del pago, que empieza por `raiz:sobre:2:` y se lee con cualquier lector de códigos. También vale el sobre en JSON, con los campos de [la ruta](relayer-api.md#post-v1envelopes--cobrar-un-sobre-esquema-2). `--source` es el nombre de la identidad de la CLI de Stellar, que es quien firma: la clave no pasa por este programa.

Para probarlo sin tener un pago sirve [el de la prueba con dos aparatos](../evidence/s3/d3/device/pago-1.txt). Ya está cobrado, así que la orden lo dice y no manda nada.

Qué quiere decir cada código de salida está en [el manual del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#cobrar-un-sobre-desde-una-terminal).

## Correr una pasarela

La pasarela recibe sobres por HTTP, los comprueba y los cobra. No tiene que ser la cuenta que opera los contratos de RAÍZ, porque `redeem` la llama cualquiera.

1. **Pon tu cuenta.** El archivo de despliegue dice con qué cuenta firma el relayer, en `operator`. Haz una copia y cambia ese campo por la dirección que da `stellar keys address pasarela`:

   ```bash relayer
   cp config/deployments.v2.testnet.json mi-despliegue.json
   ```

2. **Arráncala:**

   ```bash relayer
   export NETWORK=testnet
   export DEPLOYMENTS_FILE=mi-despliegue.json
   export POCKET_DEPLOYMENT_FILE=config/deployments.pocket.testnet.json
   export EVENT_INDEX_ENABLED=false
   export RELAYER_SIGNER_SECRET="$(stellar keys show pasarela)"
   npm run cli -- migrate
   npm run build && npm start
   ```

   Se queda corriendo en esa terminal, y se apaga con Ctrl+C.

3. **Compruébala desde otra terminal,** en la misma carpeta. `signerAuthorized` tiene que ser `true`, y `pocket.contract`, el contrato de [`deployments.pocket.json`](../deployments.pocket.json):

   ```bash relayer
   curl -s http://127.0.0.1:8080/v1/health
   ```

4. **Mándale un sobre.** Quiere los campos en JSON, y no el texto del QR. La primera orden los saca de `sobre.txt`, y la segunda los manda:

   ```bash relayer
   node -e 'import("./dist/pockets/container.js").then(({ envelopeFromQr }) => console.log(JSON.stringify(envelopeFromQr(require("fs").readFileSync("sobre.txt", "utf8").trim()))))' > sobre.json
   curl -X POST http://127.0.0.1:8080/v1/envelopes -H 'content-type: application/json' --data @sobre.json
   ```

   Mandar dos veces el mismo es seguro: se cobra una sola vez. Las respuestas y los errores están en [la referencia de la API](relayer-api.md#post-v1envelopes--cobrar-un-sobre-esquema-2).

No corras dos con la misma cuenta, ni cobres desde la terminal con la de una pasarela encendida: se pisan el número de secuencia.

Para dejarla fija en un servidor, con Docker, TLS, respaldos y límites por IP, sigue la [guía de despliegue del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/deployment.md). Con Docker, tu archivo de despliegue tiene que ir dentro de la imagen: guárdalo en la carpeta `config`, constrúyela con `docker build -t raiz-relayer:local .` y pon en `.env` `RELAYER_IMAGE=raiz-relayer:local`, `DEPLOYMENTS_FILE=config/mi-despliegue.json` y las demás variables del paso 2.

### Qué no hace

- **No da de alta comercios ni emite credenciales.** Para eso los contratos piden la firma del operador. En un territorio con admin propio, las credenciales las firma ese admin.
- **No firma recibos,** salvo que le des en `RECEIPT_SIGNING_SECRET` una clave propia, distinta de la de `pasarela` ([cómo se crea](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#los-recibos-del-pago-diferido-v2)). Y la app de RAÍZ no los aceptaría: solo se fía de las claves que lleva dentro, [`pocket-receipt-keys.txt`](../android/app/src/main/assets/pocket-receipt-keys.txt).
- **La app de RAÍZ no la usa.** Manda los sobres al relayer de RAÍZ y, si no los cobra, los cobra el propio teléfono.

Para tener una app que use tu pasarela hay que compilarla. La dirección va en `raiz.relayer.url`, en [`local.properties`](../README.md#3-app-android), y la clave pública de tus recibos, en `pocket-receipt-keys.txt`. Como esa app no lleva la firma de RAÍZ, la pasarela tiene que saber cuál es, con `POCKET_APP=<paquete>:<SHA-256 del certificado>`: los 64 caracteres seguidos, sin los dos puntos que pone `keytool`. Esa app le pide todo a tu pasarela, así que en ella no funcionan el alta de comercios, las invitaciones ni el botón del USDC de prueba.

## Verificar los teléfonos

Cada llave de un bolsillo trae una cadena de certificados que acaba en Google. Dice si el límite de un solo uso lo impone el hardware del teléfono, nivel A, o Android, nivel B. Quien no pasa las once comprobaciones de la [especificación](protocol/pocket-envelope-v1.md#6-la-atestación-de-las-llaves) no recibe recibos.

El verificador es una orden que solo necesita red para bajar la lista de llaves revocadas de Google:

```bash relayer
npm run -s cli -- attest verify paquete.bin --contract <C…> --pocket <identificador, 64 caracteres hex>
```

`paquete.bin` son los certificados de las llaves del bolsillo. El teléfono de quien paga se los manda a la pasarela para pedir los recibos, y nadie los guarda: la app no tiene un botón para sacarlos. Para probar la orden hay [paquetes de tres aparatos de verdad](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/evidencia/attest_2026-12-26/README.md) en el repositorio del relayer, dos de nivel B y uno de nivel A, con lo que hay que escribir para repetir su verificación sin red.

La orden no mira la red. Para saber que ese paquete es el del bolsillo hay que comparar tres cosas con lo que contesta el contrato: el `bundleSha256` del informe con `attestation_hash`, cuántas llaves hay, y la `publicKey` de cada una con la `public_key` del mismo puesto. **Si una no coincide, el informe no vale para ese bolsillo.** Esta orden lo pregunta, con la CLI de Stellar y la cuenta del principio. Solo lee, y no gasta nada:

```bash relayer
stellar contract invoke --id <C…> --source pasarela --network testnet --send no -- status --pocket_id <identificador>
```

Una pasarela que firma recibos hace las dos cosas sola. Los campos del informe, los motivos de rechazo y lo que un nivel no garantiza están en [el documento del verificador](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/attestation.md).
