# Inventario de datos de RAÍZ v2

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Este documento dice qué datos guarda RAÍZ, para qué, quién los ve, cuánto duran y cómo se borran. Empieza por lo que no se puede borrar. Después va sitio por sitio: la cadena, el relayer, el teléfono y los servicios de otros. Al final explica cómo retira su consentimiento un comercio.

RAÍZ no tiene cuentas de usuario. No pide nombres de personas, correos, teléfonos ni documentos. A cada persona la identifica la dirección de su wallet, que es pública.

## Lo que es público para siempre

Lo que se escribe en la cadena lo puede leer y copiar cualquiera, y nadie lo puede borrar: ni quien lo escribió, ni quien opera el relayer, ni el admin. Esto es lo que queda:

- **De quien paga:** su dirección, a qué comercio pagó, cuánto, cuánto aportó y cuándo. El evento de RAÍZ no lleva su dirección. La transacción sí, y también el evento con el que el contrato del USDC anota la transferencia.
- **De un comercio:** su dirección, su territorio, su categoría, la celda del mapa en la que está, su nombre si lo dio, qué consentimiento aceptó y cada pago que recibe.
- **De quien reside:** su dirección, en qué territorio, desde cuándo, qué propuso y qué votó.
- **De quien cobra una propuesta:** su dirección, el monto y la descripción que escribió quien la propuso.
- **De quien aporta o canjea premios:** su dirección, sus puntos y cada canje.

Una dirección no es un nombre. Pero quien sepa de quién es una dirección sabe también todo lo anterior: en qué comercios pagó esa persona y cuándo, y por tanto dónde estuvo.

Darse de baja, cerrar la sesión o borrar la app no cambian nada de esto. La red de pruebas de Stellar se borra entera de vez en cuando ([límites](limits.md)), pero no las copias que alguien haya hecho antes.

## La cadena

La cadena guarda dos cosas. El **estado** es lo que cada contrato tiene anotado ahora. El **historial** son todas las transacciones y sus eventos. Algunos datos se pueden quitar del estado. Del historial, ninguno.

Todo lo de esta sección lo ve cualquiera.

### Lo que guarda cada contrato

| Contrato | Qué dato | Para qué | Cómo se quita del estado |
|---|---|---|---|
| Pool | De cada comercio: dirección, territorio, nombre si lo dio, categoría, celda, hash del consentimiento y fecha de registro | Pagarle y ponerlo en el mapa | Con la baja |
| Pool | De cada territorio: nombre, saldo del fondo, total recaudado y número de pagos | Llevar el fondo | No se quita |
| Governance | De cada residente: dirección, territorio y fecha de la credencial | Saber quién puede proponer y votar | Al revocar la credencial |
| Governance | De cada propuesta: quién la hizo, descripción, monto, quién cobraría, votos, fechas y censo | Votarla y contarla | No se quita |
| Governance | De cada voto: quién votó, en qué propuesta y qué votó | Que nadie vote dos veces | No se quita |
| Governance | La dirección del admin propio de un territorio, si lo tiene | Saber quién da sus credenciales | No se quita, pero se puede cambiar por otra |
| Treasury | De cada pago del fondo: propuesta, territorio, monto, quién cobró y fecha | Que conste | No se quita |
| Rewards | De cada persona que aportó: dirección y puntos | Canjear premios | No se quita |
| Rewards | De cada canje: quién lo hizo, qué premio, cuándo y si se entregó | Entregar el premio | No se quita |
| Rewards | De cada premio: nombre, dirección del artesano, precio en puntos, existencias y enlace a la imagen | Ofrecerlo | No se quita |

El Pool no guarda quién pagó. El adaptador solo guarda cuánto tiene invertido cada territorio. La lista completa, clave por clave, está en [contracts/keys.md](contracts/keys.md).

Si nadie paga el alquiler de un dato, se archiva. Archivar no es borrar: sigue siendo público, y cualquiera puede pagar para restaurarlo. Está explicado en [ttl.md](ttl.md).

