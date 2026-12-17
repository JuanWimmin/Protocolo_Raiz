# Depósito con el anchor de prueba: qué hace y qué no

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Un anchor es un servicio que cambia dinero de fuera de la red por un activo de Stellar. La app de RAÍZ usa el anchor de prueba de la Stellar Development Foundation, `testanchor.stellar.org`, para enseñar el flujo estándar de depósito. Ese anchor simula el cobro y entrega USDC de prueba: no entra dinero real.

| Estándar | Para qué sirve | En la app |
|---|---|---|
| SEP-1 | El anchor publica sus direcciones y su clave en un archivo `stellar.toml` | Sí |
| SEP-10 | Una cuenta `G…` demuestra con una firma que es ella | Sí |
| SEP-24 | Depositar y retirar en la página web del anchor | Solo el depósito |
| SEP-45 | Lo mismo que SEP-10, para wallets que son un contrato (`C…`) | No |
| SEP-38 | Pedir al anchor una cotización | No |
| SEP-12 | Mandar al anchor los datos de identidad | No |

## Qué hace la app

1. **Lee los datos del anchor (SEP-1).** Saca del `stellar.toml` las direcciones de sus servicios, su clave de firma y el emisor de su USDC. Rechaza las direcciones que no sean `https`. Después pregunta el mínimo y el máximo por depósito.
2. **Prepara la cuenta.** Crea la línea de confianza para el USDC del anchor, si falta.
3. **Se autentica (SEP-10).** El SDK comprueba que el reto es del anchor y de testnet, y la app lo firma con la clave de la cuenta. La sesión que devuelve el anchor solo se guarda en memoria.
4. **Abre la página del anchor (SEP-24)** en una pestaña del navegador. Ahí la persona escribe el monto y los datos que pida el anchor. Esos datos no pasan por la app ni por el relayer.
5. **Sigue el depósito.** Consulta su estado cada 3 a 10 segundos, durante 5 minutos como mucho. Si no ha terminado, ofrece seguir esperando.
6. **Convierte lo que llega.** El USDC del anchor no es el USDC del fondo: son dos activos con el mismo código y distinto emisor. La app los cambia en un pool de liquidez de testnet, y solo después sirven para pagar a un comercio.

La conversión depende de un precio que RAÍZ no controla, así que la app la limita:

| Lo que se recibe, sobre lo enviado | Qué hace la app |
|---|---|
| El 97 % o más | Convierte sola. La red exige ese mínimo al ejecutarla |
| Entre el 50 % y el 97 % | Enseña el porcentaje y pide un toque para convertir |
| Menos del 50 % | No deja convertir. Ofrece volver a cotizar o usar el USDC de prueba del relayer |

### Según la wallet

Una wallet de **frase semilla** hace todo con su propia cuenta.

Una wallet **passkey** es un contrato y no puede firmar SEP-10. La app crea en el teléfono una cuenta clásica aparte, la cuenta de depósito. Esa cuenta se autentica, recibe, convierte y reenvía todo a la wallet. Su clave solo está en ese teléfono, cifrada, y no se borra al cerrar la sesión. Si se desinstala la app con dinero en camino, ese dinero se pierde.

Si la app se cierra a mitad, al volver a la pantalla de depósito se retoma lo que quedó en camino. Para no pagar dos veces, anota el hash de cada transacción antes de enviarla y lo consulta antes de construir otra.

## Qué no hace

- **No autentica la wallet passkey directamente.** Haría falta SEP-45. El anchor de prueba ya lo ofrece; la app no lo usa.
- **No pide cotización al anchor (SEP-38).** La comisión del anchor se conoce cuando llega el dinero.
- **No manda datos de identidad (SEP-12).** Los pide el anchor en su página.
- **No retira.** No hay forma de pasar el USDC a dinero de fuera de la red.
- **No deja elegir otro anchor ni otra red.** El dominio y la red están fijos en el código.
- **No se identifica ante el anchor como RAÍZ.** No envía `client_domain`, un dato opcional de SEP-10.
- **No avisa con la app cerrada.** No hay notificaciones ni un servicio que siga el depósito.

## Lo que se midió

Son pruebas del 3 y el 4 de octubre de 2026, con la versión 0.4.0 de la app en un teléfono. Los videos, las capturas y las transacciones están en [evidencia_sow/d3](evidencia_sow/d3/README.md).

