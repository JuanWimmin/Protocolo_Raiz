# Límites de RAÍZ v2

Lo que RAÍZ no hace, no garantiza o no protege. Conviene leerlo antes de probar la app, de revisar la entrega o de montar un territorio. En inglés: [limits.en.md](limits.en.md).

Los quince límites son los de la sección 13 del plan del SOW 2, con sus mismas palabras. Ese plan no está en el repositorio: donde el texto dice "este plan", habla de él.

1. Solo testnet, sin auditoría de seguridad, no apto para dinero real.
2. Quien tenga la clave del admin puede cambiar el código de los cinco contratos. No hay retardo ni segunda firma.
3. La cuenta del operador registra comercios y emite y revoca credenciales. Quien emite las credenciales decide quién vota en las propuestas futuras.
4. El pago no es privado. El evento de RAÍZ no lleva al pagador, pero el sobre de la transacción y los eventos del token sí.
5. El consentimiento del comercio lo afirma el operador; no lo prueba una firma del comercio. El comercio puede darse de baja por sí mismo; lo ya publicado en cadena no se borra.
6. Las coordenadas son una celda de una milésima de grado, unos 111 m de lado en latitud. El nombre, si se da, es público.
7. El código de invitación es al portador y no prueba control de la dirección.
8. La IP se seudonimiza, no se anonimiza.
9. Mantener vivos los contratos cuesta alquiler, sobre todo por su Wasm. Los números de este plan son de testnet el 8-dic-2026; en otra red hay que medirlos.
10. Si nadie paga ese alquiler, las entradas se archivan y la siguiente transacción que las toque paga su restauración.
11. Una sola instancia del relayer por cuenta firmante. `node:sqlite` está en "release candidate" en Node 24.
12. El índice de eventos puede tener huecos si el relayer estuvo caído más que la retención del RPC; se reportan.
13. No se afirma reproducibilidad bit a bit de la imagen del relayer ni del APK. De los Wasm, solo si el job `verify-build` lo comprueba.
14. La 0.5.0 no actualiza encima de la 0.4.0: hay que desinstalar, y las wallets locales de la 0.4.0 se pierden si no se exportaron.
15. La métrica es de testnet, con pagos de prueba. No mide comportamiento de visitantes reales.

## Dónde se explica cada uno