Una wallet passkey es otro contrato, que no es de RAÍZ. En la cadena quedan la clave pública de la passkey y su identificador. Con ellos no se puede firmar.

### Lo que dicen los eventos

| Evento | Direcciones que lleva |
|---|---|
| `payment_v2` | La del comercio. No la de quien paga |
| `merchant_registered` y `merchant_removed` | La del comercio. El primero lleva además la categoría, la celda y el consentimiento, pero no el nombre |
| `credential_issued` y `credential_revoked` | La del residente |
| `proposal_created` | La de quien propone y la de quien cobraría |
| `vote_cast` | La de quien vota, y qué votó |
| `execution_v2` | La de quien cobra |
| `redeem` | Ninguna. Lleva el número del canje, y con él cualquiera lee en Rewards quién lo hizo |
| `claim` | La del artesano |
| `operator_set` | La del operador |

Los demás eventos no llevan la dirección de nadie. Qué campos tiene cada uno está en [contracts/reference.md](contracts/reference.md).

### Lo que dice la transacción

Una transacción lleva siempre quién la firma, cuándo entró y todo lo que se le pasó a la función. Por eso el nombre de un comercio y la descripción de una propuesta quedan en el historial, aunque sus eventos no los lleven.

Las transacciones de una wallet passkey las envía un servicio de terceros. No por eso ocultan a la persona: la dirección de su wallet va dentro.

Si el relayer no cobra un pago sin señal, lo cobra el teléfono con una cuenta que crea para eso y no vuelve a usar. Esa cuenta se queda en la red, y su transacción dice el comercio y el monto. No dice de qué teléfono salió.

## El relayer

El relayer firma en nombre del operador: registra comercios, da credenciales y reparte USDC de prueba. Los pagos con señal y los votos no pasan por él. Del pago diferido firma los recibos y cobra los sobres.

| Qué guarda | Para qué | Cuánto dura |
|---|---|---|
| De la IP, un seudónimo que cambia cada día. La IP no se guarda | Repartir los cupos entre redes | El seudónimo, hasta el final del día. La sal con la que se calcula, dos días |
| La petición: la dirección y, de un comercio, también el territorio, la categoría y el consentimiento. De un sobre, el bolsillo y la llave | No hacer dos veces la misma operación | 24 horas desde que termina |
| La transacción firmada. La de un registro de comercio lleva además el nombre y la celda | Poder reenviarla | 24 horas desde que termina |
| Las invitaciones: el hash del código, nunca el código, y la dirección que lo canjeó | Que cada código valga una vez | No se borra |
| Los recibos del pago diferido: el bolsillo, el nivel de cada llave y la firma. El bolsillo lleva a la transacción que lo abrió, y con ella a la cuenta que puso los fondos. Para darlos, la app le manda los certificados de las llaves del bolsillo. Dicen con qué versión de Android, con qué parches y con qué app se crearon, y de ellos se puede deducir el fabricante y la compilación del sistema. De ellos no guarda nada | Dar los mismos recibos si se vuelven a pedir | No se borra |
| Los sobres que cobró: el digest de cada uno y la transacción, que dice el comercio y el monto | Responder lo mismo si se repite | No se borra |
| La auditoría: qué hizo cada llave del operador, con la dirección del comercio o del residente. No lleva el nombre ni la celda | Saber quién hizo qué | No se borra |
| El índice de eventos: pagos, pagos del fondo y credenciales. De un pago no guarda quién pagó | La métrica del aporte y la revisión de las credenciales | No se borra |
| Los logs: la ruta, el seudónimo de la IP, el resultado y, en algunas líneas, una dirección | Entender un fallo | Lo que decida quien opera |

**Quién lo ve.** Quien tenga acceso a la máquina o a un respaldo: la base no está cifrada. Los respaldos guardan todo lo que había cuando se hicieron, y nadie los borra. La plataforma en la que corre el relayer ve además las IP.

**Cómo se borra.** Lo que tiene plazo se borra solo. Lo demás no tiene forma de borrarse: no hay un procedimiento para quitar los datos de una persona.

