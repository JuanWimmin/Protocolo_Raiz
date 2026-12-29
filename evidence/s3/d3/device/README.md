# El pago sin señal, entre un teléfono y una tableta

La `v0.6.0-beta.1`, instalada desde el APK de su Release en un teléfono y una tableta, con el contrato `pocket` y el relayer que están en testnet. El teléfono pagó en modo avión, la tableta aceptó el pago también sin señal, y se cobró en la red al volver la señal. Se hizo el 29 de diciembre de 2026.

**Cómo funciona.** Con internet, quien paga separa dinero en el contrato `pocket`: es su bolsillo. Después, sin señal, su teléfono firma una promesa de pago, el sobre, y la enseña en un QR. El aparato del comercio la comprueba sin red y la guarda. Cuando vuelve la señal, el relayer, que es el servicio de RAÍZ, la lleva al contrato, y el contrato le paga al comercio. También la puede llevar cualquier otra cuenta.

> No lista para producción; no apta para pagos con valor real; sin auditoría de seguridad; solo testnet.

## Los aparatos y la app

| | El que paga | El que cobra |
|---|---|---|
| Aparato | Motorola moto g04, un teléfono | Samsung Galaxy Tab S10 FE (SM-X520), una tableta |
| Android | 14 (API 34), parche de seguridad 2026-04-05 | 17 (API 37), parche de seguridad 2026-11-05 |
| Qué anuncia su almacén de llaves ("Keystore feature flags") | `android.hardware.hardware_keystore=200`<br>`android.hardware.keystore.app_attest_key` | `android.hardware.hardware_keystore=300`<br>`android.hardware.keystore.app_attest_key` |
| App | `com.raiz.app` 0.6.0-beta.1 (60021) | `com.raiz.app` 0.6.0-beta.1 (60021) |
| APK instalado | SHA-256 `0698449ede0b22ed978d9ecb2b132eb2871b45bf79e7ed50d3bcef56c46b4707`. Es `raiz-0.6.0-beta.1.apk`, el del Release, byte a byte | SHA-256 `0698449ede0b22ed978d9ecb2b132eb2871b45bf79e7ed50d3bcef56c46b4707`. Es `raiz-0.6.0-beta.1.apk`, el del Release, byte a byte |

En `hardware_keystore`, el número es la versión de KeyMint, el almacén de llaves del hardware: 200 es la 2, y 300, la 3. Todo esto lo leyó de cada aparato [`scripts/device-evidence.ps1`](../../../../scripts/device-evidence.ps1): [`paga.json`](paga.json) y [`cobra.json`](cobra.json). La firma de la app es la declarada en [`android/signing-cert.sha256`](../../../../android/signing-cert.sha256), y el contrato, el de [`deployments.pocket.json`](../../../../deployments.pocket.json).

El SOW nombra un Xiaomi Redmi Note 13 para cobrar, y de reserva para pagar. El equipo ya no lo tiene, así que cobró la tableta: es un aparato Android físico, con una versión más nueva que Android 12, la mínima que pide el SOW. La reserva no hizo falta.

### Las llaves