| Límite | Qué más conviene saber | Dónde |
|---|---|---|
| 2 | También puede cambiar el de `pocket`, el contrato del pago diferido, que guarda lo que haya en los bolsillos abiertos. No hay una función para cambiar al admin. Lo que puede hacer, función por función | [contracts/roles.md](contracts/roles.md#lo-que-puede-el-admin) |
| 3 | La cuenta del operador también registra territorios y premios, da de baja comercios y mueve fondos entre el Pool y el adaptador. No emite credenciales donde el territorio tiene admin propio | [contracts/roles.md](contracts/roles.md#un-relayer-comprometido) |
| 4 | Los puntos y los canjes de premios también quedan en la cadena con la dirección del pagador | [data-inventory.md](data-inventory.md#lo-que-es-público-para-siempre), [contracts/limits.md](contracts/limits.md#privacidad-más-allá-del-evento-de-pago) |
| 5 | El contrato acepta la baja firmada por el comercio, pero la app no la ofrece: hoy se le pide a quien opera el territorio | [architecture.md](architecture.md#registro-y-baja-de-comercio), [consent/README.md](consent/README.md) |
| 6 | La app redondea la posición antes de mandarla al relayer | [consent/README.md](consent/README.md) |
| 7 | Quien reparte los códigos comprueba a quién se los da. RAÍZ no lo comprueba | [architecture.md](architecture.md#invitación-y-credencial) |
| 8 | Mientras existe la sal del día, dos días, quien tenga la base del relayer puede deshacer el seudónimo | [Inventario de datos del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/data-inventory.md#la-ip-del-cliente) |
| 9 y 10 | Lo medido, con sus transacciones, y quién paga | [ttl.md](ttl.md) |
| 11 | Dos relayers con la misma cuenta se pisan las transacciones | [Despliegue del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/deployment.md#base-de-datos-sqlite) |
| 12 | El RPC de testnet conserva unos 7 días. Un hueco no se rellena | [Operación del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#huecos) |
| 13 | `verify-build` recompila los Wasm en cada PR y, con un despliegue publicado, los compara con los desplegados | [deployment.md](deployment.md#los-contratos) |
| 14 | La app no tiene una opción de exportar. Una wallet de frase semilla se recupera con las 12 palabras que se anotaron al crearla | [deployment.md](deployment.md#la-app) |
| 15 | Cuenta pagos, no personas | [metric.md](metric.md#límites) |

## Testnet se reinicia

La red de pruebas de Stellar se borra entera varias veces al año. Con ella se van los contratos, los comercios, las credenciales, los saldos y las transacciones que cita la evidencia. Según su documentación, los reinicios se avisan con al menos dos semanas, en 2026 no queda ninguno previsto y los de 2027 no están anunciados ([Stellar, consultado el 17-dic-2026](https://developers.stellar.org/docs/networks)).

Después de un reinicio hay que desplegar los contratos otra vez y volver a dar de alta el territorio. También hace falta una versión nueva de la app, porque lleva dentro las direcciones de los contratos ([deployment.md](deployment.md)).

## El historial de pagos vive en el teléfono

El evento de un pago no lleva la dirección de quien paga, así que los pagos a comercios que enseña la app son los que ella misma guardó. Se pierden al cerrar la sesión y al desinstalar la app. Con ellos vuelven a cero los comercios, los territorios y los aportes del RAÍZ Passport; el saldo y los puntos no cambian. Si Android cierra la app mientras se envía un pago, ese pago puede entrar y no quedar en el historial. El saldo sí lo refleja.

## El pago sin señal

Tiene límites propios:

- **El dinero se separa antes, con señal, y queda bloqueado.** Lo que sobre se recupera a los tres días, más o menos, y no antes.
- **Hace falta un teléfono con Android 12 y las llaves en su hardware.** En algunos teléfonos es el hardware el que controla que cada llave se use una sola vez (nivel A); en otros, Android (nivel B). La app dice cuál es. En el nivel B, un teléfono modificado podría firmar muchos pagos con la misma llave: cobra el primero que llegue al contrato, y los demás comercios pierden el suyo.
- **Mientras el comercio no lo cobra, el pago es una promesa firmada.** Si no lo cobra a tiempo, ya no vale, y quien pagó puede recuperar ese dinero.
- **Al reiniciar el teléfono sin señal, la app no sabe si el plazo para pagar ya pasó.** Lo avisa y deja pagar: quien lo comprueba es el comercio. Al volver la señal lo sabe otra vez.
- **Quien tenga el teléfono desbloqueado puede pagar con el dinero separado,** también si la wallet es de passkey. Con el bloqueo biométrico de la app, que se enciende en Perfil, cada pago pide huella, rostro o PIN. Pero se apaga ahí mismo sin pedirlos: no para a quien coja el teléfono con la app ya abierta.
- **El comercio tiene que haber usado la app con internet en las últimas 24 horas, y no haber reiniciado el teléfono después.** Si no, la app no puede saber si un pago sigue en plazo, y no lo acepta. La pantalla de cobros dice hasta qué hora puede.
- **Dos teléfonos sin señal no se pueden avisar.** Quien paga puede enseñar el mismo QR en dos cajas, y las dos lo aceptan. Solo se cobra una vez.
- **El cobro automático depende del teléfono.** Algunos cierran las apps para ahorrar batería. La app dice antes de cuándo conviene abrirla con internet, y otro teléfono con la app y señal puede cobrarlo.
- **Para cobrar desde la app hace falta el relayer de RAÍZ o, si falla, Friendbot, que solo existe en testnet.** El relayer paga la comisión de la red. Si no lo cobra, lo hace el teléfono con una cuenta nueva que recibe XLM de Friendbot. Ni el comercio ni quien le ayuda pagan nada. Si fallan los dos, la app lo dice y lo sigue intentando. Fuera de ella lo cobra cualquier cuenta con XLM. Con dinero real, esa segunda comisión tendría que ponerla alguien.
- **Los puntos no llegan a la persona.** Se quedan en el contrato `pocket`.
- **Al desinstalar la app hace falta el identificador del bolsillo** para pedir lo que sobre. La app lo enseña, y con él lo puede pedir cualquiera: siempre vuelve a la wallet que separó el dinero.

## Otras listas

Hay dos listas más. Los límites de los contratos, con su valor y su test, están en [contracts/limits.md](contracts/limits.md). Los del depósito con el anchor de prueba están en [sep10-sep24-limits.md](sep10-sep24-limits.md).