**La lista de residentes.** El relayer no la da por ninguna ruta, pero quien lo opera puede sacarla por la terminal. `raiz-relayer audit ttl-list` escribe la dirección de cada residente con una credencial viva, para que [`tools/ttl`](ttl.md) alargue la vida de esas credenciales. `audit reconcile` escribe solo las que no cuadran. Son datos que ya están en la cadena, pero juntos forman el censo de un territorio. Quien saque la lista tiene que guardarla solo mientras la use y no publicarla.

El detalle, tabla por tabla, está en [el inventario del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/data-inventory.md).

## El teléfono

La app guarda ocho archivos en su carpeta privada, que Android no deja abrir a las demás apps. Los cifrados usan una clave que crea y custodia Android. Lo que no se borra al cerrar la sesión se queda hasta que se desinstala la app.

| Archivo | Qué guarda | Para qué | Cifrado | Al cerrar la sesión |
|---|---|---|---|---|
| `raiz_wallet` | Las 12 palabras de una wallet de frase semilla, o el identificador de una passkey. La dirección, el perfil elegido, los recibos y, si se canjeó una invitación, el territorio y la hora | Firmar y enseñar el historial | Sí | Se borra |
| `raiz_deposit` | Por cada wallet passkey que deposita, una cuenta de depósito con sus propias 12 palabras. Si hay un depósito a medias, su transacción y su estado | Depositar con el anchor de prueba | Sí | Se queda |
| `stellar_smart_account_prefs` | El identificador de la última passkey usada y la dirección de su wallet, en una sesión que caduca a los 7 días. Si una wallet no se terminó de crear, también la clave pública de su passkey, un nombre genérico, fechas, de qué tipo es y si está copiada | Lo escribe la biblioteca de las passkeys para sí misma. La app no lo usa para entrar ni para firmar | Sí | Se queda |
| `raiz_pocket` | Del pago sin señal, de todas las wallets que han pasado por el teléfono: cada bolsillo que se abrió, con la dirección que lo abrió, la hora, su monto, lo que queda en él, sus plazos y sus recibos; y cada pago hecho o recibido, con el comercio, el monto, la hora, la firma y cómo acabó. En los hechos, también la dirección de quien pagó. De los que leyó un comercio con la llave ya gastada, según la red, solo el bolsillo, la llave y, si se cobró ese, un hash suyo. De la wallet de un comercio, cuándo dijo la red que podía cobrar. Las llaves que firman no están aquí: no salen del Keystore | Pagar y cobrar sin señal | Sí | Se queda: puede haber dinero por cobrar o por recuperar |
| `raiz_ledger` | El último ledger que dio la red, lo que marcaba el reloj del teléfono y cuántas veces se ha encendido | Saber, sin señal, si un pago está en plazo | No: no dice nada de nadie | Se queda |
| `raiz_merchants` | Los comercios de cada territorio, como estaban la última vez que se leyeron, y cuándo fue | Elegir a quién pagar sin señal | No: son datos públicos | Se queda |
| `raiz_execution_hashes` | El hash de la transacción de cada propuesta pagada que la app ha visto | Enlazar a un explorador | No: son datos públicos | Se queda |
| `raiz_app_lock` | Si el bloqueo de la app está encendido | Saber si tiene que pedir huella o PIN | No | Se queda |

Esto es lo que conviene saber:

- **El historial de aportes solo está en el teléfono.** Cada recibo lleva el comercio, el territorio, el precio, el aporte, la transacción y la hora, y se guardan los 200 últimos de cada wallet. La app no los vuelve a sacar de la red, porque el evento de un pago no dice quién pagó. Se pierden al cerrar la sesión, al desinstalar la app o al cambiar de teléfono, y la app no lo avisa. Los pagos siguen en la cadena.
- **Un pago sin señal que falta por cobrar solo está en los dos teléfonos.** La red no sabe que existe. Si el comercio desinstala la app antes de cobrarlo y quien pagó ya no lo tiene, nadie lo cobra: el dinero vuelve a quien abrió el bolsillo cuando alguien pide el reembolso.
- **Las llaves de los pagos sin señal no están en ningún archivo.** Las crea y las guarda el teléfono, en su hardware. Ni la app puede leerlas, no pasan a otro teléfono, y cada una desaparece al firmar su pago. Las que sobran, la app las borra cuando ya no pueden pagar nada.
- **El identificador de un bolsillo sirve para recuperar lo que sobre sin la app.** Con él, cualquiera puede pedir el reembolso, que siempre vuelve a la wallet que separó el dinero. La app lo enseña y lo deja copiar. Quien vaya a desinstalarla con un bolsillo abierto tiene que anotarlo antes, porque ese archivo se borra.
- **La cuenta de depósito no tiene copia.** Sus 12 palabras están en ese archivo y en ningún otro sitio, y la app no las enseña. Por eso cerrar la sesión no la borra: podría tener dinero en camino. Desinstalar la app sí.
- **Para volver a entrar en una wallet passkey hace falta la passkey.** La app la pide siempre después de cerrar la sesión. La sesión que guarda la biblioteca de las passkeys no basta para entrar.
- **Se puede volver a entrar desde una app recién instalada o desde otro teléfono,** si el gestor de contraseñas conserva la passkey. Los recibos y la cuenta de depósito no vuelven. Falta verlo en un teléfono.
- **Lo demás no llega a guardarse.** El código de invitación, los datos del registro de un comercio y la sesión con el anchor están solo en la memoria mientras se usan.

Si Android cierra la app a medias, conserva lo justo para seguir donde estaba: el número del depósito, una petición de USDC de prueba sin terminar, el comercio que se iba a pagar (y el monto, si venía en su código QR) o el territorio de una credencial recién canjeada. Cerrar la sesión lo borra.

### Las copias de seguridad

La app pide a Android que no copie sus datos. En algunos fabricantes eso no basta para impedir el paso de un teléfono a otro, así que [las reglas de copia](../android/app/src/main/res/xml/data_extraction_rules.xml) excluyen además, por su nombre, los cuatro archivos cifrados y `raiz_ledger`, que en otro teléfono no serviría. Los otros tres no llevan secretos.

### Cómo se borra todo

Desinstalar la app borra los ocho archivos. Antes hay que terminar cualquier depósito a medias, cobrar los pagos sin señal que falten, recuperar lo que quede en los bolsillos abiertos, o anotar su identificador, y tener anotadas las 12 palabras de la wallet. Con una wallet passkey no hay palabras que anotar: se vuelve a entrar con la passkey, si el gestor de contraseñas la conserva.

La passkey no está en la app. La guarda el gestor de contraseñas del teléfono, y se borra desde ahí.

## Lo que ven otros servicios

Los que están en internet ven la IP del teléfono, además de esto:

| Servicio | Qué recibe | Cuándo |
|---|---|---|
| RPC de Soroban, de la Stellar Development Foundation | La dirección de la wallet y cada operación, también las que solo se simulan y no se envían. Del pago sin señal, cada bolsillo en el que queda algo por saber y, si falta cobrar un pago, su comercio | Siempre que se usa la app y, si queda un pago sin señal por cobrar, también con la app cerrada |
| Horizon, de la misma fundación | La dirección de la wallet o de la cuenta de depósito. Cada pocos segundos, si la pantalla del saldo está abierta | Al mirar el saldo y el historial, y al depositar. Si la wallet es de un comercio, también para saber si puede cobrar sin señal: al volver la señal, en Cobros, al escanear uno de esos pagos y cuando uno no se puede cobrar. Si queda alguno por cobrar, también con la app cerrada |
| Friendbot, de la misma fundación | La dirección de una cuenta nueva. Si es para cobrar un pago sin señal, esa cuenta firma el cobro, y con ella se ve en la red qué comercio cobró y cuánto | Al pedir XLM de prueba, al crear una cuenta de depósito y cuando el relayer no cobra un pago sin señal. Esto último, también con la app cerrada |
| El servicio que envía las transacciones de las wallets passkey | Cada operación de una wallet passkey, con su firma. Al crear la wallet, el identificador y la clave pública de la passkey | Al crear la wallet y en cada operación |
| El gestor de contraseñas del teléfono | El dominio que RAÍZ usa para las passkeys y un nombre genérico. No sabe qué se firma | Al crear la passkey, al volver a entrar y en cada firma |
| El anchor de prueba | La cuenta, el monto, el idioma y todo lo que la persona escriba en su página | Al depositar |
| Mapbox | La zona que se mira en el mapa, las direcciones que se buscan y lo que mida su biblioteca, que la app deja como viene | Al abrir el mapa o registrar un comercio |
| Stellar Expert | La transacción que se quiere ver | Al abrir uno de sus enlaces, que van al navegador |

