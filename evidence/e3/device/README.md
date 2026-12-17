# La beta en un teléfono

La `v0.5.0-beta.1`, instalada desde el APK de su Release en un teléfono de verdad, con cuentas nuevas y contra los contratos v2 de testnet. Se hizo el 17 de diciembre de 2026.

> No lista para producción; no apta para pagos con valor real; sin auditoría de seguridad; solo testnet.

## El teléfono y la app

| Qué | Valor |
|---|---|
| Teléfono | Motorola moto g04 |
| Android | 14 (API 34), parche de seguridad 2026-04-05 |
| Idioma | Español (Estados Unidos): por eso las capturas escriben los decimales con punto |
| App | `com.raiz.app` 0.5.0-beta.1 (50021) |
| APK instalado | SHA-256 `4d4175b1e09700e965885b51c602c3e48ae2f3c15a6d6968d14b349983cd0539`. Es `raiz-0.5.0-beta.1.apk`, el del Release, byte a byte |
| Firma | SHA-256 `BE:90:E9:B9:39:09:5D:EA:66:58:DD:AB:E7:46:50:7C:FA:42:02:33:81:A5:8E:2C:77:25:A9:5F:7F:6F:0B:65`, la declarada en [`android/signing-cert.sha256`](../../../android/signing-cert.sha256) |
| Contratos | Los de [`deployments.json`](../../../deployments.json), versión `v0.5.0-alpha.1` |

Lo leyó del teléfono [`scripts/device-evidence.ps1`](../../../scripts/device-evidence.ps1) y está en [`device.json`](device.json).

## Guion y resultados

Los pasos 1 a 8 son los de la [lista de punta a punta](../../../docs/checklist-rc.md). Los toques los hizo un programa conectado por USB, sobre la app tal como se publica. Se detiene si la pantalla no enseña el texto esperado, así que los textos entre comillas aparecieron. La hora es la del final de cada paso, después de su transacción.

| Paso | Qué se hizo | Qué pasó | Terminó (UTC) |
|---|---|---|---|
| – | Con otra cuenta, registrar un comercio en el territorio de prueba "Evidencia E2", sin nombre | Antes de enviar nada, enseñó el consentimiento y pidió aceptarlo. Después: "¡Negocio registrado!" | 2026-12-17 16:33:54 |
| 1 | Abrir la app recién instalada | La primera pantalla dice "Solo testnet, sin auditoría, no apta para dinero real." | 2026-12-17 16:34:06 |
| 2 | Crear una cuenta con frase semilla y entrar como pagador | Se abrió Inicio, con los tres pasos para activar la cuenta | 2026-12-17 16:34:34 |
| 3 | Crear la cuenta en la red, aceptar el USDC de prueba y pedir saldo | El saldo llegó a 20 USDC de prueba | 2026-12-17 16:35:28 |
| 4 | Pagar 5 USDC a un comercio de muestra, con el aporte encendido | "Total a pagar" 5,1 USDC. El comercio recibió 5 y el fondo del territorio, 0,1 | 2026-12-17 16:38:24 |
| 5 | Pagar 5 USDC con el aporte apagado | "Total a pagar" 5 USDC. El comercio recibió 5 y el fondo, nada | 2026-12-17 16:39:52 |
| 6 | Canjear un código de invitación que ya usó otra cuenta | Rechazado: "Este código ya se canjeó con otra wallet. Cada código sirve una sola vez." | 2026-12-17 16:40:20 |
| 6 | Canjear un código nuevo | "¡Ya eres residente!" y "La credencial ya figura en la red." | 2026-12-17 16:40:53 |
| 7 | Proponer un gasto de 0,05 USDC, con tres días de votación | "¡Propuesta publicada!" | 2026-12-17 16:41:55 |
| 8 | Votar a favor | "Tu voto quedó on-chain" y "Quórum alcanzado" | 2026-12-17 16:42:27 |