- El 4 de octubre se completaron ocho depósitos: siete con una wallet passkey y uno con frase semilla. En dos de ellos se cerró la app a la mitad.
- El anchor acepta entre 1 y 10 USDC por depósito. Cobra 0,5, aunque su servicio de información dice que no hay comisión: de 5 llegan 4,5.
- La página del anchor no trae escrito el monto que se eligió en la app. Hay que teclearlo otra vez.
- La sesión SEP-10 dura 24 horas. El enlace a la página dura 10 minutos.
- El pool de la conversión es pequeño. Cada depósito de 5 USDC empeora su precio unos 0,45 puntos. El script [`rebalance_anchor_pool.js`](../scripts/rebalance_anchor_pool.js) lo devuelve a su sitio.

El 17 de diciembre de 2026 se repitió con una compilación de ensayo de la 0.5.0, en un Moto G04 y con frase semilla:

- **El anchor de prueba se puede quedar sin fondos.** La cuenta con la que paga tenía 0,24 USDC. La app dijo "El anchor no completó el depósito (error)", que es la respuesta del anchor, y ofreció reintentar.
- **Un tercero puede descompensar el pool.** Ese día tenía 252 295 USDC del anchor y 17 del fondo: por 5 del primero daba 0,0009 del segundo. Una sola cuenta del grifo no alcanza para corregirlo; hicieron falta tres, todas desechables.
- Con el anchor y el pool repuestos, el mismo depósito llegó y se convirtió solo: 4,5 USDC del anchor pasaron a 4,5235868 del fondo ([transacción](https://stellar.expert/explorer/testnet/tx/20aa60c200bb9160403bb03483ac884e71e53d96582d78c636f7da79381f6d7b)).
- La página del anchor se quedó en blanco una vez. El botón "Abrir de nuevo la web del anchor" la recuperó sin empezar otra vez.

Lo que no se probó en el teléfono:

- las dos reglas de precio, por debajo del 97 % y del 50 %;
- un teléfono con la hora mal puesta;
- un teléfono sin espacio libre.

Tampoco tienen un test automático dos tramos que se probaron a mano: el camino completo de SEP-10, que exige un reto firmado por el anchor, y el envío de la conversión a la red.

## Qué faltaría para producción

| Qué falta | Por qué |
|---|---|
| Un anchor que opere en la red pública | El de prueba no mueve dinero. Hoy el dominio, la red y el activo están fijos en el código |
| Que ese anchor entregue el mismo USDC que usa el fondo | Convertir en un pool ajeno y pequeño no sirve con dinero real |
| SEP-45 | La wallet passkey se autenticaría sola, y sobraría la cuenta de depósito, cuya clave no tiene respaldo |
| Otra forma de abrir cuentas nuevas | En testnet las paga friendbot, que no existe en la red pública. Alguien tendría que pagar la reserva de cada cuenta |
| Enseñar la comisión y lo que se va a recibir antes de confirmar | Hoy se sabe al final. Con SEP-38 se sabría antes |
| La identidad, como la pida el anchor | En su página, como ahora, o con SEP-12 |
| Seguir un depósito durante horas o días, y avisar cuando llegue | Hoy la app lo sigue unos minutos y solo abierta |
| El retiro | Sin él, un comercio no puede pasar lo que cobra a dinero de su país |
| Una auditoría de seguridad | No se ha hecho ninguna |

## Dónde está el código

- [`data/anchor/AnchorClient.kt`](../android/app/src/main/java/com/raiz/app/data/anchor/AnchorClient.kt): SEP-1, SEP-10 y SEP-24.
- [`data/stellar/DepositAccountManager.kt`](../android/app/src/main/java/com/raiz/app/data/stellar/DepositAccountManager.kt): la cuenta de depósito de las wallets passkey.
- [`data/stellar/DepositPlan.kt`](../android/app/src/main/java/com/raiz/app/data/stellar/DepositPlan.kt) y [`SwapMath.kt`](../android/app/src/main/java/com/raiz/app/data/stellar/SwapMath.kt): qué tramo toca y las reglas de precio.
- [`ui/deposit/`](../android/app/src/main/java/com/raiz/app/ui/deposit): la pantalla.
- Los tests: [`AnchorClientTest.kt`](../android/app/src/test/java/com/raiz/app/data/anchor/AnchorClientTest.kt), [`DepositPlanTest.kt`](../android/app/src/test/java/com/raiz/app/data/stellar/DepositPlanTest.kt) y [`SwapMathTest.kt`](../android/app/src/test/java/com/raiz/app/data/stellar/SwapMathTest.kt).