La posición del teléfono solo se usa para pintarla en el mapa y centrarlo, si la persona da el permiso. Lo hace la biblioteca de Mapbox. La app no lee ni guarda esa posición, y no controla qué hace con ella la biblioteca.

[La página web](../landing) carga tipografías de Google, un video de YouTube y código de otros servidores (jsDelivr y Tailwind). También consulta el RPC, Horizon y el relayer. Todos ven la IP de quien la visita.

## Cómo se retira un consentimiento

RAÍZ pide consentimiento en un solo caso: antes de registrar un comercio. [El texto](consent/merchant-v1.es.md) dice qué se va a publicar. Retirarlo es darse de baja como comercio.

**1. Pedir la baja o firmarla.** Hay dos caminos:

- **Pedírsela a quien opera el territorio.** Le basta con la dirección del comercio. La firma con una llave `registry`, como explica [el manual del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#dar-de-baja-un-comercio-v2). Con una wallet passkey es el único camino.
- **Firmarla uno mismo.** El contrato lo acepta, pero la app no lo ofrece. Con una wallet de frase semilla se puede hacer desde un ordenador, con la herramienta de Stellar. La primera orden pide las 12 palabras y la última las quita del ordenador:

  ```bash
  stellar keys add mi-comercio --secure-store
  stellar contract invoke --id <dirección del Pool> --source-account mi-comercio --network testnet \
    -- deregister_merchant --caller <dirección del comercio> --merchant <dirección del comercio>
  stellar keys rm mi-comercio
  ```

  La dirección del Pool está en [`deployments.json`](../deployments.json). Estas órdenes se han comprobado contra la ayuda de la herramienta, no contra la red.

**2. Comprobar que se hizo.** Al escanear su código QR, la app dice que ese comercio no está registrado. Si la baja se pide dos veces no pasa nada: la segunda dice que el comercio ya no está.

**3. Qué cambia.** No se le puede pagar por RAÍZ y deja de salir en el mapa. Puede registrarse otra vez cuando quiera, y la app le vuelve a enseñar el texto.

### Lo que no se puede deshacer

- **En la cadena:** la transacción con la que se registró, con su nombre, su categoría y su celda; los pagos que recibió, y la propia baja.
- **En el relayer:** su dirección, su territorio y el hash del consentimiento, en la auditoría; sus pagos, en el índice; y todo lo que haya en los respaldos.
- **En los teléfonos:** los recibos de quienes le pagaron y, hasta que vuelvan a leer la lista de comercios, su ficha.
- **En las copias** que haya hecho cualquiera.

### Los residentes

RAÍZ no pide un consentimiento a los residentes. La app tampoco avisa, al canjear el código, de que la credencial, las propuestas y los votos son públicos. Se lo tiene que decir quien reparte los códigos.

Para dejar de ser residente hay que pedir que revoque la credencial quien las da en ese territorio. Si es el operador, [el manual del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#revocar-una-credencial-v2) dice cómo. La credencial desaparece del estado. Lo que esa persona propuso y votó se queda.

## Cómo se mantiene al día

Este inventario sale de leer el código. Las clases de dato de los contratos y los campos de sus eventos están fijados por tests, y el relayer mantiene su propio inventario. De la app no avisa nadie: si empieza a guardar algo más, ningún test lo dice, y hay que añadirlo aquí a mano.