La cuenta de la lista es [`GATD2WTA…N5L3BD`](https://stellar.expert/explorer/testnet/account/GATD2WTA2K7IOGOV4C352MEEZJFI7Z25KWZNPJNHU2HS2574O5N5L3BD). Es de usar y tirar, del equipo.

El rechazo de un código usado también se prueba solo, sin teléfono: en el relayer, la afirmación [`TM-INV-01`](https://github.com/JuanWimmin/raiz-relayer/blob/v0.5.0/docs/threat-model.md), y en la app, [`RedeemInviteViewModelTest`](../../../android/app/src/test/java/com/raiz/app/ui/invite/RedeemInviteViewModelTest.kt).

## Transacciones

| Fecha (UTC) | Qué prueba | Monto | Transacción |
|---|---|---|---|
| 2026-12-17 16:33:19 | Un comercio se registra tras aceptar el consentimiento | – | [`1679c00c…3a785c`](https://stellar.expert/explorer/testnet/tx/1679c00c9f67bbfe5fe6ac0ca6aa7ea81121791b616c9aea3ed14891883a785c) |
| 2026-12-17 16:34:44 | La cuenta se crea en la red | – | [`d69972df…869f37`](https://stellar.expert/explorer/testnet/tx/d69972df1fcdb344fde7bd6a805e9bcb65d06ee67d083197357ff9f350869f37) |
| 2026-12-17 16:34:59 | Acepta el USDC de prueba | – | [`992a790d…1e7ad2`](https://stellar.expert/explorer/testnet/tx/992a790ddee5e754ceb9c03c24dee7534381a532890d451973803f95561e7ad2) |
| 2026-12-17 16:35:14 | Recibe saldo del grifo | 20 USDC | [`0efc581a…130edc`](https://stellar.expert/explorer/testnet/tx/0efc581a0aed62d8031230778c29bed37aa1d1e9dab1ab06282e1b7994130edc) |
| 2026-12-17 16:37:49 | Pago con aporte: el comercio recibe el precio completo | 5 + 0,1 USDC | [`473336d1…3775ef`](https://stellar.expert/explorer/testnet/tx/473336d1efd8b6004b7f0e634c7aafef65b9feff0c18955b76ef22d0ed3775ef) |
| 2026-12-17 16:39:19 | Pago sin aporte | 5 USDC | [`da3939da…488d64`](https://stellar.expert/explorer/testnet/tx/da3939dadc9a4b09bcb52d47fdb53760fb4290a07894bf8d8b5ecff6ac488d64) |
| 2026-12-17 16:40:44 | La credencial de residente; la firma quien opera el relayer | – | [`3a826213…80c5d0`](https://stellar.expert/explorer/testnet/tx/3a82621352f7b58c0ceccdacfc2aa039eda0ea5fb5704a6f81369b3bb380c5d0) |
| 2026-12-17 16:41:44 | Propuesta de gasto | Pide 0,05 USDC | [`3c5ab272…95c5e7`](https://stellar.expert/explorer/testnet/tx/3c5ab27254b80c0e48421a0413ac5ee5473c22c8d5a2bf95b1ebc6d82095c5e7) |
| 2026-12-17 16:42:14 | Voto a favor | – | [`eee0001c…5f591d`](https://stellar.expert/explorer/testnet/tx/eee0001c7f4190b96f373192e68fc6a69c466137b5dfc398bc29336d435f591d) |

El monto es USDC de prueba. El beneficiario y los comercios son cuentas de muestra.

## Capturas

De cada una se recortó la barra de estado del teléfono, que enseña avisos personales.

### Inicio

<table><tr>
<td valign="top" width="210"><img src="capturas/01-bienvenida.png" width="200" alt="El aviso de testnet en la primera pantalla"><br>El aviso de testnet en la primera pantalla</td>
</tr></table>

### Consentimiento

<table><tr>
<td valign="top" width="210"><img src="capturas/02-consentimiento.png" width="200" alt="Lo que quedará público, antes de registrar un comercio"><br>Lo que quedará público, antes de registrar un comercio</td>
<td valign="top" width="210"><img src="capturas/03-consentimiento-aceptado.png" width="200" alt="Aceptado: solo entonces se puede seguir"><br>Aceptado: solo entonces se puede seguir</td>
<td valign="top" width="210"><img src="capturas/04-celda.png" width="200" alt="Se envía una celda de unos 111 m, no el punto exacto"><br>Se envía una celda de unos 111 m, no el punto exacto</td>
<td valign="top" width="210"><img src="capturas/05-comercio-registrado.png" width="200" alt="El comercio, registrado"><br>El comercio, registrado</td>
</tr></table>

### Control del aporte

<table><tr>
<td valign="top" width="210"><img src="capturas/06-aporte-encendido.png" width="200" alt="Encendido: 5 USDC más 0,1 de aporte"><br>Encendido: 5 USDC más 0,1 de aporte</td>
<td valign="top" width="210"><img src="capturas/07-aporte-apagado.png" width="200" alt="Apagado: 5 USDC"><br>Apagado: 5 USDC</td>
</tr></table>

### Recibo

<table><tr>
<td valign="top" width="210"><img src="capturas/08-recibo-con-aporte.png" width="200" alt="Con aporte"><br>Con aporte</td>
<td valign="top" width="210"><img src="capturas/09-recibo-sin-aporte.png" width="200" alt="Sin aporte"><br>Sin aporte</td>
</tr></table>

### Invitación

<table><tr>
<td valign="top" width="210"><img src="capturas/10-codigo.png" width="200" alt="Se escribe el código (aquí, a medias)"><br>Se escribe el código (aquí, a medias)</td>
<td valign="top" width="210"><img src="capturas/11-codigo-rechazado.png" width="200" alt="Un código ya usado, rechazado con su motivo"><br>Un código ya usado, rechazado con su motivo</td>
<td valign="top" width="210"><img src="capturas/12-credencial.png" width="200" alt="La credencial, emitida"><br>La credencial, emitida</td>
</tr></table>

### Propuesta y voto

<table><tr>
<td valign="top" width="210"><img src="capturas/13-propuesta.png" width="200" alt="La propuesta, publicada"><br>La propuesta, publicada</td>
<td valign="top" width="210"><img src="capturas/14-voto.png" width="200" alt="El voto, en la cadena"><br>El voto, en la cadena</td>
</tr></table>

## Lo que no se probó, y límites

- **Un solo teléfono.** Un Motorola moto g04 con Android 14. En un emulador solo se comprueba que el APK instala y arranca ([cómo](../../../docs/release.md)).
- **Passkeys.** La lista usa una frase semilla, porque la hoja de passkeys del sistema enseña el correo de la cuenta de Google. Aparte y sin grabar, una persona del equipo creó una wallet con passkey en este teléfono y con esta versión, recibió 20 USDC de prueba, pagó con el aporte encendido, cerró la sesión y volvió a entrar en la misma wallet. Las transacciones se comprobaron en la red. No se enlazan porque la wallet es de esa persona. No se probó a entrar tras reinstalar la app ni en otro teléfono.
- **La ubicación.** La primera vez que se abre el mapa, Android pregunta si la app puede usar la ubicación del teléfono. El programa no lo esperaba y se detuvo. Se contestó "No permitir" y siguió desde el paso 4, sin problemas. No se probó dando el permiso.
- **La ejecución de la propuesta.** Votar dura al menos tres días. Se hace con la versión candidata, en la [lista de punta a punta](../../../docs/checklist-rc.md).
- **El depósito con un anchor.** No está en esta lista. Lo que se midió, y lo que depende de terceros, está en [sus límites](../../../docs/sep10-sep24-limits.md).
- **Personas.** Los toques los hizo un programa, y las cuentas, los comercios y sus pagos son del equipo. No dice si alguien entiende la app ni cuánto tarda en usarla.
- **Lector de pantalla.** No se usó TalkBack. Que los controles tengan nombre lo comprueban los tests de la app.
