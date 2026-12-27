# La versión candidata en un teléfono

La `v0.5.0-rc.1`, instalada desde el APK de su Release en un teléfono de verdad, con cuentas nuevas y contra los contratos v2 de testnet. Se hizo entre el 18 de diciembre de 2026 y el 27 de diciembre de 2026.

> No lista para producción; no apta para pagos con valor real; sin auditoría de seguridad; solo testnet.

## El teléfono y la app

| Qué | Valor |
|---|---|
| Teléfono | Motorola moto g04 |
| Android | 14 (API 34), parche de seguridad 2026-04-05 |
| Idioma | Español (Estados Unidos): por eso las capturas escriben los decimales con punto |
| App | `com.raiz.app` 0.5.0-rc.1 (50061) |
| APK instalado | SHA-256 `d503bd29ca6ccfa96929ff203fd75260b6c9e47d900f06911833bae8e9aa93d6`. Es `raiz-0.5.0-rc.1.apk`, el del Release, byte a byte |
| Firma | SHA-256 `BE:90:E9:B9:39:09:5D:EA:66:58:DD:AB:E7:46:50:7C:FA:42:02:33:81:A5:8E:2C:77:25:A9:5F:7F:6F:0B:65`, la declarada en [`android/signing-cert.sha256`](../../../android/signing-cert.sha256) |
| Contratos | Los de [`deployments.json`](../../../deployments.json), versión `v0.5.0-alpha.1` |

Lo leyó del teléfono [`scripts/device-evidence.ps1`](../../../scripts/device-evidence.ps1) y está en [`device.json`](device.json).

## Guion y resultados

Los pasos 1 a 9 son los de la [lista de punta a punta](../../../docs/checklist-rc.md). Los toques los hizo un programa conectado por USB, sobre la app tal como se publica. Se detiene si la pantalla no enseña el texto esperado, así que los textos entre comillas aparecieron. La hora es la del final de cada paso, después de su transacción.

| Paso | Qué se hizo | Qué pasó | Terminó (UTC) |
|---|---|---|---|
| 1 | Abrir la app, instalada encima de la beta y con la sesión cerrada | La primera pantalla dice "Solo testnet, sin auditoría, no apta para dinero real." | 2026-12-18 20:57:08 |
| 2 | Crear una cuenta con frase semilla y entrar como pagador | Se abrió Inicio, con los tres pasos para activar la cuenta | 2026-12-18 20:57:37 |
| 3 | Crear la cuenta en la red, aceptar el USDC de prueba y pedir saldo | El saldo llegó a 20 USDC de prueba | 2026-12-18 20:58:29 |
| 4 | Pagar 5 USDC a un comercio de muestra, con el aporte encendido | "Total a pagar" 5,1 USDC. El comercio recibió 5 y el fondo del territorio, 0,1 | 2026-12-18 21:08:26 |
| 5 | Pagar 5 USDC con el aporte apagado | "Total a pagar" 5 USDC. El comercio recibió 5 y el fondo, nada | 2026-12-18 21:10:17 |
| 6 | Canjear un código de invitación que ya usó otra cuenta | Rechazado: "Este código ya se canjeó con otra wallet. Cada código sirve una sola vez." | 2026-12-18 21:10:46 |
| 6 | Canjear un código nuevo | "¡Ya eres residente!" y "La credencial ya figura en la red." | 2026-12-18 21:11:19 |
| 7 | Proponer un gasto de 0,05 USDC, con tres días de votación | "¡Propuesta publicada!" | 2026-12-18 21:12:25 |
| 8 | Votar a favor | "Tu voto quedó on-chain" y "Quórum alcanzado" | 2026-12-18 21:12:59 |
| 9 | Ejecutar con la tesorería la propuesta #2, que se creó y se votó en la [pasada con la beta](../../e3/device/README.md), porque votar dura al menos tres días | "Ejecutada: la tesorería pagó al beneficiario." En Transparencia sale la ejecución, con su enlace | 2026-12-27 00:50:59 |