El verificador es la parte del relayer que mira, antes de dejar pagar, si las llaves están en el hardware del teléfono. Da un [nivel](../../../../docs/protocol/pocket-envelope-v1.md#7-el-recibo), A o B, y el SOW acepta los dos.

- **Lo que decidió con las llaves de esta prueba, las del que paga:** nivel B, como enseña [la app](capturas/02-listo.png). Quiere decir que la llave está en el hardware del teléfono, y que firme una sola vez lo impone Android. En el nivel A lo impone el hardware. Con otra llave de este modelo ya había dado nivel B: es [del entregable 2](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/moto-g04.json).
- **Ese nivel va firmado.** El relayer firma un recibo por llave, y el recibo viaja en el QR: la tableta comprobó su firma [sin señal](capturas/10-comprobado.png). [`pago-1.txt`](pago-1.txt) es el texto del QR del primer pago. Para comprobar sin red sus dos firmas y el nivel, en [`tools/pocket-vectors`](../../../../tools/pocket-vectors) y después de `npm ci`: `node src/cli.ts read ../../evidence/s3/d3/device/pago-1.txt`.
- **El que cobra** no separa dinero, así que aquí no pasó por el verificador. Con una llave de prueba de ese modelo, entonces con Android 16, dio nivel B: es [del entregable 2](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/samsung-tab-s10-fe.json).
- **Qué pasa al firmar dos veces con la misma llave:** la segunda firma falló en los dos, como tiene que ser. Lo prueba [`SecondSignatureTest`](../../../../android/app/src/androidTest/java/com/raiz/app/data/pocket/SecondSignatureTest.kt), con llaves que crea para eso el mismo código que crea las de los pagos. Va en una compilación de prueba del mismo commit, con otro nombre de app, que se quitó después: la app publicada no intenta firmar dos veces. Lo que contestó cada uno está en [`segunda-firma-paga.txt`](segunda-firma-paga.txt) y [`segunda-firma-cobra.txt`](segunda-firma-cobra.txt). Ahí, "nivel de seguridad 1" es como dice Android que la llave está en el hardware, y no tiene que ver con el nivel A o B.

El nivel es lo que dicen los certificados del aparato. La segunda firma, lo que hace.

## Guion y resultados

Los pasos son los del [guion](../../../../docs/checklist-offline.md). Un programa conectado por USB hizo los toques, puso y quitó el modo avión y reinició la tableta. También cerró y abrió la app varias veces. Se detiene si la pantalla no enseña el texto esperado, así que los textos entre comillas aparecieron. Apuntar la cámara, quitar la app de recientes y desbloquear después del reinicio lo hizo una persona. La app es la publicada, menos en el paso 2. La hora es la del final de cada paso.

| Paso | Dónde | Qué se hizo | Qué pasó | Terminó (UTC) |
|---|---|---|---|---|
| 1 | Los dos | Leer qué aparatos son y qué app llevan | La app instalada es la del Release, byte a byte | 2026-12-29 05:42:55 |
| 2 | Los dos | Firmar dos veces con la misma llave, en una compilación de prueba | La segunda firma falló en los dos, como tiene que ser | 2026-12-29 05:43:30 |
| 3 | Paga | Con internet, separar dinero para dos pagos de hasta 14 USDC | Se bloquearon 28,56 USDC. El verificador dio las llaves por buenas: nivel B | 2026-12-29 05:44:44 |
| 4 | Cobra | Con internet, entrar en Cobros | La red confirmó que la cuenta es de un comercio, y la app dice hasta cuándo puede comprobar pagos sin señal | 2026-12-29 05:44:58 |
| 5 | Los dos | Modo avión | Ninguno tenía el wifi encendido ni una red activa: [`sin-red.json`](sin-red.json). El icono del avión se ve en [las capturas](#capturas) | 2026-12-29 05:45:26 |
| 6 | Paga | Pagar 12,5 USDC con el aporte encendido | Firmó el pago y enseñó su QR | 2026-12-29 05:46:21 |
| 7 | Cobra | Leer el QR con la cámara, aceptarlo y leerlo otra vez | Lo comprobó sin señal y lo guardó como promesa. La segunda vez dijo "Ya habías aceptado este pago" | 2026-12-29 05:48:16 |
| 8 | Paga | Pagar 3,2 USDC con el aporte apagado, sin que el comercio lo escanee | Firmó con la llave siguiente. El PC leyó el QR de la pantalla | 2026-12-29 05:49:41 |
| 9 | Cobra | Quitar la app de recientes y volver a tener señal | La señal volvió a las 05:50:02, y la transacción es de las 05:50:06: el pago se cobró solo, con la app cerrada. La comisión de la red la pagó RAÍZ | 2026-12-29 05:50:29 |
| 10 | PC | Cobrar el segundo pago con `raiz-relayer redeem` y una tercera cuenta | El comercio lo recibió, y la comisión la pagó la tercera cuenta | 2026-12-29 05:50:53 |
| 11 | PC | Pedirle otra vez al contrato que cobre el primer pago | Rechazado con el error 608, `KeyUsed`: esa llave ya pagó. Falla al simularlo, así que no hay transacción. Lo que contestó está en [`reuso.txt`](reuso.txt), y lo repite el test [`key_redeems_once`](../../../../contracts/pocket/src/test/redeem.rs) | 2026-12-29 05:50:54 |
| 12 | Los dos | Reiniciar el que cobra, abrir la app con internet, volver al modo avión y leer otra vez el primer QR | "Ya habías aceptado este pago": lo recuerda después de reiniciar | 2026-12-29 05:54:08 |
| 13 | Paga | Volver a tener señal y abrir "Mis sobres" | Los dos pagos salen como "Cobrado", con el aporte que puso el contrato: 0,25 USDC y cero | 2026-12-29 05:55:29 |

Ningún paso falló, y no hubo que repetir ninguno. Falta el paso 14, recuperar los 12,61 USDC que sobraron: el contrato no los devuelve hasta pasado el ledger 6 551 721, hacia el 1 de enero de 2027. Entonces se añadirá aquí su transacción.

El SOW no pide ese paso en la prueba con aparatos. Pide pagar, cobrar al volver la señal, cobrar desde una tercera cuenta y que se rechace la repetición: son los pasos 6 a 11. Que el contrato devuelve lo que sobra ya se vio en testnet, en [el informe del entregable 1](../../d1/REPORT.md).

## Transacciones

| Fecha (UTC) | Qué prueba | Monto | Quién la mandó | Transacción |
|---|---|---|---|---|
| 2026-12-29 05:44:31 | Separar el dinero: el contrato lo guarda | 28,56 USDC | La wallet de quien paga | [`1e8474be…e6bd72`](https://stellar.expert/explorer/testnet/tx/1e8474beba8d501fd0a4b802e691ac9fdbeb67a414b68371c894a3d4d2e6bd72) |
| 2026-12-29 05:50:06 | El pago de 12,5, que se aceptó sin señal, cobrado al volver la señal | 12,5 USDC al comercio y 0,25 al fondo | RAÍZ, con su relayer | [`fb11115a…dd2323`](https://stellar.expert/explorer/testnet/tx/fb11115a56dfa75617e625dcaa37a41cba79d03cfc19712bffd6003ea1dd2323) |
| 2026-12-29 05:50:51 | El pago de 3,2, que el comercio no llegó a escanear, cobrado desde una terminal | 3,2 USDC al comercio | Una tercera cuenta | [`c9078bbb…183279`](https://stellar.expert/explorer/testnet/tx/c9078bbbe3b7175ae82b86713b20e663c113ef9f906e6174b8ffc931a3183279) |

Son USDC de prueba, y las dos cuentas y el comercio son del equipo. En el explorador, `GDODZ6…4HH4OZ` es quien paga; `GCPQCD…T2ECUL`, el comercio; `GAQRE4…3TMSEX`, RAÍZ, y `GCAKHG…AE4KM2`, la tercera cuenta. Los montos pueden salir sin sus siete decimales: `125000000` son 12,5 USDC.

## Con passkey, solo en el teléfono

La wallet por defecto de RAÍZ es de passkey, y las dos cuentas de la prueba son de frase semilla. Por eso, unos cuarenta minutos antes, en el mismo teléfono, se separó dinero y se pagó con una wallet de passkey. El Release era todavía un borrador, pero el APK ya era el mismo, byte a byte:

| Fecha (UTC) | Qué prueba | Monto | Quién la mandó | Transacción |
|---|---|---|---|---|
| 2026-12-29 04:59:51 | Separar el dinero, autorizado con la huella | 1,02 USDC | [El servicio que envía lo de las wallets passkey](../../../../docs/architecture.md) | [`08c16061…ddb308`](https://stellar.expert/explorer/testnet/tx/08c160610826d22075d21e11865d6c5a6f96144a0b16c96ffc18f57707ddb308) |
| 2026-12-29 05:02:21 | El pago, firmado en modo avión con el aporte encendido. Lo mandó a cobrar un programa, desde el PC | 1 USDC al comercio y 0,02 al fondo | RAÍZ, con su relayer | [`71c01474…c3f4b2`](https://stellar.expert/explorer/testnet/tx/71c01474431b6ccfc70cfd91f795b41f9a099092a296adca2e70cc6479c3f4b2) |

En el explorador, `CAAQXI…FXGWBV` es quien paga: empieza por C porque una wallet de passkey es un contrato. `GA3BXS…6D4UHX` y `GCNJB6…JY35CN` son del servicio que envía su transacción y paga la comisión. El comercio y RAÍZ son los de antes.

El verificador también dio nivel B a esa llave. Aquí no hubo un segundo aparato, así que el pago no se cobró solo: un programa leyó el QR de la pantalla y se lo llevó al relayer, como puede hacer cualquiera que lo tenga. La huella la puso una persona. De ese momento no hay captura, porque la pantalla es del sistema y enseña el correo de la cuenta de Google.

El otro bolsillo que sale en la última captura, de 5,1 USDC, se separó después para probar cómo se recupera el dinero con esta wallet, también desde el 1 de enero de 2027.

<table><tr>
<td valign="top" width="210"><img src="capturas/17-separar.png" width="200" alt="Cuánto se separa. Al tocar el botón, el sistema pide la passkey"><br>Cuánto se separa. Al tocar el botón, el sistema pide la passkey</td>
<td valign="top" width="210"><img src="capturas/18-listo.png" width="200" alt="La llave, comprobada: nivel B"><br>La llave, comprobada: nivel B</td>
<td valign="top" width="210"><img src="capturas/19-pago-4-qr.png" width="200" alt="El pago firmado en modo avión"><br>El pago firmado en modo avión</td>
<td valign="top" width="210"><img src="capturas/20-cobrado.png" width="200" alt="Con señal otra vez, la app lo da por cobrado. Arriba, otro bolsillo que se separó después"><br>Con señal otra vez, la app lo da por cobrado. Arriba, otro bolsillo que se separó después</td>
</tr></table>

## Capturas

Son pantallas enteras. Lo gris de la barra de arriba tapa los avisos del aparato, que son personales. Las horas son las de Colombia, cinco menos que las UTC de las tablas; el reloj del teléfono va de 12 en 12, así que sus 12:46 son las 0:46, y las 11:59 de la primera captura con passkey, las 23:59 del día 28. Los decimales salen con punto por la región de los aparatos.

Los QR de los pagos son de pagos ya cobrados: no sirven para cobrar nada más. El de "Mis cobros" es el del comercio de prueba, y solo lleva la dirección de su cuenta.

Así estaba la esquina de arriba de cada uno, sin señal:

<table><tr>
<td valign="top"><img src="capturas/modo-avion-paga.png" height="44" alt="El teléfono, al firmar el pago: el icono del modo avión, encendido"><br>El teléfono, al firmar el pago</td>
<td valign="top"><img src="capturas/modo-avion-cobra.png" height="44" alt="La tableta, al aceptarlo: el icono del modo avión, encendido"><br>La tableta, al aceptarlo</td>
</tr></table>

### Separar el dinero

<table><tr>
<td valign="top" width="210"><img src="capturas/01-separar.png" width="200" alt="Cuánto se separa, y hasta cuándo se puede pagar, cobrar y recuperar"><br>Cuánto se separa, y hasta cuándo se puede pagar, cobrar y recuperar</td>
<td valign="top" width="210"><img src="capturas/02-listo.png" width="200" alt="Separado, con las llaves comprobadas y su nivel"><br>Separado, con las llaves comprobadas y su nivel</td>
</tr></table>

### Pagar en modo avión

<table><tr>
<td valign="top" width="210"><img src="capturas/03-pagar.png" width="200" alt="El comercio sale de la lista guardada. El aporte, encendido"><br>El comercio sale de la lista guardada. El aporte, encendido</td>
<td valign="top" width="210"><img src="capturas/04-qr.png" width="200" alt="El pago firmado, en un QR"><br>El pago firmado, en un QR</td>
<td valign="top" width="210"><img src="capturas/05-pagar.png" width="200" alt="Otro pago, con el aporte apagado"><br>Otro pago, con el aporte apagado</td>
<td valign="top" width="210"><img src="capturas/06-mis-sobres.png" width="200" alt="Al volver la señal: los dos de esta prueba, arriba, cobrados"><br>Al volver la señal: los dos de esta prueba, arriba, cobrados</td>
</tr><tr>
<td valign="top" width="210"><img src="capturas/07-pago-12-5.png" width="200" alt="Las cifras que puso el contrato"><br>Las cifras que puso el contrato</td>
<td valign="top" width="210"><img src="capturas/08-pago-3-2.png" width="200" alt="Las del otro pago: aporte, cero"><br>Las del otro pago: aporte, cero</td>
</tr></table>

### Cobrar en modo avión

<table><tr>
<td valign="top" width="210"><img src="capturas/09-cobros.png" width="200" alt="Antes de quedarse sin señal: hasta cuándo puede comprobar pagos"><br>Antes de quedarse sin señal: hasta cuándo puede comprobar pagos</td>
<td valign="top" width="210"><img src="capturas/10-comprobado.png" width="200" alt="Comprobado sin señal, antes de aceptarlo"><br>Comprobado sin señal, antes de aceptarlo</td>
<td valign="top" width="210"><img src="capturas/11-aceptado.png" width="200" alt="Aceptado: una promesa firmada, no dinero confirmado"><br>Aceptado: una promesa firmada, no dinero confirmado</td>
<td valign="top" width="210"><img src="capturas/12-otra-vez.png" width="200" alt="El mismo QR, otra vez: ya estaba aceptado"><br>El mismo QR, otra vez: ya estaba aceptado</td>
</tr><tr>
<td valign="top" width="210"><img src="capturas/13-por-cobrar.png" width="200" alt="Lo que falta por cobrar no se mezcla con las ventas"><br>Lo que falta por cobrar no se mezcla con las ventas</td>
<td valign="top" width="210"><img src="capturas/14-cobrado.png" width="200" alt="Al volver la señal: cobrado"><br>Al volver la señal: cobrado</td>
<td valign="top" width="210"><img src="capturas/15-ya-aceptado.png" width="200" alt="Después de reiniciar, lo recuerda"><br>Después de reiniciar, lo recuerda</td>
<td valign="top" width="210"><img src="capturas/16-como-va.png" width="200" alt="Y dice en qué ledger se cobró"><br>Y dice en qué ledger se cobró</td>
</tr></table>

## Lo que no se probó, y límites

- **Falta recuperar lo que sobró, desde la app.** Es el paso 14.
- **Solo pagó un teléfono, y es de nivel B.** Con uno de nivel A no se ha pagado. En el B, un teléfono modificado podría firmar dos pagos distintos con la misma llave: el contrato paga el primero que llegue, y el otro comercio pierde el suyo. Es uno de los límites de [la especificación](../../../../docs/protocol/pocket-envelope-v1.md#10-lo-que-no-garantiza).
- **Los dos estuvieron conectados por USB, cargando y con la pantalla encendida.** El cobro con la app cerrada no se midió con el aparato en reposo, con poca batería ni con ahorro de energía: ahí Android puede tardar más. Tampoco en otras marcas, y algunas borran el trabajo pendiente cuando alguien cierra la app.
- **El que cobra estuvo menos de cinco minutos sin señal antes de cobrar.** No se probó con horas sin señal, ni cerca de los plazos.
- **Después de reiniciar, el que cobra tuvo internet un momento.** Sin eso, la app no acepta pagos nuevos, porque no puede saber si siguen en plazo. En esta prueba no se miró.
- **El segundo pago lo leyó un programa de la pantalla**, no la cámara de otro teléfono.
- **Sin señal, Cobros no enseña las ventas anteriores.** Dice "No se pudieron cargar los cobros". Los pagos que faltan por cobrar, que están en el aparato, sí salen.
- **La prueba con los dos aparatos se hizo con cuentas de frase semilla.** Con passkey se separó dinero y se pagó [solo en el teléfono](#con-passkey-solo-en-el-teléfono), y no se probó un comercio con esa wallet.
- **Cuatro cosas que hace la app no se hicieron con los aparatos.** Las comprueban los tests, con una red y un relayer simulados: cobrar sin el relayer, desde una cuenta de un solo uso ([`EnvelopeSettlerTest`](../../../../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt)); aceptar un pago con señal, que se cobra en el acto ([`PromiseViewModelTest`](../../../../android/app/src/test/java/com/raiz/app/ui/cobros/PromiseViewModelTest.kt)); pagar leyendo el QR del comercio ([`OfflinePayViewModelTest`](../../../../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt)), y cobrar el pago de un comercio desde otro teléfono con señal ([`HelpCollectTest`](../../../../android/app/src/test/java/com/raiz/app/data/pocket/HelpCollectTest.kt)).
- **La app, en español.** Los textos en inglés los comprueban los tests.
- **Los plazos son más largos que los que el SOW proponía para empezar,** 12 horas para pagar y 24 más para cobrar. La app separa el dinero con [24 y 48](../../../../docs/protocol/pocket-envelope-v1.md#3-el-bolsillo), contadas en ledgers, y enseña menos, unas 19 y 38, por si la red va más rápido.
- **La repetición la rechazan el mismo aparato y el contrato, pero dos comercios sin señal no se pueden avisar.** El mismo QR enseñado en dos cajas lo aceptan las dos, y solo se cobra una vez. Este límite y los demás del pago sin señal están en [docs/limits.md](../../../../docs/limits.md#el-pago-sin-señal).
- La cuenta del comercio ya tenía cuatro ventas de pruebas anteriores, por 2,75 USDC, y una es el pago con passkey. Por eso su pantalla dice 15,25 USDC y cinco cobros después de cobrar los 12,5.
- La cuenta que paga ya tenía otro bolsillo, de una prueba anterior: sus pagos y lo que le queda salen en algunas capturas.
