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

Tiene límites propios. Desde la versión que sigue a la 0.6.0-beta.1, la app enseña estos en «Lo que conviene saber», con las mismas palabras:

<!-- Desde aquí escribe scripts/sync_risks.py (es): no se edita a mano. -->

- **Es una prueba, no dinero real.** RAÍZ funciona en la red de pruebas de Stellar y nadie ha auditado su seguridad. Quien administra el contrato que guarda el dinero separado puede cambiar sus reglas en cualquier momento.
- **No es un pago privado.** Cualquiera puede ver en la red qué cuenta separó el dinero y qué comercios lo cobraron, cuánto y cuándo. No se puede borrar.

**Si pagas**

- **El dinero que separas queda bloqueado.** Solo sirve para pagar sin señal. Lo que sobre lo recuperas unos tres días después, con un botón, y antes no se puede. No desinstales la app mientras tanto.
- **Un pago firmado no se puede anular.** Vale hasta que acabe su plazo. Si el comercio dice que no le salió, enséñale el mismo QR, que está en Mis sobres: no se cobra dos veces. Si le firmas otro, puede cobrar los dos.
- **Con tu teléfono desbloqueado, otra persona puede pagar.** Puede gastar el dinero que tengas separado. Enciende el bloqueo biométrico en Perfil: cada pago pedirá tu huella, tu rostro o tu PIN.

**Si cobras**

- **Hasta que veas «Cobrado», es una promesa.** Si el pago no llega a la red antes de su plazo, ya no vale, y quien pagó recupera su dinero. Abre la app con internet cuanto antes. Lo que arriesgas es la suma de lo que has aceptado y aún no se ha cobrado.
- **Sin señal no se sabe si un pago ya se usó.** El mismo QR se puede enseñar en dos cajas tuyas, y solo se cobra una vez. En el nivel A, el hardware del teléfono que paga impide firmar otro pago con la misma llave. En el nivel B lo controla Android: un teléfono modificado podría firmar dos, y solo se paga el primero que llegue a la red.
- **El recibo de RAÍZ no confirma el pago.** Dice lo que RAÍZ vio al firmarlo: que el dinero estaba separado, y el nivel del teléfono. Puede ser viejo. Y podría ser falso si alguien robara la clave de RAÍZ, o la de un fabricante de teléfonos. Con internet, la app mira la red.

<!-- Hasta aquí escribe scripts/sync_risks.py. -->

Y hay más:

- **Para pagar hace falta Android 12 y que el teléfono guarde las llaves en su hardware.** La app lo comprueba antes de separar el dinero, y dice de qué nivel es el teléfono, A o B.
- **Al reiniciar el teléfono sin señal, la app no sabe si el plazo para pagar ya pasó.** Lo avisa y deja pagar: quien lo comprueba es el comercio. Al volver la señal lo sabe otra vez.
- **El bloqueo biométrico viene apagado.** Con él apagado se puede gastar el dinero separado, también si la wallet es de passkey: la huella se pide al separarlo. Encendido, hasta la 0.6.0-beta.1 se apaga sin pedir nada: no para a quien coja el teléfono con la app ya abierta. En las versiones siguientes, apagarlo pide la huella, el rostro o el PIN.
- **El comercio tiene que haber usado la app con internet en las últimas 24 horas, y no haber reiniciado el teléfono después.** Si no, la app no puede saber si un pago sigue en plazo, y no lo acepta. La pantalla de cobros dice hasta qué hora puede.
- **El cobro automático depende del teléfono.** Algunos cierran las apps para ahorrar batería. La app dice antes de cuándo conviene abrirla con internet, y otro teléfono con la app y señal puede cobrarlo.
- **Para cobrar desde la app hace falta el relayer de RAÍZ o, si falla, Friendbot, que solo existe en testnet.** El relayer paga la comisión de la red. Si no lo cobra, lo hace el teléfono con una cuenta nueva que recibe XLM de Friendbot. Ni el comercio ni quien le ayuda pagan nada. Si fallan los dos, la app lo dice y lo sigue intentando. Fuera de ella lo cobra cualquier cuenta con XLM. Con dinero real, esa segunda comisión tendría que ponerla alguien.
- **Los puntos no llegan a la persona.** Se quedan en el contrato `pocket`.
- **Al desinstalar la app hace falta el identificador del bolsillo** para pedir lo que sobre. La app lo enseña, y con él lo puede pedir cualquiera: siempre vuelve a la wallet que separó el dinero.
- **El aporte que se ve sin señal lo calcula el teléfono.** El definitivo lo pone el contrato al cobrar. Si el admin cambiara el 2 % con dinero separado, los pagos ya firmados con aporte podrían no cobrarse: [qué pasaría](threat-model.md#el-pool-cambia-el-2-).

## Otras listas

Hay dos listas más. Los límites de los contratos, con su valor y su test, están en [contracts/limits.md](contracts/limits.md). Los del depósito con el anchor de prueba están en [sep10-sep24-limits.md](sep10-sep24-limits.md).