La cuenta de la lista es [`GDODZ67A…4HH4OZ`](https://stellar.expert/explorer/testnet/account/GDODZ67APLT53WDL6JEVPRGLGLZUFCSTK3OTQUWWQF4UXAXNA64HH4OZ). Es de usar y tirar, del equipo.

El rechazo de un código usado también se prueba solo, sin teléfono: en el relayer, la afirmación [`TM-INV-01`](https://github.com/JuanWimmin/raiz-relayer/blob/v0.5.0/docs/threat-model.md), y en la app, [`RedeemInviteViewModelTest`](../../../android/app/src/test/java/com/raiz/app/ui/invite/RedeemInviteViewModelTest.kt).

## Transacciones

| Fecha (UTC) | Qué prueba | Monto | Transacción |
|---|---|---|---|
| 2026-12-18 20:57:45 | La cuenta se crea en la red | – | [`7ff9b91e…e4dfa2`](https://stellar.expert/explorer/testnet/tx/7ff9b91ee7bc543f1186e0e89fe909fa11fce4e7c62475ac08df465517e4dfa2) |
| 2026-12-18 20:58:00 | Acepta el USDC de prueba | – | [`9f2b2607…1b56dc`](https://stellar.expert/explorer/testnet/tx/9f2b26073e9c33053c0a6ee4b80b1d38066ad0d1c14c929fbc55c1e5021b56dc) |
| 2026-12-18 20:58:15 | Recibe saldo del grifo | 20 USDC | [`9e3d0eb0…c0b3df`](https://stellar.expert/explorer/testnet/tx/9e3d0eb04c8df6a75a78750b3b8b0f7257bb608875decc7662ed1ff818c0b3df) |
| 2026-12-18 21:07:50 | Pago con aporte: el comercio recibe el precio completo | 5 + 0,1 USDC | [`b77e9039…c884e9`](https://stellar.expert/explorer/testnet/tx/b77e9039f7bd50f6f4d6cc3e3efda54157da742c651e9a35eae3a97c34c884e9) |
| 2026-12-18 21:09:40 | Pago sin aporte | 5 USDC | [`be867bcf…54d009`](https://stellar.expert/explorer/testnet/tx/be867bcff5de568dd03e6e3983edc8658fc5f54e14d5ef8df610d0405354d009) |
| 2026-12-18 21:11:10 | La credencial de residente; la firma quien opera el relayer | – | [`eba7f5d2…eb57c4`](https://stellar.expert/explorer/testnet/tx/eba7f5d263a9e9c90908db9946078a4684bcf53d601138da93f3a37329eb57c4) |
| 2026-12-18 21:12:10 | Propuesta de gasto | Pide 0,05 USDC | [`e82eade3…bbb3af`](https://stellar.expert/explorer/testnet/tx/e82eade3f669d03c813cbcf2452a6f3b2a8cd84a071eb693cd7f74245bbbb3af) |
| 2026-12-18 21:12:45 | Voto a favor | – | [`56cd9a2a…ab727e`](https://stellar.expert/explorer/testnet/tx/56cd9a2a7e6358da27a346b43b5680058084a13962de9acc4994eb2dbfab727e) |
| 2026-12-27 00:49:50 | La tesorería paga la propuesta #2, aprobada | 0,05 USDC | [`c5fb34ab…c105c1`](https://stellar.expert/explorer/testnet/tx/c5fb34abf9d13d5d14718b6bec03c6869e4aeac27b9b4463cefb8e583cc105c1) |

El monto es USDC de prueba. El beneficiario y los comercios son cuentas de muestra.

## Capturas

De cada una se recortó la barra de estado del teléfono, que enseña avisos personales.

### Inicio

<table><tr>
<td valign="top" width="210"><img src="capturas/01-bienvenida.png" width="200" alt="El aviso de testnet en la primera pantalla"><br>El aviso de testnet en la primera pantalla</td>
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

### Ejecución

<table><tr>
<td valign="top" width="210"><img src="capturas/15-ejecucion.png" width="200" alt="La tesorería pagó al beneficiario"><br>La tesorería pagó al beneficiario</td>
<td valign="top" width="210"><img src="capturas/16-transparencia.png" width="200" alt="La ejecución, en Transparencia"><br>La ejecución, en Transparencia</td>
</tr></table>

## Video

[La lista entera, en 1 minuto y 44 segundos](lista-de-punta-a-punta.mp4), con subtítulos en español e inglés.

- Los tramos lentos van acelerados, y la pantalla dice cuánto. El pago de la tesorería va sin cortes y a velocidad real.
- No sale la barra de estado del teléfono. Las 12 palabras de la cuenta tampoco: la app no deja grabarlas.
- Los dos códigos de invitación que se leen enteros ya están usados, y cada código sirve una sola vez.

## Lo que no se probó, y límites

- **Un solo teléfono.** Un Motorola moto g04 con Android 14. En un emulador solo se comprueba que el APK instala y arranca ([cómo](../../../docs/release.md)).
- **Instalada encima de la beta.** No se desinstaló la beta: la candidata se instaló encima, como la recibe quien ya tiene la beta, y conservó la sesión que había abierta. Después se cerró esa sesión dentro de la app, y la lista empezó en la pantalla de bienvenida.
- **Passkeys.** La lista usa una frase semilla, porque la hoja de passkeys del sistema enseña el correo de la cuenta de Google. Con la candidata no se probó la passkey: respecto a la beta solo cambian dos textos, y con la beta sí se probó ([su pasada](../../e3/device/README.md)).
- **El mapa.** Durante los pagos, La Candelaria tenía un comercio registrado con la ubicación por defecto del mapa, que está en Cartagena. Al elegir el territorio, el mapa abarcaba Cartagena y Bogotá, y a esa distancia los cuadros de 110 metros no se ven. El programa acercó el mapa con toques dobles hasta los cuadros de Bogotá. Una persona tendría que acercarlo con los dedos. Ese comercio ya se dio de baja, pero después se registraron otros dos fuera de Bogotá, y el mapa sigue abriendo igual de lejos.
- **La ubicación.** Android no preguntó: en este teléfono el permiso quedó denegado desde la pasada con la beta. No se probó dando el permiso.
- **La ejecución de la propuesta.** Votar dura al menos tres días, así que el paso 9 se hizo más de una semana después que los demás, con el mismo teléfono y el mismo APK. Ejecutó la propuesta #2, que se creó y se votó en la pasada con la beta. La #3, la del paso 7, también cerró aprobada y sigue sin ejecutar.
- **El depósito con un anchor.** No está en esta lista. Lo que se midió, y lo que depende de terceros, está en [sus límites](../../../docs/sep10-sep24-limits.md).
- **Personas.** Los toques los hizo un programa, y las cuentas, los comercios y sus pagos son del equipo. No dice si alguien entiende la app ni cuánto tarda en usarla.
- **Lector de pantalla.** No se usó TalkBack. Que los controles tengan nombre lo comprueban los tests de la app.
