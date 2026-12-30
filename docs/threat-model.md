# Modelo de amenazas de RAÍZ v2

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Este documento dice qué promete RAÍZ, qué test comprueba cada promesa y qué puede salir mal de todos modos. Cubre los contratos, la app y el relayer. Sirve a quien revisa la entrega y a quien tiene que decidir si confía en el sistema.

Nadie de fuera ha revisado el diseño ni el código. Si encuentras un fallo, [SECURITY.md](../SECURITY.md) dice cómo avisar en privado.

## En corto

- **Un pago firmado no se puede cambiar.** Nadie puede tocarle el comercio, el precio ni si lleva aporte, ni cobrarlo dos veces. Cuánto es el aporte también lo fija la firma, salvo en un pago firmado sin señal: ahí lo calcula el contrato al cobrar.
- **Sin señal, un comercio puede entregar una venta que después no cobra.** El contrato impide cobrar dos veces y sacar dinero de más. Pero hasta que la app dice «Cobrado», el comercio tiene una promesa firmada, y no dinero. Cuándo puede fallar, y qué test comprueba lo demás, está en [amenaza por amenaza](#el-pago-sin-señal-amenaza-por-amenaza).
- **El fondo de un territorio solo paga propuestas aprobadas, pero aprueba quien tiene credencial.** Quien controle la cuenta del operador puede dar credenciales a direcciones suyas y, en unos tres días, llevarse el fondo de un territorio que no tenga admin propio.
- **Quien tenga la clave del admin puede cambiar todo lo anterior,** sin espera ni segunda firma.
- **Pagar no es privado.** El evento de RAÍZ no dice quién pagó. La transacción sí, y es pública para siempre.
- **El relayer no sabe quién lo llama.** Cualquiera puede registrar comercios falsos y gastar los cupos del día.
- **RAÍZ se fía de servicios ajenos:** el RPC, Horizon, Friendbot, el que envía las transacciones de las wallets passkey y el anchor. Si uno miente, la app no siempre lo nota, y quien usa una wallet passkey puede perder lo que tenga en ella.

## Qué se protege

| Qué | Qué pasa si se pierde | Dónde está |
|---|---|---|
| El fondo de cada territorio | El territorio pierde su dinero | En el Pool. Lo que esté invertido, en Blend, a nombre del adaptador |
| El dinero de los bolsillos del pago sin señal | Lo pierde quien lo separó, o un comercio se queda sin cobrar | En el contrato `pocket` |
| La wallet de una persona | Quien la tenga paga, propone y vota por ella | En su teléfono |
| Las llaves de un solo uso de un bolsillo | Quien las use paga con lo que se separó, hasta el tope de cada una | En el hardware del teléfono que lo abrió |
| La credencial de residente | Es un voto en su territorio | En Governance |
| La clave del admin | Quien la tenga cambia el código de los cinco contratos y el de `pocket` | En frío: nunca en CI ni en el relayer |
| La clave de la cuenta del operador | Quien la tenga registra comercios y, donde no hay admin propio, decide quién vota | En el servidor del relayer |
| Las llaves del operador | Cada una deja pedir al relayer una clase de operación | En el equipo de quien la usa |
| La clave de los recibos del pago sin señal | Quien la tenga firma los recibos que quiera: de un bolsillo que no existe, o de uno que sí, con otras llaves, más tope o mejor nivel. Un comercio sin señal los daría por buenos. No firma transacciones ni mueve dinero | En el servidor del relayer |

Quién paga a quién, dónde está un comercio y quién reside en un territorio no se protegen: son datos públicos. Cuáles son, dónde quedan y cuánto duran está en el [inventario de datos](data-inventory.md).

## Quién puede atacar

Cada apartado dice lo que esa persona o ese servicio puede hacer, y después lo que no.

### Cualquiera con internet

Puede:

- **Registrar comercios falsos,** con la dirección, el nombre y el sitio que quiera. También con el nombre de un comercio que ya existe. El relayer comprueba que el consentimiento esté en su lista, no que alguien lo aceptara.
- **Cobrar en lugar de un comercio cambiándole el código QR.** Antes de pagar, la app enseña el nombre y la categoría con que se registró quien cobra. Si tiene nombre, no enseña su dirección, y no avisa de que otro comercio se llame igual.
- **Dejar al relayer sin cupos hasta el día siguiente.** Con cinco direcciones IP se agota el USDC de prueba del día, y con dos, los registros de comercios. Vuelven a las 00:00 UTC. Pagar, proponer y votar no pasan por el relayer y siguen funcionando.
- **Impedir que una red canjee invitaciones.** Diez códigos inventados bloquean su IP hasta una hora, también para quien la comparta.
- **Saber quién reside en un territorio y qué votó.** Lo dice la cadena.

No puede dar una credencial sin un código válido, cambiar los datos de un comercio registrado, cambiar el pago de otra persona ni sacar dinero del fondo.

Los cupos del relayer y lo que no impiden están en [su modelo de amenazas](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/threat-model.md#abuso-qué-se-puede-hacer-y-qué-lo-acota).

### Quien tenga un código de invitación o una credencial

- **El código es al portador.** Quien lo tenga lo canjea para la dirección que quiera, y nadie comprueba que viva en el territorio. Esa credencial se puede revocar, pero los votos que ya dio siguen contando.
- **Un solo residente puede dejar a su territorio sin propuestas nuevas,** a fuerza de crear muchas. Con 398 la app ya no puede leer la lista, y con 5 449 no cabe ninguna más.

No puede votar dos veces ni votar en una propuesta anterior a su credencial. La excepción es el ledger en que se crea la propuesta, y solo la puede aprovechar quien emite las credenciales: está en los [límites de Governance](contracts/limits.md#governance).

### Quien tenga el teléfono de otra persona

Con el teléfono desbloqueado:

- **Si la wallet es de frase semilla, puede pagar, proponer y votar.** El bloqueo propio de la app viene apagado. Encendido, pide huella, rostro o PIN al abrir la app, al volver a ella y al confirmar un pago. Desde la versión que sigue a la 0.6.0-beta.1, también para apagarlo: quien coja el teléfono con la app ya abierta no puede pagar. En las anteriores puede apagarlo y pagar. Proponer, votar y canjear puntos no lo pide en ninguna. En Android 9 y 10 solo se puede encender desde esa misma versión.
- **Si la wallet es de passkey, el teléfono pide huella, rostro o PIN en cada firma.**
- **Si hay dinero separado para pagar sin señal, puede pagar con él,** también con passkey: la huella se pide al separarlo, no en cada pago. No pasa del tope de cada pago. Tampoco del plazo, salvo que el teléfono se haya reiniciado sin señal: entonces la app avisa y deja firmar, y lo comprueba el comercio. Con el bloqueo de la app encendido, sí la pide en cada uno.
- **Cerrar la sesión no lo borra todo.** Quedan la cuenta de depósito, con sus propias claves, y el identificador de la passkey con la dirección de su wallet. Con estos dos datos no se puede entrar ni firmar. Quedan también los pagos sin señal de todas las wallets que han pasado por el teléfono: quién pagó, a qué comercio, cuánto y cuándo. Cada uno solo le paga a su comercio. Qué guarda el teléfono, archivo por archivo, está en el [inventario](data-inventory.md#el-teléfono).

La app no vuelve a enseñar la frase semilla después de crearla. Al importar una, el teclado del teléfono ve las palabras. La app no se defiende de un teléfono con root, ni avisa. La excepción es el pago sin señal: con el arranque desbloqueado o un sistema sin verificar, el operador no da recibos y la app no deja pagar así. Qué se le escapa está en [un teléfono modificado](#un-teléfono-modificado).

### Quien controle la cuenta del operador

Es la cuenta con la que firma el relayer. Puede:

- **Llevarse el fondo de un territorio sin admin propio.** Da credenciales a direcciones suyas, propone pagarse el fondo, aprueba la propuesta con esos votos y la cobra a los tres días. Un test lo reproduce, con 11 credenciales suyas contra los 10 residentes: [`adv_role_rotating_the_operator_does_not_stop_a_vote_it_already_won`](../contracts/treasury/src/test/adv.rs). Cambiar de operador o revocar las credenciales después no lo para: [por qué](contracts/roles.md#lo-que-rotar-no-para).
- **Registrar territorios, comercios y premios falsos,** y dar de baja comercios buenos.
- **Cambiar a qué fondo va un aporte,** también el de un pago firmado que aún no ha entrado en la red. Le basta con dar de baja al comercio y registrarlo en otro territorio.

Quien entre además en la máquina del relayer puede leer su base, que no está cifrada. Qué hay en ella está en el [inventario](data-inventory.md#el-relayer).

No puede cambiar el código de los contratos, nombrar a otro operador, cambiar un pago, sacar dinero sin una propuesta aprobada ni dar credenciales donde hay un admin propio.

El primer punto solo se cierra nombrando un admin propio en cada territorio, que entonces tiene ese mismo poder en el suyo. La [auditoría](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#auditoría) y la orden [`audit reconcile`](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#conciliar-las-credenciales-v2) del relayer descubren una credencial que no salió de un código, pero cuando ya se emitió.

### Quien robe una llave del operador

Las llaves del operador firman peticiones al relayer, nunca transacciones. Hay tres clases, y cada una sirve para una cosa:

| Llave | Qué puede hacer quien la robe | Qué lo acota |
|---|---|---|
| `invites` | Crear códigos y canjearlos para direcciones suyas, donde no hay admin propio. Con votos suficientes llega al fondo por el mismo camino que la cuenta del operador | 20 canjes al día, entre todos. Al retirar la llave, sus códigos sin canjear dejan de valer. Las credenciales ya emitidas siguen |
| `credentials` | Revocar a los residentes de los territorios sin admin propio | No tiene cupo diario. Cada revocación queda en la auditoría. Una credencial nueva no vota en las propuestas que ya estaban |
| `registry` | Crear territorios y dar de baja comercios | No tiene cupo diario. Cada operación queda en la auditoría. El comercio se puede registrar otra vez; un territorio no se puede borrar |

Qué hacer si pasa: [si la llave del operador se compromete](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#si-la-llave-del-operador-se-compromete).

### Quien tenga la clave del admin

Puede cambiar el código de los cinco contratos, y con él cualquier regla de este documento: quién mueve el fondo, cuánto es el aporte o qué hace falta para aprobar una propuesta. Puede cambiar también el de `pocket` y [llevarse lo que haya en los bolsillos](#la-clave-del-admin). Y nombra al operador y al admin de cada territorio. Nada en los contratos lo retrasa ni pide otra firma. Lo que puede, función por función, está en [contracts/roles.md](contracts/roles.md#lo-que-puede-el-admin).

Por eso esa clave se guarda en frío, y el relayer no arranca con ella (TM-V2-06). Un cambio de código publica el evento `upgraded`: se ve, pero después.

### El anchor de prueba

Puede quedarse con un depósito o entregar menos de lo que dijo. Ve la cuenta, el monto y todo lo que la persona escriba en su página, que se abre en el navegador.

No puede hacer que la app firme otra cosa que su reto de entrada, que la app comprueba antes de firmar. Tampoco llega a una wallet passkey: el depósito entra en una cuenta aparte, guardada en el teléfono. La app solo cambia ese dinero por su cuenta si el cambio entrega al menos el 97 %.

### El RPC y Horizon

La app y el relayer se creen lo que responden. Si uno miente, puede:

- **Enseñar datos falsos:** saldos, comercios, propuestas, recibos, o que un pago sin señal ya se cobró. También puede callar, o no enviar una transacción.
- **Conseguir que el relayer firme recibos de un bolsillo que no existe.** Antes de firmarlos le pregunta al RPC si ese bolsillo está abierto.
- **Conseguir que una wallet passkey firme otra operación.** La app se fía del RPC para preparar lo que firma la passkey. En un pago, y al separar dinero para pagar sin señal, comprueba justo antes de firmar que sea lo que enseñó en pantalla, y si no lo es no firma. Para recuperar ese dinero no hace falta la firma de la wallet: si el RPC la pide, tampoco firma. Se prueba con un RPC que miente. En lo demás no lo comprueba: votar, proponer, contar los votos, pedir que se pague una propuesta y canjear. Eso solo se ha leído en el código.
- **Encarecer las transacciones de una wallet de frase semilla.** En esas wallets la app escribe la llamada y la firma, así que el RPC no puede cambiarla. Pero la app acepta la comisión de red que diga el RPC, sin tope.
- **Saber quién pregunta por qué.** Ve la IP del teléfono junto a las direcciones que consulta.

### Los demás servicios

- **El servicio que envía las transacciones de las wallets passkey** también las paga. Las ve todas, y puede no enviarlas o retrasarlas. No puede cambiar las que firma la passkey, porque la firma cubre la llamada. Al crear la wallet, en cambio, la app se fía de él y del RPC, y no comprueba después quién quedó como firmante. Si uno de los dos miente, otra persona puede controlar esa wallet.
- **El buscador de wallets passkey,** que viene con la biblioteca de las passkeys, no interviene. Cuando alguien vuelve a entrar, la app calcula la dirección de su wallet a partir de la passkey, sin preguntarle. Por eso no puede mandar a nadie a la wallet de otra persona, ni sabe quién entra.
- **Friendbot** regala el XLM de prueba con el que un teléfono paga la comisión de un cobro si el relayer no lo cobra. Puede no darlo, y entonces, desde la app, ese cobro depende solo del relayer. Ve la IP del teléfono y la cuenta nueva, y con ella puede encontrar el cobro en la red. No puede cambiarlo ni quedarse con el dinero.
- **GitHub** compila los contratos, la app y el relayer. Qué se puede comprobar, y qué sin fiarse de él, está en [deployment.md](deployment.md). Quien pueda escribir en `main` puede cambiar cómo se compila.
- **Mapbox** ve la zona que se mira en el mapa y las direcciones que se buscan. No interviene en los pagos.

## Qué se afirma y con qué test

Cada fila es una promesa y el test que la comprueba. El identificador, cuando lo hay, es el del plan del SOW 2 y está en el nombre del test. Un nombre acabado en `*` son todos los tests que empiezan así. Cómo quedó cada uno se ve en [las ejecuciones de GitHub que los corren todos][corrida], con la sesión iniciada.

Un test demuestra lo que ejercita y nada más. Lo que se comprobó contra la red está en [EVIDENCE.md](../EVIDENCE.md).

### El pago sin señal, amenaza por amenaza

Mientras tiene señal, quien paga separa dinero en el contrato `pocket`: es su *bolsillo*. Después, sin ella, su teléfono firma cada pago con una llave que sirve una sola vez. Ese pago firmado es el *sobre*. El comercio lo lee de un QR, lo comprueba con su teléfono y lo cobra cuando vuelve la señal. El *recibo* es la palabra firmada del operador de que ese bolsillo existe y de que sus llaves nacieron en un teléfono de verdad. Los plazos se cuentan en *ledgers*, los bloques de Stellar: hay uno cada cinco segundos, más o menos. Cómo funciona todo por dentro está en la [especificación](protocol/pocket-envelope-v1.md).

Hay dos preguntas distintas, y conviene no mezclarlas:

- **¿Puede alguien cobrar dos veces, o sacar dinero que no es suyo?** No, mientras el código del contrato sea el de ahora. Lo impone la red, con cada pago y para cualquiera.
- **¿Puede un comercio sin señal entregar una venta que después no va a cobrar?** Sí, en los casos de la última columna. Hasta que su app no dice «Cobrado», tiene una promesa firmada y no dinero.

| Amenaza | Qué la para | Qué queda |
|---|---|---|
| [Un sobre falso o cambiado](#un-sobre-falso-o-cambiado) | El contrato. Sin señal, también el teléfono del comercio | Nada, mientras no roben la clave de los recibos ni mienta el servidor de la red que usa el relayer |
| [El mismo sobre, otra vez](#el-mismo-sobre-otra-vez) | El contrato, siempre. Sin señal, el teléfono que ya lo vio | Dos cajas sin señal aceptan el mismo QR |
| [Firmar dos veces, en el nivel A](#firmar-dos-veces-en-el-nivel-a) | El hardware de seguridad del teléfono de quien paga | Fiarse de ese hardware |
| [Firmar dos veces, en el nivel B](#firmar-dos-veces-en-el-nivel-b) | Android, en el teléfono de quien paga | Con permisos de administrador se puede hacer |
| [Una pasarela maliciosa o caída](#una-pasarela-maliciosa-o-caída) | El teléfono del comercio, que mira el contrato y sabe cobrar solo | Si falla también Friendbot, se cobra desde fuera de la app |
| [Un sobre vencido](#un-sobre-vencido) | El contrato, con el plazo para cobrar. El teléfono del comercio, con el de pagar | Quien no cobra a tiempo pierde la venta |
| [El reloj del comercio, cambiado](#el-reloj-del-comercio-cambiado) | El teléfono del comercio, que no mira la hora | Un servidor de la red atrasado |
| [Una clave del operador, robada](#una-clave-del-operador-robada) | Para el dinero, el contrato. Para un comercio sin señal, nadie | Un comercio sin señal da por bueno un bolsillo que no existe |
| [Un recibo viejo](#un-recibo-viejo) | El contrato, que no deja salir el dinero antes de tiempo | Sin señal no se sabe si la llave ya pagó |
| [Una llave de atestación filtrada](#una-llave-de-atestación-filtrada) | El relayer, con la lista de revocadas de Google | Hasta que Google la revoca, nadie lo nota |
| [Un teléfono modificado](#un-teléfono-modificado) | El relayer, que no le da recibos | Un fallo del sistema que no se ve en el arranque |
| [La clave del admin](#la-clave-del-admin) | Nadie. Para la wallet de quien paga, la app | Puede llevarse lo que haya en los bolsillos |
| [Llaves de otro teléfono](#llaves-de-otro-teléfono) | El relayer, si los certificados son de otras llaves | Se puede pagar con llaves que están en otro aparato |
| [El Pool cambia el 2 %](#el-pool-cambia-el-2-) | El contrato `pocket` | Los sobres con aporte ya firmados no se cobran |
| [Un teléfono desbloqueado, en otras manos](#un-teléfono-desbloqueado-en-otras-manos) | El bloqueo de la app, si está encendido | Viene apagado, y le vale el PIN del teléfono |

Las doce primeras son las que pide el SOW 3, en su orden. Las tres últimas salieron al escribir este documento. Cada fila de las tablas siguientes lleva el test que la comprueba y un enlace a las ejecuciones de GitHub que los corren.

#### Un sobre falso o cambiado

Alguien inventa un sobre, o coge uno bueno y le cambia el comercio, el monto, el aporte o la firma. O le pone un recibo falso, para que un comercio sin señal entregue la venta.

| Qué se afirma | Test | Corrida |
|---|---|---|
| A un sobre no se le puede cambiar el comercio, el monto, el aporte ni el número de llave. El contrato no lo paga, y el original se cobra después | [`tampered_merchant`](../contracts/pocket/src/test/attacks.rs), [`tampered_amount`](../contracts/pocket/src/test/attacks.rs), [`tampered_flag`](../contracts/pocket/src/test/attacks.rs), [`tampered_key_index`](../contracts/pocket/src/test/attacks.rs) | [corrida] |
| Una firma mal hecha no cobra nada. Tampoco la otra forma matemática de una firma buena | [`malformed_signature`](../contracts/pocket/src/test/attacks.rs), [`high_s_signature`](../contracts/pocket/src/test/attacks.rs) | [corrida] |
| El contrato y la app arman el mismo mensaje, byte a byte, y ninguno da por buenos los 14 sobres malos de los [vectores](../contracts/vectors/pocket/envelope-v1.json), los ejemplos que comparten | [`envelope_fixture_v1_matches`](../contracts/pocket/src/test/vectors.rs), [`envelope_fixture_v1_matches`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketVectorsTest.kt) | [corrida] |
| Un pago por encima del tope no entra, aunque lo haya firmado la llave | [`amount_over_cap_rejected`](../contracts/pocket/src/test/redeem.rs) | [corrida] |
| Sin señal, la app del comercio rechaza los 48 QR malos de los vectores y dice por qué. Entre otros, los que llevan el recibo de otro bolsillo o de otra llave, y los que cambian el tope, los plazos o el nivel | [`cada QR malo se rechaza por su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketVectorsTest.kt), [`sin señal cada pago malo se rechaza por su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | [corrida] |
| Con señal manda lo que conteste la red, y no el recibo. Si no conoce ese bolsillo, el pago no se acepta | [`manda lo que dice la red, y no el recibo del QR`](../android/app/src/test/java/com/raiz/app/data/pocket/OnlineReaderTest.kt), [`si la red no conoce el bolsillo no se acepta`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | [corrida] |
| El relayer rechaza un sobre malo antes de gastar nada, y solo firma recibos de bolsillos que, según el servidor de la red, están en la cadena | [`TM-PKT-23`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts), [`TM-PKT-26`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) | [corrida] |

**Lo que queda.** Con la clave de los recibos robada sí se puede engañar a un comercio sin señal: está en [una clave del operador, robada](#una-clave-del-operador-robada). Con el mismo resultado, también si miente [el RPC](#el-rpc-y-horizon) que usa el relayer: firmaría, con su clave buena, los recibos de un bolsillo que no existe.

#### El mismo sobre, otra vez

Alguien intenta cobrar dos veces el mismo sobre, o usarlo en otro bolsillo o en otra red. O vuelve a enseñar el mismo QR para llevarse otra venta.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Cada llave paga una sola vez, con el mismo sobre o con otro. Las demás siguen sirviendo | [`key_redeems_once`](../contracts/pocket/src/test/redeem.rs) | [corrida] |
| Un sobre no vale en otro bolsillo, en otro contrato ni en otra red, aunque las llaves sean las mismas | [`replay_other_pocket`](../contracts/pocket/src/test/attacks.rs), [`replay_other_contract`](../contracts/pocket/src/test/attacks.rs), [`replay_other_network`](../contracts/pocket/src/test/attacks.rs) | [corrida] |
| El mismo sobre, mandado varias veces al relayer, a la vez o después, da un solo pago y la misma respuesta | [`TM-PKT-21`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) | [corrida] |
| Un teléfono no acepta dos ventas con la misma llave, tampoco con otra wallet ni tras reiniciar. El mismo QR lo reconoce como el que ya tenía | [`una llave ya vista no se acepta otra vez, ni con otra wallet ni tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketStoreTest.kt), [`el mismo pago otra vez no es otro pago, y otro con la misma llave no se acepta`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`con señal tambien se anota la llave antes de enviar`](../android/app/src/test/java/com/raiz/app/ui/cobros/ReceiveEnvelopeViewModelTest.kt) | [corrida] |
| Un pago para la wallet abierta que la red ya le dio por cobrado tampoco vuelve a valer cuando ese teléfono se queda sin señal | [`lo que la red dio por cobrado no vuelve a valer sin señal, ni tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`una llave que ya pago otra cosa no vuelve a valer sin señal, ni tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`de dos pagos con la misma llave se recuerda cual se cobro, se lea antes el que se lea`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | [corrida] |
| El contrato recuerda qué sobre pagó cada llave, también después del reembolso | [`status_reports_paid_digest_without_history`](../contracts/pocket/src/test/redeem.rs) | [corrida] |

**Lo que queda.** Dos cajas del mismo comercio, sin señal, aceptan el mismo QR, porque no se pueden avisar. Se cobra una vez y la otra venta se pierde: [`dos telefonos sin señal aceptan el mismo pago, y se cobra una sola vez`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt). Pasa también en el nivel A, y para hacerlo basta una foto del QR, mientras no acabe el plazo para pagar. Con una dirección por caja no pasa.

#### Firmar dos veces, en el nivel A

Quien paga firma dos sobres distintos con la misma llave y se los enseña a dos comercios sin señal. Solo se cobra uno. En el nivel A, que una llave firme una sola vez lo controla el hardware de seguridad del teléfono.

| Qué se afirma | Test | Corrida |
|---|---|---|
| El relayer solo da el nivel A si el límite de un uso está en la lista de lo que controla el hardware, y no en la de Android | [`TM-PKT-27`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/vectors.test.ts), [`cada lista guarda lo suyo`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/keyDescription.test.ts) | [corrida] |
| Con los certificados de un teléfono de verdad que lo controla por hardware, un OPPO, sale el nivel A | [`TM-PKT-28`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/phones.test.ts) | [corrida] |
| La app pide cada llave para una sola firma, y no firma dos pagos distintos con la misma | [`P-256, solo para firmar, un uso, el reto del bolsillo y sin StrongBox`](../android/app/src/test/java/com/raiz/app/data/pocket/KeySpecTest.kt), [`una llave no firma dos pagos distintos`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt) | [corrida] |
| El nivel lo firma el operador. Un QR que dice A con un recibo de nivel B se rechaza | [`cada QR malo se rechaza por su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketVectorsTest.kt) | [corrida] |
| Sin señal, el comercio ve el nivel antes de aceptar | [`el nivel del telefono de quien paga se ve antes de aceptar`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt) | [corrida] |
| Si aun así hay dos firmas, el contrato paga la primera que llega y dice cuál fue | [`two_merchants_one_paid_status_shows_winner`](../contracts/pocket/src/test/attacks.rs) | [corrida] |

**Lo que queda.** Hay que creer que el hardware cumple lo que dice y que sus certificados son auténticos. Además, que la segunda firma falle en un teléfono de nivel A no lo hemos visto: los dos en los que se probó son de nivel B.

#### Firmar dos veces, en el nivel B

En el nivel B, ese límite lo controla Android. Quien consiga permisos de administrador en su teléfono se lo salta, y firma con la misma llave los sobres que quiera.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Una llave así recibe el nivel B, y ese es el que va en su recibo | [`TM-PKT-28`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/phones.test.ts), [`firma un recibo por llave, con lo que dice la cadena y el nivel que da la atestación`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) | [corrida] |
| Antes de aceptar, el comercio ve que es una promesa y no dinero. Si el nivel no se pudo comprobar, la pantalla no dice ninguno | [`antes de aceptar se ve que es una promesa, y hasta cuando se puede cobrar`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt), [`sin nivel comprobado no se dice ninguno`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt) | [corrida] |
| Con señal, al leer el QR se sabe si la llave ya pagó otra cosa | [`con señal se sabe si la llave ya pago, a quien, y si aun hay plazo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | [corrida] |
| Si el otro sobre se cobra después, la app dice que este ya no vale, y no lo da por cobrado | [`cobrado con otro digest no es cobrado`](../android/app/src/test/java/com/raiz/app/data/pocket/OnlineReaderTest.kt), [`si la llave ya pago otra cosa se dice, y no se envia nada`](../android/app/src/test/java/com/raiz/app/ui/cobros/PromiseViewModelTest.kt) | [corrida] |
| Si al relayer le llegan los dos, cobra uno. El otro no gasta comisión | [`TM-PKT-22`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) | [corrida] |

**Lo que queda.** Con un teléfono modificado, una llave firma muchos sobres. El contrato paga el primero que llega, que puede ser el de un comercio de quien ataca, y los demás comercios que entregaron sin señal pierden su venta, cada uno hasta el tope del bolsillo. Dos firmas distintas de la misma llave prueban que se usó dos veces, no quién lo hizo.

En un moto g04 y en una Samsung Galaxy Tab S10 FE sin modificar, los dos de nivel B, la segunda firma falla: [lo que salió en el primero](../evidence/s3/d3/device/segunda-firma-paga.txt) y [en la segunda](../evidence/s3/d3/device/segunda-firma-cobra.txt). Se probó a mano, con [`aSecondSignatureWithTheSameKeyFails`](../android/app/src/androidTest/java/com/raiz/app/data/pocket/SecondSignatureTest.kt), que no corre en GitHub.

#### Una pasarela maliciosa o caída

La pasarela es el relayer: manda el sobre a la red y paga la comisión. Puede decir que cobró sin haber cobrado, quedarse con el sobre, tardar o no contestar.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Que diga «cobrado» no basta. La app mira el contrato y la transacción | [`el relayer dice pagado y la red no, y no es cobrado`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt), [`el hash de otra transaccion no es el del cobro`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt) | [corrida] |
| Si la red dice que falta por cobrar, lo cobra el teléfono del comercio desde una cuenta nueva, diga lo que diga la pasarela | [`si la red dice que falta por cobrar, lo cobra el telefono, diga lo que diga el relayer`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt), [`cada cobro sale de una cuenta nueva, que firma la misma que recibio los XLM`](../android/app/src/test/java/com/raiz/app/data/pocket/OneUseAccountsTest.kt) | [corrida] |
| También lo puede cobrar otro teléfono con señal, y a quien ayuda no le cuesta nada | [`sin el relayer se cobra igual, y tampoco lo paga quien ayuda`](../android/app/src/test/java/com/raiz/app/data/pocket/HelpCollectTest.kt) | [corrida] |
| Fuera de la app lo cobra cualquier cuenta con XLM, sin pasarela y sin el permiso de nadie | [`TM-PKT-30`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/redeem.test.ts), [`pool_v2_payment_with_contract_payer_real_auth`](../contracts/pocket/src/test/redeem.rs) | [corrida] |
| Una caída a mitad del cobro no paga dos veces, ni la del relayer ni la de la app | [`TM-PKT-20`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts), [`si la app muere entre enviar y anotar, no cobra dos veces`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt) | [corrida] |
| Si otra cuenta lo cobra antes, hay un solo pago | [`TM-PKT-24`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts), [`si otro lo cobra antes, el envio de este telefono falla y el pago sale cobrado`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt) | [corrida] |
| Si la pasarela se queda sin XLM, su cobro falla y la llave no se gasta | [`TM-PKT-25`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) | [corrida] |
| Por un cobro, la app no la espera más de medio minuto. Y si pide esperar para volver a intentarlo, un día como mucho | [`al relayer se le espera medio minuto por un cobro, y mas por los recibos`](../android/app/src/test/java/com/raiz/app/data/relayer/RelayerPocketTest.kt), [`el relayer no puede pedir que se espere mas de un dia`](../android/app/src/test/java/com/raiz/app/data/relayer/RelayerPocketTest.kt) | [corrida] |

**Lo que queda.** Si fallan a la vez la pasarela y Friendbot, que regala los XLM de la cuenta nueva, solo se cobra desde fuera de la app. La pasarela también puede negar los recibos a quien ya separó su dinero: no paga con él, y lo recupera a los tres días. Que no pueda cambiar un sobre está en [un sobre falso o cambiado](#un-sobre-falso-o-cambiado). Y la app se cree lo que diga [el servidor de la red](#el-rpc-y-horizon).

#### Un sobre vencido

Un bolsillo tiene dos plazos. En los que abre la app, un día para pagar y dos más para cobrar. Alguien enseña un sobre pasado el primero, o el comercio lo manda a la red pasado el segundo.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Sin señal, la app acepta un sobre hasta el último ledger del plazo para pagar, y solo si después quedan unas 48 horas para cobrar | [`se acepta hasta el ultimo ledger de su plazo`](../android/app/src/test/java/com/raiz/app/data/pocket/OfflineReaderPhoneTest.kt), [`cada QR malo se rechaza por su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketVectorsTest.kt) | [corrida] |
| El contrato paga hasta el último ledger del plazo para cobrar, y el reembolso empieza en el siguiente. Nunca se pueden hacer las dos cosas en el mismo | [`redeem_at_redeem_until`](../contracts/pocket/src/test/redeem.rs), [`redeem_after_redeem_until`](../contracts/pocket/src/test/redeem.rs), [`refund_at_redeem_until`](../contracts/pocket/src/test/refund.rs), [`refund_after_redeem_until`](../contracts/pocket/src/test/refund.rs) | [corrida] |
| Un sobre que llega tarde no se paga, ni antes ni después del reembolso | [`delayed_after_window_rejected`](../contracts/pocket/src/test/attacks.rs) | [corrida] |
| El relayer lo rechaza sin gastar comisión | [`TM-PKT-23`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) | [corrida] |
| El cobro queda pedido y espera a que haya señal, también tras reiniciar el teléfono | [`espera a que haya señal, y sigue pedido tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/SettleSchedulerTest.kt) | [corrida] |
| Cuando la red dice que ya no se puede cobrar, la app lo dice y deja de enseñar el QR | [`lo que ya no se puede cobrar lleva su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeTrackerTest.kt), [`vencido dice que ya no vale, y no enseña el QR`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt) | [corrida] |

**Lo que queda.** Si nadie cobra el sobre a tiempo, el comercio pierde esa venta y el dinero vuelve a quien pagó. El plazo para pagar lo miran los teléfonos, y no el contrato: el de quien paga, antes de firmar, y el del comercio, cuando no tiene señal. Después de él, el contrato paga igual mientras no acabe el de cobrar ([`delayed_inside_window_paid`](../contracts/pocket/src/test/attacks.rs)).

#### El reloj del comercio, cambiado

Alguien cambia la hora del teléfono del comercio, o lo reinicia, para que acepte un sobre vencido.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Sin señal, la app no mira la hora. Cuenta el tiempo que ha pasado desde la última señal, también el que el teléfono estuvo dormido | [`cambiar la hora del telefono no cambia que ledger es`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt), [`atrasar la hora del telefono no hace bueno un pago vencido`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`cuenta tambien el tiempo que el telefono pasa dormido`](../android/app/src/test/java/com/raiz/app/data/pocket/AndroidPhoneClockTest.kt) | [corrida] |
| Esa cuenta va por delante a propósito: redondea hacia arriba y suma un minuto | [`redondea hacia arriba y suma doce`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt), [`el reloj se mira antes de pedir el ledger`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt) | [corrida] |
| Si el teléfono se reinicia, o pasan 24 horas sin señal, la app no sabe por dónde va la red y no acepta nada | [`tras un reinicio no hay estimacion, aunque el reloj ya vaya por delante`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt), [`sin el contador de arranques no hay estimacion`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt), [`a las 24 horas justas vale, y despues no`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt), [`sin saber que ledger es no se acepta, y se dice por que`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | [corrida] |
| Con señal manda el ledger de la red, y no el reloj | [`con señal no hace falta estimar nada`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | [corrida] |
| Cambiar la hora no da por perdido un cobro | [`pasada la hora se avisa, y se sigue intentando`](../android/app/src/test/java/com/raiz/app/ui/cobros/PromiseViewModelTest.kt) | [corrida] |

**Lo que queda.** Si el servidor de la red va más de un minuto atrasado, la cuenta sale corta y se puede aceptar un sobre ya vencido. No se pierde nada si se cobra antes de que acabe el otro plazo. Y si alguien adelanta la fecha del teléfono más de 21 días, la app cerrada intenta los cobros una vez, al volver la señal, y si fallan no los repite: hay que abrirla con señal.

#### Una clave del operador, robada

En el pago sin señal cuentan tres. Con una se firman los recibos, que hacen bueno un bolsillo ante un comercio sin señal. Otra es la de la cuenta de Stellar del operador, que registra comercios y los da de baja. La tercera, la llave `registry`, le pide al relayer esas bajas.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Con la clave de los recibos robada se engaña a un comercio sin señal, con un bolsillo que no existe. A uno con señal, si la red contesta, no | [`con la clave de los recibos robada se engaña a un comercio sin señal, y no a uno con ella`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | [corrida] |
| Si un comercio aceptó un pago así, la app lo da por perdido cuando acaba el plazo que dice su recibo | [`un pago de un bolsillo que la red no conoce se cierra al acabar su plazo, y no antes`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt) | [corrida] |
| La app solo cree las claves que trae dentro, y puede traer varias | [`una clave de operador que no es la fijada no vale`](../android/app/src/test/java/com/raiz/app/data/pocket/ReceiptCheckTest.kt), [`puede haber varias claves, una por linea`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketDeploymentTest.kt) | [corrida] |
| Con ninguna de ellas se saca dinero de un bolsillo. Cobrar pide la firma de una de las llaves del bolsillo, y lo que sobra vuelve a quien lo abrió | [`envelope_fixture_v1_matches`](../contracts/pocket/src/test/vectors.rs), [`each_refund_goes_to_its_own_payer`](../contracts/pocket/src/test/refund.rs) | [corrida] |
| La cuenta del operador no puede cambiar el código del contrato | [`only_the_admin_upgrades_pocket_and_open_pockets_stay`](../contracts/upgrade/tests/upgrade/pocket.rs) | [corrida] |
| Si dan de baja a un comercio que tiene sobres por cobrar, las llaves de esos sobres no se gastan. Se cobran en cuanto se registra otra vez | [`unverified_merchant_reverts_key_unused`](../contracts/pocket/src/test/redeem.rs) | [corrida] |
| Son claves distintas: el relayer no arranca si la de los recibos ya tiene otro uso | [`los recibos se firman con una clave propia`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/config.test.ts) | [corrida] |

**Lo que queda.** Lo primero no lo impide nadie, y no tiene máximo: el monto y el plazo los elige quien ataca. Con un plazo muy largo, ese pago se queda como pendiente. El engaño sirve también con señal si la red no contesta en 12 segundos, o si no se entiende lo que contesta: entonces la app decide como si no la hubiera ([`si la red no contesta se decide como sin señal, y sin esperar mas de la cuenta`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`si la red contesta algo que no se entiende se decide como sin señal`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt)). Dura hasta que cada comercio instala una versión de la app que ya no traiga esa clave: cambiarla sin publicar otra versión queda para más adelante.

Quien robe la cuenta de Stellar o la llave `registry` puede tener a un comercio de baja hasta que acabe su plazo para cobrar. Y la clave de los recibos y la de esa cuenta están en el mismo servidor: quien entre en él se lleva las dos.

#### Un recibo viejo

El recibo dice cómo estaba el bolsillo cuando el operador lo miró. Desde entonces, esa llave pudo pagar otra cosa.

| Qué se afirma | Test | Corrida |
|---|---|---|
| El dinero de una llave sin usar no vuelve a quien lo separó hasta que acaba el plazo para cobrar. Vaciar su cuenta no cambia nada | [`refund_at_redeem_until`](../contracts/pocket/src/test/refund.rs), [`payer_drained_after_open_pocket_still_pays`](../contracts/pocket/src/test/attacks.rs) | [corrida] |
| A un recibo no se le puede cambiar nada, ni pasarlo a otro bolsillo o a otra llave | [`un recibo de otro bolsillo o de otra llave se rechaza`](../android/app/src/test/java/com/raiz/app/data/pocket/ReceiptCheckTest.kt), [`cada QR malo se rechaza por su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketVectorsTest.kt) | [corrida] |
| Con señal, la app ve lo que cambió desde entonces: si la llave pagó, a quién, y si aún hay plazo | [`con señal se sabe si la llave ya pago, a quien, y si aun hay plazo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | [corrida] |
| El relayer da siempre los mismos recibos, aunque la llave ya se haya usado. Un recibo no confirma ningún pago | [`pedirlos otra vez da los mismos`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) | [corrida] |

**Lo que queda.** Sin señal, el comercio no sabe si la llave ya pagó, y la app no dice de cuándo es el recibo. Con un teléfono sin modificar, lo único que se puede enseñar otra vez es el mismo QR: la llave desaparece al firmar.

#### Una llave de atestación filtrada

Que una llave nació en el hardware de un teléfono lo certifica otra, que viene de fábrica o la da Google: la llave de atestación. Quien consiga una filtrada puede certificar llaves de software, con el nivel que quiera.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Si un certificado está en la lista de Google, revocado o suspendido, no hay recibos | [`con un certificado revocado no vale, sea cual sea`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/chain.test.ts), [`lo suspendido también cuenta`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/revocation.test.ts), [`TM-PKT-28`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/phones.test.ts) | [corrida] |
| La lista se pide a Google cada vez que se comprueba un bolsillo, antes de firmar sus recibos. Si no se puede leer, no se firma nada y se puede reintentar | [`se pide de nuevo en cada verificación`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/revocation.test.ts), [`sin la lista de revocación no se firma nada, y se puede reintentar`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) | [corrida] |
| Con una llave auténtica de un teléfono no se puede certificar otra | [`alargada desde la llave no vale, aunque todas las firmas sean buenas`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/chain.test.ts) | [corrida] |

**Lo que queda.** Hasta que Google la mete en su lista, esas llaves pasan por nivel A. Los recibos que ya se dieron siguen valiendo hasta que acaba el plazo para pagar: un día en los bolsillos que abre la app, y unos siete como mucho en uno abierto directamente contra el contrato.

#### Un teléfono modificado

Alguien abre el bolsillo con el arranque desbloqueado, con otro sistema o con una copia cambiada de la app, para poder firmar dos veces.

| Qué se afirma | Test | Corrida |
|---|---|---|
| No hay recibos si el arranque está desbloqueado o sin verificar, o si el hardware no dice cómo fue. Tampoco si las llaves son de software o importadas | [`TM-PKT-27`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/vectors.test.ts) | [corrida] |
| Tampoco si las creó otra app, o una copia de RAÍZ firmada por otro | [`TM-PKT-27`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/vectors.test.ts), [`las llaves de otra app`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) | [corrida] |
| Basta con que falle una llave para que ninguna tenga recibo, y se dice por qué | [`una sola llave sin nivel deja sin recibos a todo el bolsillo`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts), [`si una llave falla por varias cosas, las dice todas`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) | [corrida] |
| Sin recibos, la app no deja pagar con ese dinero. Se recupera al acabar el plazo | [`solo se paga con un bolsillo que tiene sus recibos`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`rechazado por el verificador no paga, y al acabar el plazo se recupera todo`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketViewModelTest.kt) | [corrida] |
| Sin señal, un comercio no acepta un sobre sin un recibo del operador | [`sin señal cada pago malo se rechaza por su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | [corrida] |

**Lo que queda.** Un teléfono que arranca bien y tiene un fallo que da permisos de administrador pasa todo esto, y nadie lo detecta. En el nivel B le basta para firmar dos veces; en el A lo sigue impidiendo el hardware. El relayer tampoco mira la versión de Android ni sus parches, así que puede ser un teléfono con fallos conocidos.

#### La clave del admin

Quien la tenga puede cambiar el código de `pocket` sin espera y sin otra firma. Con otro código puede llevarse lo que haya en los bolsillos abiertos, o pedir permisos que el de ahora no pide.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Solo esa clave puede cambiarlo, y el cambio publica un evento. Si el código nuevo respeta las reglas, los bolsillos abiertos siguen igual | [`only_the_admin_upgrades_pocket_and_open_pockets_stay`](../contracts/upgrade/tests/upgrade/pocket.rs) | [corrida] |
| Nadie puede volver a llamar al constructor para poner otro admin u otro Pool | [`the_constructor_cannot_be_called_after_deploy`](../contracts/pocket/src/test/open.rs) | [corrida] |
| Al separar dinero, la app solo firma lo que enseñó, pida lo que pida la red | [`antes de mandarlo ya esta guardado, y solo se firma lo que se enseño`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt), [`ifTheNetworkAsksForAnythingElseNothingIsSigned`](../android/app/src/test/java/com/raiz/app/data/chain/SorobanContractInvokerTest.kt), [`al separar dinero tampoco se firma otra cantidad ni otro destino`](../android/app/src/test/java/com/raiz/app/data/stellar/KitSmartAccountCallerTest.kt) | [corrida] |
| Cobrar y recuperar el dinero no piden el permiso de nadie. Si un código nuevo lo pidiera, la app no firma | [`para cobrar y para recuperar el dinero no se autoriza nada, ni con semilla ni con passkey`](../android/app/src/test/java/com/raiz/app/data/chain/PocketClientTest.kt), [`whatAnyoneCanSendIsNotSignedIfTheNetworkAsksForThePermissionOfTheSender`](../android/app/src/test/java/com/raiz/app/data/chain/SorobanContractInvokerTest.kt), [`lo que puede mandar cualquiera sale sin la passkey, y si la piden no sale`](../android/app/src/test/java/com/raiz/app/data/stellar/KitSmartAccountCallerTest.kt) | [corrida] |
| El relayer no arranca con esa clave | [`TM-V2-06`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/startup.test.ts) | [corrida] |

**Lo que queda.** Que se lleve el dinero de los bolsillos no lo impide nada: se ve, pero después. Un código nuevo también podría pedir el permiso de la cuenta del relayer al cobrar, y el relayer lo daría, porque firma lo que le devuelve la simulación. En testnet es aceptable. Con dinero real no lo sería.

#### Llaves de otro teléfono

Quien abre el bolsillo registra llaves creadas en otro aparato, o presenta los certificados de unas llaves ajenas para respaldar unas suyas.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Los certificados de una llave solo valen para ella, y para el bolsillo y el contrato con los que se creó | [`la clave del bolsillo no es la atestiguada`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts), [`las llaves de otro bolsillo o de otro contrato: el reto no es el suyo`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) | [corrida] |
| Solo se miran los certificados cuyo hash quedó en la cadena al abrir el bolsillo | [`otro paquete, aunque sea bueno: no es el que se anotó al abrir, y ni se mira`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) | [corrida] |

**Lo que queda.** El nivel es el de la llave que firma, y no el del aparato que enseña el QR. Se puede pagar con llaves que están en otro teléfono, y nadie lo nota. Al comercio no le quita nada: cada llave paga una vez, esté donde esté.

#### El Pool cambia el 2 %

El porcentaje del aporte está en el código del Pool y en el de `pocket`. Si el admin cambia el del Pool con bolsillos abiertos, puede haber sobres ya firmados por personas que vieron el 2 %.

| Qué se afirma | Test | Corrida |
|---|---|---|
| `pocket` solo deja mover las dos cantidades exactas. Si el Pool pide otra cosa, paga menos o pide otra firma, el cobro se deshace entero y la llave no se gasta | [`a_pool_cannot_move_anything_but_the_two_transfers`](../contracts/pocket/src/test/bad_pool.rs), [`a_pool_that_moves_less_is_rejected`](../contracts/pocket/src/test/bad_pool.rs), [`a_pool_that_asks_for_a_signature_is_not_paid`](../contracts/pocket/src/test/bad_pool.rs) | [corrida] |
| Con otro porcentaje, los sobres sin aporte se cobran y los que lo llevan no. Lo que no se cobra vuelve a quien lo separó | [`with_another_percentage_only_the_envelopes_without_contribution_are_paid`](../contracts/pocket/src/test/bad_pool.rs) | [corrida] |
| La app no separa dinero si su cuenta del aporte no da lo mismo que la del Pool | [`antes de abrir, el Pool cobraria lo mismo que calcula la app`](../android/app/src/test/java/com/raiz/app/data/pocket/ContributionTest.kt), [`si despues no serviria para pagar, no se separa nada`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt) | [corrida] |
| Si se entera después de que cambió, deja de firmar con aporte. Vuelve a ofrecerlo cuando el porcentaje es otra vez el de antes | [`si el aporte cambia, no se firma con aporte hasta que vuelva a ser el de antes`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketKeeperTest.kt), [`si el aporte vuelve a ser el de antes, se vuelve a ofrecer`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketKeeperTest.kt), [`si el aporte cambia despues de apartar la llave, no se firma con el`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt) | [corrida] |

**Lo que queda.** Los sobres con aporte ya firmados no se podrían cobrar, y sus comercios perderían esas ventas. Si el admin cambiara también el código de `pocket`, se cobraría el porcentaje nuevo, y no el que vio quien firmó. Lo evita una regla escrita para quien tiene la clave, y no el contrato: [no cambiarlo mientras haya bolsillos por cobrar](contracts/roles.md#b-actualizar-un-contrato). Además, la app solo se entera si el Pool dice su porcentaje nuevo. Si cobrara otra cosa y siguiera diciendo 2 %, lo notaría al separar más dinero, pero no en un bolsillo ya abierto.

#### Un teléfono desbloqueado, en otras manos

Alguien coge el teléfono de quien separó dinero, abre la app y paga con él.

| Qué se afirma | Test | Corrida |
|---|---|---|
| Con el bloqueo encendido, no se firma un pago ni se separa dinero hasta que la persona pone la huella, el rostro o el PIN. Si no hay dónde pedírselo, tampoco | [`con el bloqueo encendido, un pago no se firma hasta que la persona se identifica`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketUnlockTest.kt), [`con el bloqueo encendido, un pago a medias tampoco se firma sin identificarse`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketUnlockTest.kt), [`con el bloqueo encendido, tampoco se separa dinero sin identificarse`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketUnlockTest.kt), [`con el bloqueo encendido, repetir lo que quedo en duda tampoco sale sin identificarse`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketUnlockTest.kt), [`si no hay donde pedir la huella, no se firma`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketUnlockTest.kt) | [corrida] |
| La app queda bloqueada al salir de ella, y al volver pide la huella, el rostro o el PIN. No la desbloquean ni girar el teléfono ni el botón Atrás. Leer un QR con su cámara no es salir, pero irse desde la cámara sí | [`con el bloqueo activado, arranca bloqueada y se bloquea al salir`](../android/app/src/test/java/com/raiz/app/ui/security/LockStateTest.kt), [`al salir se bloquea, y la huella se pide sola cada vez que se vuelve`](../android/app/src/test/java/com/raiz/app/ui/security/LockGateTest.kt), [`girar el telefono no pide la huella otra vez, ni la perdona`](../android/app/src/test/java/com/raiz/app/ui/security/LockStateTest.kt), [`con la app bloqueada, Atras sale de la app y no la desbloquea`](../android/app/src/test/java/com/raiz/app/ui/security/LockGateTest.kt), [`leer un QR no es salir de la app, y al volver no se pide la huella`](../android/app/src/test/java/com/raiz/app/ui/security/QrReaderLockTest.kt), [`quien sale con la camara delante encuentra la app bloqueada`](../android/app/src/test/java/com/raiz/app/ui/security/QrReaderLockTest.kt) | [corrida] |
| Con el bloqueo apagado se puede gastar lo separado, pero no más del tope en cada pago. Fuera de plazo tampoco, salvo que el teléfono se haya reiniciado sin señal: entonces la app avisa y deja firmar, y lo comprueba el comercio | [`por encima del tope no firma`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt), [`sin bolsillo, sin llaves o fuera de plazo no se paga`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt), [`sin saber el ledger se puede pagar, y se sabe que no se sabe`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt) | [corrida] |
| Para apagar el bloqueo hay que identificarse. Si no, sigue encendido | [`apagar el bloqueo pide la huella, y sin ella sigue encendido`](../android/app/src/test/java/com/raiz/app/ui/profile/AppLockSwitchTest.kt), [`si no hay donde pedirla, no se apaga`](../android/app/src/test/java/com/raiz/app/ui/profile/AppLockSwitchTest.kt) | [corrida] |
| De Android 8 a 10 también se puede encender, si el teléfono tiene PIN. Ahí lo pide la pantalla del PIN del teléfono: quien lo pone una vez hace lo que pidió y abre la app, y quien no lo pone no hace nada. Si esa pantalla tapó la app, la encuentra bloqueada | [`con PIN en el telefono, el bloqueo se puede encender tambien en Android 9 y 10`](../android/app/src/test/java/com/raiz/app/ui/security/DeviceConfirmTest.kt), [`el PIN se pide una vez, y con el se hace lo que se pidio y la app queda abierta`](../android/app/src/test/java/com/raiz/app/ui/security/DeviceConfirmTest.kt), [`sin poner el PIN no se hace nada, y la app queda bloqueada`](../android/app/src/test/java/com/raiz/app/ui/security/DeviceConfirmTest.kt) | [corrida] |

**Lo que queda.** El bloqueo viene apagado. Quien sepa el PIN del teléfono puede apagarlo y pagar. Si al teléfono se le quita el PIN, el bloqueo deja de actuar. De Android 8 a 10 vale también la huella o el rostro que acepte la pantalla del PIN del teléfono, aunque Android los considere débiles. En la 0.6.0-beta.1 y las anteriores, el bloqueo se apaga sin pedir nada, y en Android 9 y 10 no se puede encender.

#### Lo que no es un ataque, y hay que saber

- **Un pago firmado no se puede anular.** Vale hasta que acaba su plazo para cobrar. Un comercio puede decir que no le salió, pedir otro y cobrar los dos. Desde la versión que sigue a la 0.6.0-beta.1, «Pagar sin señal» avisa si el comercio ya tiene uno sin cobrar. No lo impide: puede ser otra compra. Terminar de firmar uno que se quedó a medias, desde «Mis sobres», no avisa.
- **Con señal tampoco hay dinero hasta ver «Cobrado».** Ahí el recibo no hace falta, y la app no avisa de que no sabe de qué nivel es el teléfono de quien paga.
- **Pagar sin señal no es privado.** El sobre no lleva el nombre ni la cuenta de quien paga ([`con passkey, el QR y lo que se envia llevan pocket_id y no la cuenta ni el nombre`](../android/app/src/test/java/com/raiz/app/privacy/EnvelopePrivacyTest.kt)), pero lleva el identificador de su bolsillo, y con él cualquiera encuentra en la red quién lo abrió.
- **Quien emite el USDC de prueba podría congelar o retirar saldos,** también el de `pocket`. RAÍZ no es quien lo emite.
- **El dinero que se mande al contrato sin abrir un bolsillo se queda ahí.** No es de ninguno, y ninguna función lo devuelve. La app no lo hace.

Otros casos están en la [especificación](protocol/pocket-envelope-v1.md#10-lo-que-no-garantiza).

### Los contratos

Los tests están en este repositorio, en `contracts/`. Corren en cada pull request, con [`contracts.yml`](../.github/workflows/contracts.yml), en el entorno de pruebas de Soroban y con un Blend simulado.

#### Pagos

| Id | Qué se afirma | Test |
|---|---|---|
| CT-PAY-01 | Con el aporte apagado, el comercio recibe el precio y no se mueve nada más | [`ct_pay_01_with_the_contribution_off_only_the_price_moves`](../contracts/pool/src/test.rs) |
| CT-PAY-02 | Con el aporte encendido, el comercio recibe el precio entero y el fondo recibe además el 2 %, redondeado hacia abajo | [`ct_pay_02_with_the_contribution_on_two_percent_goes_to_the_fund`](../contracts/pool/src/test.rs) |
| CT-PAY-03 | Con un precio de 1 a 49 stroops, el aporte se queda en cero y el pago vale igual | [`ct_pay_03_below_fifty_stroops_the_contribution_rounds_to_zero`](../contracts/pool/src/test.rs) |
| CT-PAY-04 | Lo que sale de quien paga es lo que reciben el comercio y el fondo, y ninguna otra cuenta cambia de saldo. La excepción es que pague o cobre el emisor del activo | [`ct_pay_04_generated_prices_conserve_every_balance`](../contracts/pool/src/test.rs), [`ct_pay_04_conservation_holds_at_the_edges_of_i128`](../contracts/pool/src/test.rs), [`adv_pay04_with_the_issuer_as_payer_or_merchant_the_sum_is_not_zero`](../contracts/pool/src/test/adv.rs) |
| CT-PAY-05 | La firma de quien paga cubre el comercio, el precio y si hay aporte. No cubre a qué territorio va | [`ct_pay_05_the_payer_signs_the_merchant_the_price_and_the_flag`](../contracts/pool/src/test.rs), [`adv_pay05_the_signature_does_not_fix_which_fund_gets_the_contribution`](../contracts/pool/src/test/adv.rs) |
| CT-PAY-06 | Esa firma autoriza dos transferencias exactas y ninguna más: el precio al comercio y el aporte al Pool | [`ct_pay_06_the_signature_covers_the_price_to_the_merchant_and_the_contribution_to_the_pool`](../contracts/pool/src/test.rs) |
| CT-PAY-07 | Una cuenta que es un contrato, como una wallet passkey, paga igual que las demás | [`ct_pay_07_a_contract_account_pays_like_any_payer`](../contracts/pool/src/test.rs) |
| CT-PAY-08 | Se rechazan un precio que no sea mayor que cero, un comercio dado de baja y un territorio que no existe | [`ct_pay_08_rejects_a_bad_price_a_removed_merchant_and_a_missing_territory`](../contracts/pool/src/test.rs) |
| CT-PAY-09 | RAÍZ no cobra comisión | [`ct_pay_09_there_is_no_fee`](../contracts/pool/src/test.rs) |
| — | Una firma paga una sola vez, aunque se reenvíe | [`adv_pay05_a_signature_pays_once_even_resent_or_inside_one_transaction`](../contracts/pool/src/test/adv.rs) |
| — | Nadie puede hacer que paguen el Pool, Rewards o el adaptador. `pocket` sí paga, pero solo lo que dice un sobre firmado: TM-PKT-05 y 11 | [`adv_pay04_no_raiz_contract_can_be_the_payer`](../contracts/pool/src/test/adv.rs) |

#### Eventos y lo que se guarda de un pago

| Id | Qué se afirma | Test |
|---|---|---|
| CT-EVT-01 | El evento de un pago lleva el territorio, el comercio, el activo, el precio, el aporte y si estaba encendido. Nada más | [`ct_evt_01_payment_v2_has_the_topics_and_data_of_section_4`](../contracts/pool/src/test.rs) |
| CT-EVT-02 | En un pago, ningún evento de RAÍZ nombra a quien paga. Los del contrato del activo, sí | [`ct_evt_02_no_raiz_event_of_a_payment_names_the_payer_but_the_token_ones_do`](../contracts/pool/src/test.rs) |
| CT-EVT-03 a 07 y 10 a 18 | Cada uno de los demás eventos lleva exactamente los datos que dice la [referencia](contracts/reference.md) | Pool: [`ct_evt_0*`](../contracts/pool/src/test.rs). Rewards: [`ct_evt_10_*`](../contracts/rewards/src/test.rs). Adaptador: [`ct_evt_11_*`](../contracts/yield_adapter/src/test.rs). Treasury: [`ct_evt_12_*`](../contracts/treasury/src/test.rs). Governance: [`ct_evt_1*`](../contracts/governance/src/test.rs) |
| CT-REM-01 | El Pool no guarda quién pagó | [`ct_rem_01_the_pool_keeps_no_record_of_who_paid`](../contracts/pool/src/test.rs) |

No hay CT-EVT-08 ni 09. Los otros dos eventos, `operator_set` y `upgraded`, se comprueban en CT-ROLE-03 y en CT-UPG-01 a 05.

#### Comercios y territorios

| Id | Qué se afirma | Test |
|---|---|---|
| CT-MER-01 | No se registra un comercio sin consentimiento, con coordenadas imposibles o con un nombre de una letra o de más de 40 | [`ct_mer_01_rejects_zero_consent_bad_coordinates_and_bad_names`](../contracts/pool/src/test.rs) |
| CT-MER-02 | Registrar dos veces el mismo comercio o el mismo territorio da error y no cambia nada | [`ct_mer_02_registering_twice_is_an_error_and_changes_nothing`](../contracts/pool/src/test.rs) |
| CT-MER-03 | A un comercio lo dan de baja él mismo o el operador, y desde entonces no se le puede pagar | [`ct_mer_03_the_merchant_or_the_operator_deregister_and_then_it_cannot_be_paid`](../contracts/pool/src/test.rs) |
| CT-MER-04 | La lista de comercios se recorre por páginas, sin saltarse ninguno ni repetirlo | [`ct_mer_04_list_merchants_pages_without_gaps_or_repeats`](../contracts/pool/src/test.rs) |
| CT-TER-01 | El nombre de un territorio tiene de 2 a 40 caracteres | [`ct_ter_01_a_territory_name_has_two_to_forty_characters`](../contracts/pool/src/test.rs) |

#### Credenciales y votos

| Id | Qué se afirma | Test |
|---|---|---|
| CT-CRED-01 | Solo revoca una credencial quien puede emitirla en ese territorio: su admin propio si lo tiene y, si no, el operador | [`ct_cred_01_*`](../contracts/governance/src/test.rs) |
| CT-CRED-02 | Al revocar, la credencial desaparece y el censo baja en uno | [`ct_cred_02_after_revoking_there_is_no_credential_and_the_census_drops_by_one`](../contracts/governance/src/test.rs) |
| CT-CRED-03 | Después de revocarla, se puede emitir otra a la misma dirección o a una nueva | [`ct_cred_03_recovering_is_issuing_again_to_the_same_address_or_to_another`](../contracts/governance/src/test.rs) |
| CT-CRED-04 | Revocar no borra los votos ya dados | [`ct_cred_04_votes_cast_by_a_revoked_credential_still_count`](../contracts/governance/src/test.rs) |
| CT-CRED-05 | Emitir o revocar después de crear una propuesta no cambia el censo con el que se cuenta | [`ct_cred_05_*`](../contracts/governance/src/test.rs) |
| CT-CRED-06 | Una credencial emitida después de una propuesta no vota en ella | [`ct_cred_06_*`](../contracts/governance/src/test.rs) |
| CT-CRED-07 | Revocar y volver a emitir no da un segundo voto | [`ct_cred_07_*`](../contracts/governance/src/test.rs) |
| CT-CRED-08 | Revocar a quien no tiene credencial da error y no toca el censo | [`ct_cred_08_revoking_a_non_resident_is_an_error_and_keeps_the_census`](../contracts/governance/src/test.rs) |
| — | Una dirección vota una sola vez en cada propuesta, y sin credencial no vota | [`test_no_double_vote`](../contracts/governance/src/test.rs), [`test_vote_rejects_non_resident`](../contracts/governance/src/test.rs) |
| — | Una propuesta pasa si vota al menos el 30 % del censo y hay más votos a favor que en contra | [`test_tally_*`](../contracts/governance/src/test.rs) |

CT-CRED-06 y 07 valen desde el ledger siguiente al de la propuesta. En ese mismo ledger no, y lo fijan tres tests: [`limit_creation_ledger_*`](../contracts/governance/src/test.rs).

#### El fondo y los roles

| Id | Qué se afirma | Test |
|---|---|---|
| — | Solo el Treasury saca dinero del fondo. La firma del admin o la del operador no bastan | [`ct_role_01_only_the_treasury_withdraws`](../contracts/pool/src/test.rs), [`ct_role_02_nobody_takes_the_place_of_the_treasury`](../contracts/treasury/src/test.rs) |
| — | El Treasury solo paga una propuesta aprobada, y una sola vez | [`test_execute_rejects_unpassed_proposal`](../contracts/treasury/src/test.rs), [`test_double_execute_fails`](../contracts/treasury/src/test.rs) |
| — | Una propuesta que pide más de lo que tiene su territorio no se paga, y nada cambia | [`ct_err_02_an_error_from_the_pool_arrives_with_the_number_of_the_pool`](../contracts/treasury/src/test.rs) |
| — | Lo que un territorio tiene invertido no se puede sacar a nombre de otro | [`test_withdraw_rejects_cross_territory_raid`](../contracts/yield_adapter/src/test.rs), [`test_redeem_from_vault_rejects_cross_territory_raid_through_pool`](../contracts/pool/src/test.rs) |
| CT-ROLE-01 a 09 | Cada función solo la puede llamar quien le toca, y nombrar a otra persona no presta su rol. Qué test cubre cada función: [contracts/roles.md](contracts/roles.md#función-por-función) | `ct_role_*`, en [Pool](../contracts/pool/src/test.rs), [Governance](../contracts/governance/src/test.rs), [Treasury](../contracts/treasury/src/test.rs), [Rewards](../contracts/rewards/src/test.rs), [adaptador](../contracts/yield_adapter/src/test.rs) y [la biblioteca común](../contracts/raiz-common/src/test.rs) |

#### Despliegue, actualización y alquiler

| Id | Qué se afirma | Test |
|---|---|---|
| CT-CTOR-01 a 04 | El admin y las direcciones de los demás contratos se fijan al desplegar, y no se puede volver a hacer. El operador no puede ser el admin | `ct_ctor_*`, en los tests de cada contrato, y [`adv_ctor_the_constructor_cannot_be_called_after_deploy`](../contracts/pool/src/test/adv.rs) |
| CT-UPG-01 a 05 | Solo el admin cambia el código de un contrato: ni el operador, ni otra cuenta, ni una llamada sin firma. Lo que el contrato guarda sigue igual | [`ct_upg_01_pool`](../contracts/upgrade/tests/upgrade/main.rs), [`ct_upg_02_governance`](../contracts/upgrade/tests/upgrade/main.rs), [`ct_upg_03_treasury`](../contracts/upgrade/tests/upgrade/main.rs), [`ct_upg_04_rewards`](../contracts/upgrade/tests/upgrade/main.rs), [`ct_upg_05_yield_adapter`](../contracts/upgrade/tests/upgrade/main.rs) |
| CT-UPG-06 | Con los cinco actualizados, los roles y las direcciones son los mismos y los contratos siguen funcionando juntos | [`ct_upg_06_after_upgrading_the_five_references_and_roles_stay`](../contracts/upgrade/tests/upgrade/main.rs) |
| — | Un código que nadie subió a la red no cambia nada | [`ct_upg_a_wasm_that_was_never_uploaded_changes_nothing`](../contracts/upgrade/tests/upgrade/main.rs) |
| CT-TTL | Cada clase de dato se mantiene viva, o no, como dice la [tabla de claves](contracts/keys.md#clases-de-clave) | [`ct_ttl_pool_*`](../contracts/pool/src/test/ttl.rs), [`ct_ttl_governance_*`](../contracts/governance/src/test/ttl.rs), [`ct_ttl_treasury_*`](../contracts/treasury/src/test/ttl.rs), [`ct_ttl_rewards_*`](../contracts/rewards/src/test/ttl.rs), [`ct_ttl_yield_adapter_*`](../contracts/yield_adapter/src/test/ttl.rs) |
| CT-TTL-OP | Una llamada del admin o del operador alarga la vida de un contrato un paso como mucho, unos 7 días | [`ct_ttl_op_pool_*`](../contracts/pool/src/test/ttl.rs), [`ct_ttl_op_governance_*`](../contracts/governance/src/test/ttl.rs), [`ct_ttl_op_rewards_*`](../contracts/rewards/src/test/ttl.rs), [`ct_ttl_op_yield_adapter_*`](../contracts/yield_adapter/src/test/ttl.rs) |
| CT-TTL-USER | A quien paga o vota no le toca ese alquiler mientras al contrato le queden más de 29 días. Con 29 o menos, paga un día | [`ct_ttl_user_pool_*`](../contracts/pool/src/test/ttl.rs), [`ct_ttl_user_governance_*`](../contracts/governance/src/test/ttl.rs), [`ct_ttl_user_rewards_*`](../contracts/rewards/src/test/ttl.rs), [`ct_ttl_user_treasury_*`](../contracts/treasury/src/test/ttl.rs) |

#### Datos y errores

| Id | Qué se afirma | Test |
|---|---|---|
| CT-TYP-01 | Los datos viajan con los campos que dice la [referencia](contracts/reference.md), ni uno más | [`ct_typ_01_the_types_travel_with_exactly_the_fields_of_section_4`](../contracts/pool/src/test.rs) |
| CT-ERR-01 | Los errores de cada contrato tienen su propia serie de números | `ct_err_01_*`, en los tests de cada contrato |
| CT-ERR-02 | Un error del Pool llega con su número aunque pase por el Treasury | [`ct_err_02_an_error_from_the_pool_arrives_with_the_number_of_the_pool`](../contracts/treasury/src/test.rs) |
| CT-ADDR-01 y 02 | Donde tiene que ir un contrato no se acepta una cuenta | [`ct_addr_*`](../contracts/raiz-common/src/test.rs) |
| — | Los ejemplos con los que se prueban la app y el relayer son los que producen los contratos | [`payment_v2_json`](../contracts/vectors/tests/vectors/main.rs), [`events_json`](../contracts/vectors/tests/vectors/main.rs), [`errors_json`](../contracts/vectors/tests/vectors/main.rs) |

#### El bolsillo del pago sin señal

Son los del contrato [`pocket`](contracts/reference.md). Del 01 al 19, los identificadores son los del plan del SOW 3; los demás se añadieron después. Van en el comentario de cada test. Qué ataque para cada uno está en [amenaza por amenaza](#el-pago-sin-señal-amenaza-por-amenaza).

| Id | Qué se afirma | Test |
|---|---|---|
| TM-PKT-01 | El dinero cuadra en cada paso de 32 secuencias al azar de abrir, cobrar, recuperar y esperar, y al final se puede devolver todo | [`conservation_over_random_sequences`](../contracts/pocket/src/test/conservation.rs) |
| TM-PKT-02 | Cada llave paga una sola vez | [`key_redeems_once`](../contracts/pocket/src/test/redeem.rs) |
| TM-PKT-03 | De dos sobres de la misma llave cobra el primero que llega, y el contrato dice cuál fue | [`two_merchants_one_paid_status_shows_winner`](../contracts/pocket/src/test/attacks.rs) |
| TM-PKT-04 | Un sobre no vale en otro bolsillo, en otro contrato ni en otra red | [`replay_other_pocket`](../contracts/pocket/src/test/attacks.rs), [`replay_other_contract`](../contracts/pocket/src/test/attacks.rs), [`replay_other_network`](../contracts/pocket/src/test/attacks.rs) |
| TM-PKT-05 | Un sobre al que se le cambia el comercio, el monto, el aporte o el número de llave no se paga | [`tampered_merchant`](../contracts/pocket/src/test/attacks.rs), [`tampered_amount`](../contracts/pocket/src/test/attacks.rs), [`tampered_flag`](../contracts/pocket/src/test/attacks.rs), [`tampered_key_index`](../contracts/pocket/src/test/attacks.rs) |
| TM-PKT-06 | No se paga por encima del tope | [`amount_over_cap_rejected`](../contracts/pocket/src/test/redeem.rs) |
| TM-PKT-07 | Se cobra hasta el último ledger del plazo, y se recupera desde el siguiente | [`redeem_at_redeem_until`](../contracts/pocket/src/test/redeem.rs), [`redeem_after_redeem_until`](../contracts/pocket/src/test/redeem.rs), [`refund_at_redeem_until`](../contracts/pocket/src/test/refund.rs), [`refund_after_redeem_until`](../contracts/pocket/src/test/refund.rs) |
| TM-PKT-08 | Un sobre que llega tarde pero dentro del plazo para cobrar se paga. Después, no | [`delayed_inside_window_paid`](../contracts/pocket/src/test/attacks.rs), [`delayed_after_window_rejected`](../contracts/pocket/src/test/attacks.rs) |
| TM-PKT-09 | Vaciar la cuenta después de separar el dinero no deja al comercio sin cobrar | [`payer_drained_after_open_pocket_still_pays`](../contracts/pocket/src/test/attacks.rs) |
| TM-PKT-10 | Si el comercio no está registrado, el cobro falla y la llave no se gasta | [`unverified_merchant_reverts_key_unused`](../contracts/pocket/src/test/redeem.rs) |
| TM-PKT-11 | El cobro pasa por el Pool de verdad, con `pocket` como pagador y sin más firma que la del sobre | [`pool_v2_payment_with_contract_payer_real_auth`](../contracts/pocket/src/test/redeem.rs) |
| TM-PKT-12 | Un identificador de bolsillo no se usa dos veces, tampoco después del reembolso | [`reuse_id_while_open`](../contracts/pocket/src/test/open.rs), [`reuse_id_after_refund`](../contracts/pocket/src/test/refund.rs) |
| TM-PKT-13 | Los montos y topes de cero, negativos o que se desbordan se rechazan | [`zero_negative_overflow_amounts_and_caps`](../contracts/pocket/src/test/attacks.rs) |
| TM-PKT-14 | Una firma mal hecha, o la otra forma de una buena, no cobra nada | [`malformed_signature`](../contracts/pocket/src/test/attacks.rs), [`high_s_signature`](../contracts/pocket/src/test/attacks.rs) |
| TM-PKT-15 | El contrato sigue diciendo qué sobre pagó cada llave, sin mirar el historial de la red | [`status_reports_paid_digest_without_history`](../contracts/pocket/src/test/redeem.rs) |
| TM-PKT-16 | El aporte es el mismo que calcula el Pool, también cuando hay que redondear | [`contribution_vectors_v2`](../contracts/pocket/src/test/vectors.rs) |
| TM-PKT-17 | Los puntos del aporte van al contrato `pocket`, y no a la persona. Es un límite, no una defensa | [`points_accrue_to_pocket_contract`](../contracts/pocket/src/test/vectors.rs) |
| TM-PKT-18 | Lo que guarda vive hasta unos 30 días después del plazo para cobrar. Si la red no lo permite, el bolsillo no se abre | [`ttl_per_key_class_pocket`](../contracts/pocket/src/test/ttl.rs), [`ttl_per_key_class_key`](../contracts/pocket/src/test/ttl.rs), [`ttl_per_key_class_instance_and_wasm`](../contracts/pocket/src/test/ttl.rs), [`open_fails_beyond_max_ttl`](../contracts/pocket/src/test/open.rs) |
| TM-PKT-19 | Arma los mismos mensajes que la app y las herramientas, byte a byte | [`envelope_fixture_v1_matches`](../contracts/pocket/src/test/vectors.rs) |
| TM-PKT-253 | Solo el admin cambia el código, y los bolsillos abiertos siguen igual | [`only_the_admin_upgrades_pocket_and_open_pockets_stay`](../contracts/upgrade/tests/upgrade/pocket.rs) |
| TM-PKT-254 y 255 | Con un Pool que cobre otro porcentaje no se paga ningún sobre con aporte. Con uno que pida otra firma, ninguno | [`with_another_percentage_only_the_envelopes_without_contribution_are_paid`](../contracts/pocket/src/test/bad_pool.rs), [`a_pool_that_asks_for_a_signature_is_not_paid`](../contracts/pocket/src/test/bad_pool.rs) |
| TM-PKT-256 | El constructor no se puede volver a llamar | [`the_constructor_cannot_be_called_after_deploy`](../contracts/pocket/src/test/open.rs) |
| — | Solo se separa dinero con la firma de su dueño sobre esos datos | [`open_needs_the_payers_signature_over_these_arguments`](../contracts/pocket/src/test/open.rs) |
| — | Cada bolsillo se recupera una sola vez, y siempre lo recibe quien lo abrió | [`a_pocket_is_refunded_once`](../contracts/pocket/src/test/refund.rs), [`each_refund_goes_to_its_own_payer`](../contracts/pocket/src/test/refund.rs) |

### La app

Los tests están en este repositorio, en `android/app/src/test/`. Corren en cada pull request que toca la app, con [`android.yml`](../.github/workflows/android.yml), y ninguno usa un teléfono ni la red.

#### Lo que sale del teléfono

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| Ni el relayer ni los contratos reciben la posición de un comercio con más precisión que la milésima de grado | [`tocandoElMapaNadaSaleNiQuedaConMasDeTresDecimales`](../android/app/src/test/java/com/raiz/app/privacy/CoordinatePrecisionTest.kt), [`buscandoUnaDireccionNadaSaleNiQuedaConMasDeTresDecimales`](../android/app/src/test/java/com/raiz/app/privacy/CoordinatePrecisionTest.kt) | Lo que recibe Mapbox |
| Si el comercio no da un nombre, la petición no lleva ese campo | [`conElCampoVacioElCuerpoNoLlevaNombre`](../android/app/src/test/java/com/raiz/app/privacy/EmptyNameTest.kt) | — |
| Ningún evento de RAÍZ nombra a quien paga | [`losEventosDeRaizNoLlevanAlPagador`](../android/app/src/test/java/com/raiz/app/privacy/PayerInEventsTest.kt) | La transacción y los eventos del activo, que sí lo nombran. Tampoco los contratos desplegados: usa sus eventos de ejemplo |
| Al relayer solo van los datos de cada ruta, y al RPC, la llamada. La app no lee identificadores del teléfono | [`alRelayerSoloVanLasCabecerasYLosCamposDeCadaRuta`](../android/app/src/test/java/com/raiz/app/privacy/DeviceIdentifiersTest.kt), [`alRpcSoloVaLaLlamadaDeLaApp`](../android/app/src/test/java/com/raiz/app/privacy/DeviceIdentifiersTest.kt), [`elCodigoNoLeeIdentificadoresDelAparato`](../android/app/src/test/java/com/raiz/app/privacy/DeviceIdentifiersTest.kt) | La IP, las peticiones a Horizon y al anchor, y lo que mandan las bibliotecas de terceros |
| El log de la app no lleva direcciones enteras. De un fallo con passkey quedan el motivo y poco más: ni quién paga, ni su bolsillo | [`ningunaLineaDelRegistroEscribeUnaDireccionEntera`](../android/app/src/test/java/com/raiz/app/privacy/LogAddressesTest.kt), [`losFallosDelKitNoSeEscribenTalCual`](../android/app/src/test/java/com/raiz/app/privacy/LogAddressesTest.kt), [`whatTheKitSaysReachesTheLogWithoutWhoPaysNorTheirPocket`](../android/app/src/test/java/com/raiz/app/data/stellar/KitOutcomesTest.kt) | Una dirección dentro del mensaje de otro error |
| El QR de un pago sin señal, y lo que la app le manda al relayer, llevan el identificador del bolsillo y no la cuenta de quien paga. Tampoco un nombre: la app no pide el de quien paga, y el del comercio se queda en el teléfono | [`con passkey, el QR y lo que se envia llevan pocket_id y no la cuenta ni el nombre`](../android/app/src/test/java/com/raiz/app/privacy/EnvelopePrivacyTest.kt), [`con frase semilla, el QR y lo que se envia llevan pocket_id y no la cuenta ni el nombre`](../android/app/src/test/java/com/raiz/app/privacy/EnvelopePrivacyTest.kt) | Con ese identificador, cualquiera busca en la red quién abrió el bolsillo. A la red, la app le pregunta aparte si la cuenta abierta es de un comercio. Tampoco mira los certificados de un teléfono de verdad |
| La app pide los permisos y tiene los servicios que se declaran, desde fuera solo se abre su pantalla principal, y sus datos no se copian a otro teléfono | [`los permisos y servicios son estos y ninguno mas`](../android/app/src/test/java/com/raiz/app/privacy/ManifestTest.kt), [`desde fuera solo se abre la pantalla principal`](../android/app/src/test/java/com/raiz/app/privacy/ManifestTest.kt), [`sus datos no se copian a otro telefono y solo cree a las autoridades de Android`](../android/app/src/test/java/com/raiz/app/privacy/ManifestTest.kt) | El manifiesto del APK del Release: el test mira el de desarrollo |
| La app no busca en la red los pagos a comercios de una persona | [`noPathOfTheWalletProfileOrCobrosAsksForEventsFilteredByThePayer`](../android/app/src/test/java/com/raiz/app/privacy/PayerHistoryQueriesTest.kt) | A Horizon sí le pide los demás pagos de la cuenta. En el pago sin señal, lee quién abrió un bolsillo para saber si es suyo, y pide los cobros de un bolsillo en un solo comercio |
| No se envía nada sin aceptar el consentimiento, y se envía el hash del texto que se enseñó | [`sinAceptarElConsentimientoNoSeAvanzaNiSeEnviaNada`](../android/app/src/test/java/com/raiz/app/ui/become_merchant/BecomeMerchantViewModelTest.kt), [`elHashQueMandaLaAppEsElDelManifiesto`](../android/app/src/test/java/com/raiz/app/data/consent/MerchantConsentTest.kt), [`unTextoQueNoCasaConElManifiestoNoSeMuestra`](../android/app/src/test/java/com/raiz/app/data/consent/MerchantConsentTest.kt) | Quién lo acepta. Y no protege de una petición hecha sin la app |
| El código de invitación no queda en el log ni en lo que la pantalla guarda | [`el codigo no llega al registro, ni al estado guardado, ni al texto del estado`](../android/app/src/test/java/com/raiz/app/ui/invite/RedeemInviteViewModelTest.kt), [`redeemInviteNoEscribeElCodigoEnElRegistro`](../android/app/src/test/java/com/raiz/app/data/relayer/RelayerClientTest.kt) | — |

#### Lo que se firma

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| En el pago con señal, el aporte que se ve es el que calcula el contrato, el que se firma y el que dice el recibo. Se prueba encendido, apagado y redondeado a cero, con los dos tipos de wallet | [`accountWalletContribution*`](../android/app/src/test/java/com/raiz/app/ui/pay/ContributionBindingTest.kt), [`passkeyWalletContribution*`](../android/app/src/test/java/com/raiz/app/ui/pay/ContributionBindingTest.kt), [`aContributionComputedInTheAppIsCaught`](../android/app/src/test/java/com/raiz/app/ui/pay/ContributionBindingTest.kt) | Un pago en la red: usa los ejemplos que producen los contratos |
| Si el contrato cambia lo que cobra entre que la app enseña el total y la persona paga, no se firma nada: hay que ver el total nuevo. Vale para los dos tipos de wallet | [`ifTheNetworkAsksForAnythingElseNothingIsSigned`](../android/app/src/test/java/com/raiz/app/data/chain/SorobanContractInvokerTest.kt), [`si la red pide otra cosa no se pide la passkey, y no sale nada`](../android/app/src/test/java/com/raiz/app/data/stellar/KitSmartAccountCallerTest.kt), [`lo mismo dos veces no sale`](../android/app/src/test/java/com/raiz/app/data/stellar/KitSmartAccountCallerTest.kt), [`si la red no pide la firma de la wallet, el pago no se da por hecho`](../android/app/src/test/java/com/raiz/app/data/stellar/KitSmartAccountCallerTest.kt), [`ifTheTotalChangedNothingIsPaidAndTheNewOneHasToBeSeenFirst`](../android/app/src/test/java/com/raiz/app/ui/pay/PayViewModelTest.kt) | Las demás operaciones de una wallet passkey, salvo separar dinero, que se compara igual |
| Cobrar un pago sin señal y recuperar el dinero separado los puede mandar cualquiera. Si la red pide que lo autorice quien los manda, la app no firma | [`whatAnyoneCanSendIsNotSignedIfTheNetworkAsksForThePermissionOfTheSender`](../android/app/src/test/java/com/raiz/app/data/chain/SorobanContractInvokerTest.kt), [`lo que puede mandar cualquiera sale sin la passkey, y si la piden no sale`](../android/app/src/test/java/com/raiz/app/data/stellar/KitSmartAccountCallerTest.kt), [`para cobrar y para recuperar el dinero no se autoriza nada, ni con semilla ni con passkey`](../android/app/src/test/java/com/raiz/app/data/chain/PocketClientTest.kt) | — |
| Con el bloqueo de la app encendido, ni un pago ni el dinero que se separa salen hasta que la persona se identifica | [`con el bloqueo encendido, el pago no sale hasta que la persona se identifica`](../android/app/src/test/java/com/raiz/app/ui/pay/PayUnlockTest.kt), [`con el bloqueo encendido, un pago no se firma hasta que la persona se identifica`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketUnlockTest.kt), [`con el bloqueo encendido, tampoco se separa dinero sin identificarse`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketUnlockTest.kt), [`si no hay donde pedir la huella, no se firma`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketUnlockTest.kt) | El aviso de Android que pide la huella, el rostro o el PIN. |
| La app solo calcula el aporte para enseñarlo en un pago sin señal, y su cuenta da lo que cobró el contrato, también cuando hay que redondear | [`el aporte es el de los vectores del contrato`](../android/app/src/test/java/com/raiz/app/data/pocket/ContributionTest.kt), [`solo calcula el aporte el pago sin señal`](../android/app/src/test/java/com/raiz/app/data/pocket/ContributionTest.kt) | Que el admin cambie el porcentaje mientras el teléfono está sin señal. Tampoco una cuenta escrita a mano en otra pantalla |
| Una wallet passkey no usa nunca la clave de la frase semilla | [`una wallet passkey es su smart account y nunca pide la clave de la frase semilla`](../android/app/src/test/java/com/raiz/app/data/wallet/DeviceSignerWalletTest.kt), [`una wallet passkey sin su kit o con el de otra cuenta no escribe nada`](../android/app/src/test/java/com/raiz/app/data/wallet/DeviceSignerWalletTest.kt), [`aPasskeyWalletWithoutTheKitOfItsAccountUsesNoKey`](../android/app/src/test/java/com/raiz/app/ui/pay/PayViewModelTest.kt) | Qué autorizaciones firma la passkey |
| Sin un despliegue de v2 en la app, ninguna operación llega a la red | [`withoutADeploymentNothingReachesTheNetwork`](../android/app/src/test/java/com/raiz/app/data/chain/SorobanContractInvokerTest.kt) | — |

#### El pago sin señal

Qué ataque para cada fila, y qué queda, está en [amenaza por amenaza](#el-pago-sin-señal-amenaza-por-amenaza).

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| Lo que el disco no confirma no se da por guardado, y lo que no se entiende no se borra ni se pisa | [`si el disco falla no dice que guardo`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketStoreTest.kt), [`lo que el disco no confirmo no aparece despues`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketStoreTest.kt), [`lo que no se entiende no se da por vacio, ni se pisa`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketStoreTest.kt) | Que se desinstale la app con algo por cobrar |
| Un teléfono no acepta dos pagos de la misma llave, aunque cambie de wallet o se reinicie. Tampoco el que la red ya le dio por cobrado, si era para la wallet abierta | [`una llave ya vista no se acepta otra vez, ni con otra wallet ni tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketStoreTest.kt), [`la misma llave no se acepta dos veces`](../android/app/src/test/java/com/raiz/app/data/pocket/OfflineReaderPhoneTest.kt), [`lo que la red dio por cobrado no vuelve a valer sin señal, ni tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt) | Otro teléfono: sin señal no se pueden avisar |
| Una llave firma un solo pago. Se guarda qué se va a firmar antes de firmarlo, y se firma lo guardado | [`una llave no firma dos pagos distintos`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`se firma lo que hay guardado, y solo si es lo que traia la pantalla`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`P-256, solo para firmar, un uso, el reto del bolsillo y sin StrongBox`](../android/app/src/test/java/com/raiz/app/data/pocket/KeySpecTest.kt) | Que el teléfono cumpla. [`aSecondSignatureWithTheSameKeyFails`](../android/app/src/androidTest/java/com/raiz/app/data/pocket/SecondSignatureTest.kt) lo prueba a mano, y hasta ahora solo en dos aparatos, los dos de nivel B |
| Si la app se cierra entre firmar y guardar, el pago se da por perdido, y no se firma otro en su lugar | [`si la app se cierra entre firmar y guardar, el pago se da por perdido`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`abrir la app no firma nada, y un pago sin terminar aparta su llave`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`un pago a medias cuya llave ya no esta se ve tambien sin señal`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketSyncTest.kt) | — |
| En un teléfono que no puede tener llaves así no se separa dinero | [`sin Android 12 o con un almacen de llaves viejo no se ofrece`](../android/app/src/test/java/com/raiz/app/data/pocket/KeyPrecheckTest.kt), [`una llave de software o sin limite de usos no vale`](../android/app/src/test/java/com/raiz/app/data/pocket/KeyPrecheckTest.kt), [`si despues no serviria para pagar, no se separa nada`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt) | Un teléfono que mienta. Quien lo comprueba es el operador, con la atestación |
| Las llaves se borran cuando ya no pueden pagar nada, con el ledger de la red y nunca con una estimación | [`sin saber si se abrio no se borra ninguna llave, hasta que pasa el ultimo plazo`](../android/app/src/test/java/com/raiz/app/data/pocket/KeyCleanupTest.kt), [`con el ledger que da la red se borran las llaves que ya no sirven, y sin el no`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketSyncTest.kt) | — |
| Sin señal, si no se puede calcular por qué ledger va la red no se acepta nada. La cuenta va por delante a propósito | [`sin estimacion no se acepta`](../android/app/src/test/java/com/raiz/app/data/pocket/OfflineReaderPhoneTest.kt), [`redondea hacia arriba y suma doce`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt), [`tras un reinicio no hay estimacion, aunque el reloj ya vaya por delante`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt) | Un servidor de la red que vaya más de un minuto atrasado: entonces la cuenta sale corta |
| Un pago está cobrado cuando lo dicen el contrato y la transacción, y no cuando lo dice el relayer | [`sin el pago en el contrato no hay cobro, aunque la transaccion exista`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeTrackerTest.kt), [`el relayer dice pagado y la red no, y no es cobrado`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt), [`el hash de otra transaccion no es el del cobro`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt) | Que mienta el servidor de la red |
| Si la app se cierra a mitad de un cobro, no lo repite: antes de enviar lee el bolsillo | [`si la app muere entre enviar y anotar, no cobra dos veces`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt), [`antes de cambiar de camino se lee el bolsillo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt) | — |
| El cobro con la app cerrada espera a que haya señal y sigue pedido tras reiniciar | [`espera a que haya señal, y sigue pedido tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/SettleSchedulerTest.kt) | Que el teléfono lo haga a tiempo: eso se ve en uno de verdad |
| Se separa una sola vez lo que se enseñó, y solo si después va a servir para pagar | [`si despues no serviria para pagar, no se separa nada`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt), [`antes de mandarlo ya esta guardado, y solo se firma lo que se enseño`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt), [`una apertura sin respuesta se repite con los mismos datos, y se separa una vez`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt) | Que el relayer dé por buenas las llaves de ese teléfono: se sabe después de separar |
| Una apertura o un reembolso sin respuesta no se dan por hechos ni por perdidos hasta que lo diga la red | [`una apertura dudosa se da por hecha o se olvida segun lo que diga la red`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketKeeperTest.kt), [`si entro y no se pudo anotar, el bolsillo no se olvida`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt), [`un reembolso sin respuesta no se da por hecho, y lo dice la red despues`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketKeeperTest.kt) | Que mienta el servidor de la red |
| Sin señal se firman el comercio, el monto y la elección que enseña la pantalla, y no hay QR si el sobre firmado no está en el disco | [`el comercio, el monto y el interruptor que se firman son los de la pantalla`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt), [`sin aporte, el sobre firma 00`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt), [`el QR solo aparece con el sobre en disco`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt) | Una app modificada |
| Un pago con aporte no se firma si la app sabe que los contratos ya cobran otro | [`si el aporte cambia despues de apartar la llave, no se firma con el`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`si el aporte cambia, no se firma con aporte hasta que vuelva a ser el de antes`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketKeeperTest.kt) | Que el cambio sea posterior a la última vez que hubo señal |
| La app no promete dinero de más: lo prometido a un comercio no se cuenta como suyo hasta que lo diga la red, y el reembolso no se ofrece antes de tiempo | [`que pase el plazo no devuelve lo prometido, hasta que lo diga la red`](../android/app/src/test/java/com/raiz/app/data/pocket/OfflineMoneyTest.kt), [`recuperar se ofrece con el reloj que va por detras`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketTimesTest.kt) | Que la red vaya más despacio que un ledger cada 5 segundos. Entonces se ofrece antes, y el contrato dice que no |
| Cuando ya no se puede cobrar un pago, la app deja de enseñar su QR | [`cuando ya no lo puede cobrar nadie, el QR deja de enseñarse`](../android/app/src/test/java/com/raiz/app/ui/pocket/EnvelopeViewModelTest.kt) | Una foto del QR hecha antes. El contrato no la paga otra vez, pero la acepta un comercio sin señal que no lo haya visto, mientras no acabe el plazo para pagar |
| Si un pago con señal pudo salir, no se ofrece pagar otra vez sin señal | [`tras un pago pendiente no se ofrece pagar sin señal`](../android/app/src/test/java/com/raiz/app/ui/pay/PayOfflineOfferTest.kt), [`tras confirmar, un fallo de red no lo ofrece`](../android/app/src/test/java/com/raiz/app/ui/pay/PayOfflineOfferTest.kt) | Que la persona pague dos veces por su cuenta |
| A quien paga, un pago le sale como cobrado solo con su transacción, y con las cifras del contrato | [`cada estado de un pago tiene su etiqueta y su texto`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketTextsTest.kt), [`al cobrarse aparecen las cifras del contrato, y si el aporte es otro se dice`](../android/app/src/test/java/com/raiz/app/ui/pocket/EnvelopeViewModelTest.kt) | Que mienta el servidor de la red |
| Sin señal, un pago malo se rechaza y se dice por qué. Con señal manda la red | [`cada QR malo se rechaza por su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketVectorsTest.kt), [`sin señal cada pago malo se rechaza por su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`con señal manda la red, y el plazo es el del bolsillo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`cada uno de los once motivos tiene su texto`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectTextsTest.kt) | Un pago bueno que ya aceptó otro teléfono sin señal |
| Solo acepta pagos sin señal un teléfono al que la red ya dijo que su cuenta es de un comercio y puede cobrar. Se le pregunta al abrir la app con señal, al volver la señal, con cada pago que se escanea con ella y cuando un cobro falla por la cuenta | [`una cuenta que la red no ha confirmado como comercio no acepta pagos sin señal`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`con señal se pregunta cada vez si la cuenta puede cobrar`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`si la red dice que ya no puede cobrar, lo guardado no vale`](../android/app/src/test/java/com/raiz/app/data/pocket/MerchantCheckTest.kt), [`si un cobro falla por la cuenta, despues no se acepta otro sin señal`](../android/app/src/test/java/com/raiz/app/data/pocket/MerchantCheckTest.kt) | Que lo den de baja después de la última pregunta |
| Hasta que la persona confirma el monto, el pago no se guarda. Antes solo se anota una llave que la red da por ya usada. Al aceptar se anota la llave antes de cobrar, también con señal | [`sin confirmar no se guarda, y al confirmar se guarda lo que se veia`](../android/app/src/test/java/com/raiz/app/ui/cobros/ReceiveEnvelopeViewModelTest.kt), [`lo que la red dio por cobrado no vuelve a valer sin señal, ni tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`con señal tambien se anota la llave antes de enviar`](../android/app/src/test/java/com/raiz/app/ui/cobros/ReceiveEnvelopeViewModelTest.kt) | Que la persona compare el monto con el de la venta |
| Al comercio, lo que falta por cobrar se le enseña como una promesa. No se suma con las ventas, y al cobrarse sale una sola vez | [`antes de aceptar se ve que es una promesa, y hasta cuando se puede cobrar`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt), [`lo pendiente no suma en ventas`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt), [`resultado desconocido que ya esta en ventas no suma dos veces`](../android/app/src/test/java/com/raiz/app/ui/cobros/EnvelopeInboxTest.kt) | — |
| Al comercio, un pago le sale como cobrado solo con su transacción | [`enviado y sin respuesta no es cobrado ni fallido`](../android/app/src/test/java/com/raiz/app/ui/cobros/PromiseViewModelTest.kt), [`pagado sin su transaccion no dice cobrado`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt), [`enviado para otro no dice cobrado`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt) | Que mienta el servidor de la red |
| Que el relayer falte, rechace un sobre o diga que lo cobró y no sea verdad no impide cobrarlo: lo cobra el teléfono con una cuenta de un solo uso | [`si la red dice que falta por cobrar, lo cobra el telefono, diga lo que diga el relayer`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt), [`sin el relayer se cobra igual, y tampoco lo paga quien ayuda`](../android/app/src/test/java/com/raiz/app/data/pocket/HelpCollectTest.kt) | Que falle también Friendbot, que da los XLM y solo existe en testnet. Que la cuenta del operador dé de baja al comercio: entonces no lo cobra nadie hasta que se registre otra vez |
| Cobrar no usa la wallet del comercio ni la de quien ayuda. Cada cuenta de un solo uso es distinta, y por un pago que el contrato no pagaría no se crea ninguna | [`con la sesion cerrada, el sobre se cobra por el relayer`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt), [`cada cobro sale de una cuenta nueva, que firma la misma que recibio los XLM`](../android/app/src/test/java/com/raiz/app/data/pocket/OneUseAccountsTest.kt), [`si el contrato no lo cobraria no se crea ninguna cuenta, y se dice por que`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt) | Que Friendbot o el servidor de la red junten por la IP los cobros de un teléfono |
| Si no lo cobra ninguno de los dos, el comercio lo ve, el pago no se da por cobrado ni por perdido, y se propone otro teléfono solo si puede servir | [`si el servicio no contesta se dice desde el primer intento, y se sigue diciendo`](../android/app/src/test/java/com/raiz/app/ui/cobros/PromiseViewModelTest.kt), [`se propone otro telefono solo cuando puede servir`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectTextsTest.kt) | Que haya otro camino en la app. Fuera de ella lo cobra cualquier cuenta con XLM |
| La app enseña los riesgos del pago sin señal antes de separar el dinero y en «Mis cobros», también sin internet, y explica el nivel antes de aceptar un pago | [`se leen todos los riesgos del archivo, y en su orden`](../android/app/src/test/java/com/raiz/app/ui/pocket/RisksScreenTest.kt), [`lo que conviene saber se abre antes de separar el dinero y con el bolsillo listo`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketScreensTest.kt), [`lo que conviene saber se abre tambien sin internet`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt), [`tocar el nivel cuenta que quiere decir, sin aceptar el pago`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt) | Que la persona los lea: nada la obliga |
| En «Pagar sin señal», antes de firmar otro pago al mismo comercio, la app dice que ya tiene uno sin cobrar y lleva a su QR | [`antes de firmar otro al mismo comercio se sabe cual tiene sin cobrar, y se puede pagar igual`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt), [`tambien se sabe del que se firmo con el dinero de otro bolsillo`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt), [`uno cobrado, o que ya no se puede cobrar, no se avisa`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt), [`antes de firmar otro al mismo comercio se avisa, y se puede ver el que ya tiene`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketScreensTest.kt) | Que la persona haga caso: se puede firmar otro. En «Mis sobres», terminar de firmar uno a medias no avisa |
| Quien ayuda a cobrar el pago de otro comercio ve a quién le llega, y no se lo guarda | [`el pago de otro comercio se cobra para el, sin guardarlo aqui`](../android/app/src/test/java/com/raiz/app/ui/cobros/ReceiveEnvelopeViewModelTest.kt), [`antes de ayudar se ve a quien le llega el dinero`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt) | — |

#### La wallet y los recibos

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| Las pantallas que enseñan la frase semilla no salen en las capturas | [`everyScreenWithTheSeedPhraseIsHiddenFromCaptures`](../android/app/src/test/java/com/raiz/app/ui/welcome/SeedPhraseScreensTest.kt) | El resultado en un teléfono: lee el código de las pantallas |
| Un error al importar no repite la frase | [`elErrorNoRepiteLaFrase`](../android/app/src/test/java/com/raiz/app/data/stellar/SeedPhraseTest.kt) | — |
| Si el teléfono no guarda la wallet passkey, la app pide la passkey y entra en la wallet que sale de ella. Si no existe, dice que no hay cuenta | [`en una app recien instalada se pide la passkey, vale cualquiera de RAIZ y se entra a su wallet`](../android/app/src/test/java/com/raiz/app/data/stellar/PasskeySignInTest.kt), [`una passkey sin wallet lo dice`](../android/app/src/test/java/com/raiz/app/data/stellar/PasskeySignInTest.kt) | El selector de un teléfono: lo simula. Tampoco mira quién controla la wallet |
| Al volver a entrar, la app no pregunta a ningún buscador de wallets | [`no se pregunta a ningun buscador de wallets`](../android/app/src/test/java/com/raiz/app/data/stellar/PasskeySignInTest.kt) | — |
| Las reglas de copia de Android dejan fuera los cuatro archivos cifrados y `raiz_ledger` | [`ninguna copia lleva los archivos cifrados`](../android/app/src/test/java/com/raiz/app/privacy/BackupRulesTest.kt) | Si cada fabricante respeta esas reglas |
| Cada wallet solo ve sus recibos | [`eachAddressOnlySeesItsOwnReceipts`](../android/app/src/test/java/com/raiz/app/data/receipts/ReceiptJournalTest.kt) | — |

#### El depósito con el anchor

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| La app no habla con un anchor sin TLS ni firma un reto que no venga de él | [`loadInfoRechazaEndpointsSinTls`](../android/app/src/test/java/com/raiz/app/data/anchor/AnchorClientTest.kt), [`unChallengeFirmadoPorOtroNoSeFirmaYAvisaQueNoEsDeFiar`](../android/app/src/test/java/com/raiz/app/data/anchor/AnchorClientTest.kt) | Una entrada que sale bien: hace falta un reto firmado por el anchor |
| La app no cambia sola el dinero si el cambio entrega menos del 97 % | [`meetsAutoConvertGuard pasa justo en el 97 por ciento`](../android/app/src/test/java/com/raiz/app/data/stellar/SwapMathTest.kt), [`autoDestMin nunca baja del 97 por ciento de lo enviado`](../android/app/src/test/java/com/raiz/app/data/stellar/SwapMathTest.kt) | El envío del cambio |
| Lo que llega a la cuenta de depósito solo se reenvía a la wallet passkey de ese teléfono | [`isValidForwardDestination exige el smart account guardado en el dispositivo`](../android/app/src/test/java/com/raiz/app/data/stellar/DepositPlanTest.kt) | El reenvío |

Además, cada APK que se publica pasa por ocho comprobaciones, entre ellas que no lleve claves privadas: [release.md](release.md#el-apk-android-release-y-verify-apk).

### El relayer

Los tests están en [su repositorio](https://github.com/JuanWimmin/raiz-relayer), y cada uno lleva en el nombre el identificador de lo que prueba. Corren en cada push. Un informe falla si una afirmación no tiene ningún test que pase.

Esta tabla es una copia. Qué quiere decir cada afirmación y hasta dónde llega está en [su modelo de amenazas](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/threat-model.md#afirmaciones).

<!-- Desde aquí escribe scripts/pin_relayer_docs.py: no se edita a mano. -->

Son 53, de la versión 0.6.0 (`v0.6.0`, commit `f68d3a1`).

| Id | Qué se afirma | Archivos de test |
|---|---|---|
| TM-INV-01 | Un código ya canjeado se rechaza y hubo una sola emisión | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts) |
| TM-INV-02 | Un código revocado se rechaza | [`test/adversarial/canje.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/canje.test.ts), [`test/cli/invites.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invites.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/redeemV2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeemV2.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-INV-03 | Un código vencido se rechaza | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts) |
| TM-INV-04 | Un código mal formado se rechaza sin buscarlo en la base | [`test/adversarial/canje.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/canje.test.ts), [`test/invites/code.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/code.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts) |
| TM-INV-05 | Un código bien formado pero inexistente se rechaza | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts) |
| TM-INV-06 | Canjes concurrentes del mismo código: exactamente una emisión | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts) |
| TM-INV-07 | Tras N fallos desde una IP en una ventana de una hora responde 429 con `Retry-After` hasta que la ventana termina o dan las 00:00 UTC; los canjes exitosos no gastan ese cupo | [`test/adversarial/operador.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/operador.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/rateLimit.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/rateLimit.test.ts), [`test/submit.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/submit.test.ts) |
| TM-INV-08 | Emisión, revocación, canje, liberación y rechazo de un código existente dejan un evento encadenado; alterar una fila rompe la verificación; la tabla no admite `UPDATE` ni `DELETE` | [`test/adversarial/operador.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/operador.test.ts), [`test/audit/log.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/audit/log.test.ts), [`test/cli/audit.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/audit.test.ts), [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-INV-09 | Ningún código en texto plano en reposo: base, WAL, respaldo y logs | [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts) |
| TM-INV-10 | Los códigos emitidos con una llave retirada se rechazan | [`test/adversarial/canje.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/canje.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts) |
| TM-INV-11 | El endpoint anónimo ya no emite credenciales, con o sin llaves de operador configuradas | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/routes.test.ts) |
| TM-INV-12 | La API de emisión no recibe ni devuelve códigos, solo hashes | [`test/cli/invites.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invites.test.ts), [`test/cli/invitesHttp.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invitesHttp.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-OP-01 | Sin firma, con firma inválida o con llave desconocida: 401 | [`test/cli/invites.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invites.test.ts), [`test/operator/auth.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/auth.test.ts), [`test/operator/merchants.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/merchants.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts), [`test/operator/territories.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/territories.test.ts) |
| TM-OP-02 | Un nonce repetido o un timestamp fuera de ventana se rechazan | [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts), [`test/operator/auth.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/auth.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts), [`test/operator/territories.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/territories.test.ts) |
| TM-OP-03 | Una firma válida para otra audiencia, otra ruta u otro cuerpo se rechaza | [`test/adversarial/operador.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/operador.test.ts), [`test/cli/invitesHttp.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invitesHttp.test.ts), [`test/operator/auth.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/auth.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-OP-04 | Una llave retirada no emite ni revoca, y no puede reactivarse por configuración | [`test/operator/auth.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/auth.test.ts), [`test/operator/keys.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/keys.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-DUR-01 | Migración: de vacío a la última versión; repetirla no cambia nada; un checksum alterado se detecta; una base de versión anterior migra con sus filas | [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts) |
| TM-DUR-02 | Cupos, idempotencia, diario, invitaciones y cursor sobreviven a un reinicio, incluido un `SIGKILL` real del proceso | [`test/durability.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/durability.test.ts), [`test/events/durability.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/durability.test.ts), [`test/events/indexer.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/indexer.test.ts), [`test/events/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/store.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/journal/requests.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/requests.test.ts), [`test/journal/sigkill.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/sigkill.test.ts), [`test/journal/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/store.test.ts) |
| TM-DUR-03 | Matriz de puntos de caída: como mucho una aplicación en cadena por tarea, y el reintento con la misma llave devuelve lo que pasó en la cadena | [`test/journal/crashMatrix.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/crashMatrix.test.ts), [`test/journal/requests.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/requests.test.ts), [`test/journal/sigkill.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/sigkill.test.ts), [`test/journal/startup.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/startup.test.ts), [`test/journal/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/store.test.ts), [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts), [`test/operator/territories.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/territories.test.ts) |
| TM-DUR-04 | Respaldo y restauración: la instantánea conocida verifica su checksum y deja las filas exactas esperadas | [`test/adversarial/durabilidad.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/durabilidad.test.ts), [`test/db/backup.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/backup.test.ts) |
| TM-DUR-05 | Nunca se construye un segundo envelope mientras el primero pueda aplicarse; "no aplicado" solo se declara con prueba | [`test/adversarial/envio.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/envio.test.ts), [`test/cli/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/redeem.test.ts), [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/journal/requests.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/requests.test.ts), [`test/journal/resolve.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/resolve.test.ts), [`test/journal/startup.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/startup.test.ts), [`test/journal/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/store.test.ts), [`test/reads.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/reads.test.ts), [`test/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/routes.test.ts), [`test/submit.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/submit.test.ts) |
| TM-LIM-01 | El cliente no elige su clave de IP: en modo socket las cabeceras se ignoran; en modo cabecera solo valen desde un proxy confiable | [`test/adversarial/privacidad-eventos.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/privacidad-eventos.test.ts), [`test/clientIp.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/clientIp.test.ts), [`test/clientKey.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/clientKey.test.ts) |
| TM-LOG-01 | Los logs no contienen IP en claro, nombres, coordenadas ni códigos | [`test/adversarial/privacidad-eventos.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/privacidad-eventos.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts), [`test/pockets/receiptsRoute.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts), [`test/privacy.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/privacy.test.ts) |
| TM-DB-01 | La base no guarda IP en claro; sales y ventanas vencidas se purgan | [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts) |
| TM-EVT-01 | Cada evento del índice se guarda una sola vez, también tras un reinicio, un `SIGKILL` o una página repetida | [`test/adversarial/privacidad-eventos.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/privacidad-eventos.test.ts), [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/events/durability.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/durability.test.ts), [`test/events/indexer.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/indexer.test.ts), [`test/events/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/routes.test.ts), [`test/events/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/store.test.ts), [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts) |
| TM-EVT-02 | Lo que el índice no pudo leer consta como hueco, y la API no presenta como completo un tramo que lo tiene | [`test/adversarial/privacidad-eventos.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/privacidad-eventos.test.ts), [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/events/indexer.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/indexer.test.ts), [`test/events/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/routes.test.ts), [`test/events/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/store.test.ts), [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts) |
| TM-EVT-03 | Los decodificadores solo aceptan la forma exacta de los eventos de v1; lo que no cuadra no se guarda y queda anotado | [`test/events/decode.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/decode.test.ts), [`test/events/indexer.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/indexer.test.ts), [`test/events/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/routes.test.ts) |
| TM-V2-01 | Con el esquema 2, el relayer nunca recibe ni reenvía coordenadas con más precisión que la milésima de grado | [`test/merchants/register.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/merchants/register.test.ts) |
| TM-V2-02 | El nombre del comercio y sus coordenadas no aparecen en logs ni en auditoría | [`test/merchants/register.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/merchants/register.test.ts) |
| TM-V2-03 | Un consentimiento fuera de la lista se rechaza, y con la lista vacía no se registra ningún comercio | [`test/merchants/register.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/merchants/register.test.ts) |
| TM-V2-04 | `audit reconcile` detecta una credencial que el Governance configurado emitió por fuera del canje: la lista con su territorio, su residente, su transacción y su ledger, y sale con 1 | [`test/cli/reconcile.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/reconcile.test.ts) |
| TM-V2-06 | Con un despliegue de esquema 2, el relayer no arranca si su clave firmante deriva a la cuenta admin | [`test/deployments.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/deployments.test.ts), [`test/startup.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/startup.test.ts) |
| TM-V2-11 | `GET /v1/events` no sirve las credenciales de residente que indexa: ni sin filtro, ni con `?kind=`, ni sus fuentes, ni sus huecos | [`test/events/schema2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/schema2.test.ts) |
| TM-V2-12 | CORS solo en las tres lecturas públicas (`/v1/events`, `/v1/metrics/contribution` y `/v1/health`) y nunca con credenciales: ninguna otra ruta lo lleva, tampoco las que escriben ni las del operador | [`test/cors.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cors.test.ts) |
| TM-V2-13 | Los decodificadores de v2 solo aceptan la forma exacta de los vectores de los contratos; lo que no cuadra no se guarda y queda anotado como hueco, y los de v1 no se aplican a los eventos de v2 ni al revés | [`test/events/schema2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/schema2.test.ts), [`test/events/vectors.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/vectors.test.ts) |
| TM-V2-14 | Aparte del contrato que lo emite, ningún evento que sirve la API lleva una dirección que no esté en sus temas o sus datos: tampoco la de quien pagó | [`test/events/schema2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/schema2.test.ts) |
| TM-V2-15 | La métrica del aporte cuenta cada pago del Pool configurado una sola vez y solo dice `complete: true` si la fuente cubre todo el rango sin ningún hueco | [`test/events/metric.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/metric.test.ts), [`test/events/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/store.test.ts) |
| TM-V2-21 | Revocar una credencial exige la firma de una llave `credentials` activa: sin firma, con una firma que no cuadra, con una llave retirada o que no consta, o con la de otro propósito, 401 sin leer la cadena ni firmar nada | [`test/operator/credentials.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/credentials.test.ts) |
| TM-V2-22 | Con un despliegue de esquema 2, el canje emite la credencial con `Governance.issue_credential` desde la cuenta del operador; un territorio que no está en el Pool o una dirección que ya tiene credencial se rechazan sin gastar el código ni el cupo | [`test/invites/redeemV2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeemV2.test.ts) |
| TM-V2-23 | Donde el relayer no es la autoridad emisora (el territorio tiene admin propio, o el operador de Governance ya no es su cuenta), el canje y la revocación responden 403 `NOT_ISSUING_AUTHORITY` antes de firmar nada, el canje sin gastar el código, y si cambió el operador queda además un error en el log | [`test/invites/redeemV2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeemV2.test.ts), [`test/operator/credentials.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/credentials.test.ts) |
| TM-V2-24 | Cada revocación aplicada queda una sola vez en la auditoría, con su transacción, la cierre la petición, la recuperación tras un corte o quien opera, y sigue en el listado de revocaciones aplicadas cuando el diario ya borró su tarea; una que no se aplica no consta | [`test/credentials/revocations.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/credentials/revocations.test.ts), [`test/operator/credentials.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/credentials.test.ts) |
| TM-V2-25 | Revocar una credencial no toca la invitación que la emitió: sigue canjeada, su código no vuelve a emitir y una credencial nueva exige otro código | [`test/operator/credentials.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/credentials.test.ts) |
| TM-PKT-20 | Si el relayer cae a mitad de un cobro, al volver averigua qué pasó y el sobre se paga una sola vez | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-21 | El mismo sobre, repetido o a la vez, también con otra firma válida de su llave, se cobra una sola vez y da siempre el mismo resultado, aunque el diario ya borrara la tarea | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-22 | Otro sobre de una llave que ya pagó recibe un conflicto, con el digest del que se pagó leído de la cadena, sin gastar comisión; si el nodo del RPC todavía no ha visto el pago, se pide reintentar y no se manda nada | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-23 | Un sobre malformado, de otro contrato, por encima del tope, sin una firma válida o vencido se rechaza sin firmar ninguna transacción | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-24 | Si otra cuenta cobra la llave mientras la transacción va de camino, hay un solo pago, el fallo queda en el diario y la respuesta es lo que dice la cadena: pagado si era el mismo sobre, conflicto si era otro | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-25 | Si la cuenta del relayer no puede pagar la comisión, el cobro falla sin gastar la llave, y otra pasarela cobra el mismo sobre | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-26 | Los recibos se firman solo para un bolsillo que está en la cadena, con el paquete que se anotó al abrirlo y con sus claves en su orden: sin el bolsillo, o con un paquete, una clave o un índice cambiados, no se firma ninguno | [`test/pockets/receiptsRoute.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) |
| TM-PKT-27 | El verificador da nivel A, nivel B o rechazado a cada vector de una raíz de prueba: límite impuesto por el hardware, por Android o ausente, reto de otro bolsillo, raíz ajena, certificado vencido, llave revocada y otra app | [`test/attest/vectors.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/vectors.test.ts) |
| TM-PKT-28 | Las cadenas reales de los teléfonos de prueba dan su nivel con las raíces de Google, y se rechazan sin límite, para otro bolsillo, para otra app, vencidas y revocadas | [`test/attest/phones.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/phones.test.ts) |
| TM-PKT-29 | Si tres transacciones de una llave fallan en la cadena sin que pague, no se manda otra en 24 h, y los sobres de las demás llaves se siguen cobrando | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-30 | Con `raiz-relayer redeem` se cobra un sobre sin ningún relayer, desde cualquier cuenta con XLM y con las mismas comprobaciones, y la clave de esa cuenta no pasa por la orden | [`test/cli/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/redeem.test.ts) |

<!-- Hasta aquí escribe scripts/pin_relayer_docs.py. -->

El plan tiene una más, la TM-V2-05: con la clave del operador no se puede cambiar el código de un contrato. La comprueban los contratos, en CT-UPG-01 a 05.

## Lo que se afirma sin un test

Esto lo dice el código o la documentación, y ningún test automático lo comprueba. En un teléfono no corre ninguno: el de la segunda firma se lanza a mano. Lo más parecido es `verify-apk`, que instala la app en un emulador y mira que abre.

| Qué se afirma | Qué se sabe |
|---|---|
| El dinero sin invertir de un territorio no paga la propuesta de otro | El Pool compara el monto con el saldo de ese territorio. Los tests de los pagos del Treasury usan un solo territorio con fondo; con dos solo se prueba lo invertido |
| Los contratos v2 invierten en Blend y recuperan lo invertido | Los tests usan un Blend simulado. Contra el de testnet no se ha comprobado |
| En un teléfono de nivel A, una llave no firma dos veces | Lo dicen sus certificados. No hemos visto fallar la segunda firma en ninguno: los dos aparatos en los que se probó son de nivel B |
| Los puntos de los pagos sin señal no los puede canjear nadie | Son del contrato `pocket`, y ninguna de sus funciones los canjea. Se ha leído en el código |
| Un bolsillo que la red archiva sigue contando como usado: nadie puede abrir otro con su identificador | Es una regla de Stellar. Los tests lo prueban con el bolsillo sin archivar |
| La frase semilla se guarda cifrada, con una clave que no sale del Android Keystore | Lo hace una biblioteca de Android, `security-crypto` |
| Las wallets no entran en las copias de seguridad ni pasan a otro teléfono | Lo piden el manifiesto y dos archivos de reglas. Un test lee las reglas, pero ningún teléfono de ninguna marca se ha probado |
| Cerrar la sesión borra la wallet del teléfono | Borra el archivo en el que está. Los demás se quedan: [cuáles](data-inventory.md#el-teléfono) |
| Los avisos de Android con los que la app se desbloquea y cada passkey firma piden huella, rostro o PIN | Se ha leído en el código. El de la passkey [se vio en un moto g04](../evidence/s3/d3/device/README.md#con-passkey-solo-en-el-teléfono) |
| Quien reinstale la app o cambie de teléfono vuelve a entrar en su wallet passkey, si su gestor de contraseñas conserva la passkey | Los tests simulan la passkey y la red. En testnet se probó desde un ordenador, también con una passkey simulada: [PR #58](https://github.com/JuanWimmin/Protocolo_Raiz/pull/58). En un teléfono solo se ha probado a cerrar la sesión y volver a entrar, [con la 0.5.0-beta.1](../evidence/e3/device/README.md#lo-que-no-se-probó-y-límites): falta hacerlo tras reinstalar la app |
| La app se niega a firmar si el RPC pide además la firma de otra cuenta | Se ha leído en el código. Solo vale para las wallets de frase semilla |
| Todas las conexiones van cifradas | Todas las direcciones son `https`. El test solo mira las del anchor, y la app no fija los certificados de ningún servicio. Desde la 0.6.0 solo cree a las autoridades que trae Android ([test](../android/app/src/test/java/com/raiz/app/privacy/NetworkTrustTest.kt)); hasta la 0.5.1, también a las instaladas en el teléfono |
| El depósito con el anchor funciona de principio a fin | Se probó a mano, en un teléfono, con la versión 0.4.0 de la app: [qué se midió](sep10-sep24-limits.md#lo-que-se-midió) |

Los límites de los contratos que no tienen test llevan una raya en la última columna de [contracts/limits.md](contracts/limits.md#del-código).

## Lo que nada de esto impide

Los quince límites de RAÍZ están en [limits.md](limits.md). Ahí están también los del pago sin señal, [con las palabras que enseña la app](limits.md#el-pago-sin-señal). En la práctica, quieren decir que nada de lo anterior impide:

- **que el código tenga un fallo.** Nadie de fuera lo ha auditado;
- **que el admin, o quien le robe la clave, cambie las reglas** ([límite 2](limits.md));
- **que el operador decida una votación** donde no hay un admin propio ([límite 3](limits.md));
- **que un comercio sin señal entregue una venta que no va a cobrar** ([cuándo](#el-pago-sin-señal-amenaza-por-amenaza));
- **que cualquiera sepa quién pagó, a quién, cuánto y cuándo** ([límite 4](limits.md));
- **que alguien registre un comercio sin permiso de su dueño** ([límite 5](limits.md));
- **que una credencial acabe en manos de quien no reside allí** ([límite 7](limits.md));
- **que se pague una propuesta que se aprobó con engaño.** No hay forma de anularla, y entre el recuento y el pago no hay espera;
- **que quien usa una wallet passkey pierda lo que tiene en ella** si miente [el RPC](#el-rpc-y-horizon) o [el servicio que envía sus transacciones](#los-demás-servicios);
- **que una persona pierda su wallet.** RAÍZ no guarda copia de la frase semilla ni de la passkey, y no puede recuperarlas.

Lo que no impide el relayer tiene su propia lista, más larga: [qué no impide](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/threat-model.md#qué-no-impide).

## Cómo se mantiene al día

[`scripts/check_docs.py`](../scripts/check_docs.py) corre en cada pull request y falla si un test citado aquí no existe con ese nombre en el archivo que se enlaza, o si está desactivado. Comprueba también que la tabla del relayer sea la copia fijada, [`relayer-threat-model.claims.json`](relayer-threat-model.claims.json).

Que un test exista no quiere decir que pase. De eso se encarga [`threat-model.yml`](../.github/workflows/threat-model.yml): corre en una misma ejecución los tests de los contratos, los de la app y los del relayer, y [`scripts/threat_model_report.py`](../scripts/threat_model_report.py) busca en lo que salió cada test que se cita aquí. Falla si alguno no corrió, falló o se saltó. En la página de la ejecución queda una nota con el total, que ve cualquiera, y un informe con cada afirmación, sus tests y cómo quedaron, que GitHub solo enseña a quien ha iniciado sesión. Si un test falla, la ejecución sale en rojo antes, y no llega a haber informe. Corre cuando cambia este documento y con cada versión que se publica.

Lo que ninguno de los dos puede comprobar es que un test pruebe de verdad lo que dice su fila. Eso lo tiene que mirar una persona.

Cuando sale una versión del relayer, esta orden escribe otra vez la tabla, esa copia y [relayer-api.md](relayer-api.md), y pone el commit nuevo en los enlaces a sus tests. Lo hace desde un clon de su repositorio:

```bash
python3 -I scripts/pin_relayer_docs.py --relayer ../raiz-relayer --ref v0.6.0
```

[corrida]: https://github.com/JuanWimmin/Protocolo_Raiz/actions/workflows/threat-model.yml
