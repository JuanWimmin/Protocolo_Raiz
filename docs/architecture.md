# Arquitectura de RAÍZ v2

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

RAÍZ cobra pagos a comercios en la red de pruebas de Stellar. Quien paga puede añadir un aporte del 2 %, que va al fondo del territorio del comercio. Los residentes de ese territorio que tienen una credencial proponen en qué gastar el fondo y votan. Un contrato paga las propuestas aprobadas.

Este documento dice qué piezas hay, quién firma cada cosa, dónde queda cada dato y cómo funcionan los flujos principales de v2. La v1 está descrita en [ARQUITECTURA_TECNICA.md](ARQUITECTURA_TECNICA.md).

Las direcciones de los contratos están en [`deployments.json`](../deployments.json) y no se copian aquí. El archivo de v2 lleva el campo `schema` con el valor `raiz-deployments/2`. Si no lo lleva, todavía es el de v1.

## Las piezas

```mermaid
flowchart TB
    subgraph telefono["Teléfono de la persona"]
        app["App Android<br/>guarda y usa la wallet"]
    end

    subgraph servidor["Servidor de quien opera"]
        relayer["raiz-relayer<br/>firma por la cuenta del operador"]
    end

    subgraph ajenos["Servicios que RAÍZ no controla"]
        rpc["RPC de Soroban"]
        horizon["Horizon"]
        passkeys["Relayer de<br/>wallets passkey"]
        anchor["Anchor de prueba<br/>testanchor.stellar.org"]
        friendbot["Friendbot"]
        google["Google<br/>lista de llaves revocadas"]
        mapbox["Mapbox"]
    end

    subgraph red["Stellar testnet"]
        pool["Pool"]
        treasury["Treasury"]
        governance["Governance"]
        rewards["Rewards"]
        adapter["yield_adapter"]
        pocket["pocket<br/>pago sin señal"]
        asset["Contrato del activo<br/>USDC de Blend"]
        blend["Pool de Blend v2"]
    end

    app -->|"registro de comercio, canje de invitación,<br/>USDC de prueba, certificados de un bolsillo<br/>y pagos sin señal"| relayer
    app -->|"transacciones firmadas, lecturas y eventos"| rpc
    app -->|"operaciones de wallets passkey"| passkeys
    app -->|"cuentas clásicas y conversión del depósito"| horizon
    app -->|"SEP-1, SEP-10 y SEP-24"| anchor
    app -->|"XLM para una cuenta nueva: la wallet,<br/>la de depósito o la de un solo uso"| friendbot
    app -->|"mapa y búsqueda de direcciones"| mapbox
    relayer -->|"transacciones firmadas, lecturas y eventos"| rpc
    relayer -->|"firmantes y transacciones pasadas"| horizon
    relayer -->|"al revisar un teléfono"| google
    rpc --> red
    horizon --> red
    passkeys --> red
    anchor -->|"paga el USDC del anchor"| red
    friendbot -->|"XLM de prueba"| red
    pocket -->|"pay_merchant"| pool
    pocket -->|"transfer"| asset
    pool -->|"accrue_points"| rewards
    pool -->|"deposit y withdraw"| adapter
    pool -->|"transfer"| asset
    adapter -->|"submit y claim"| blend
    treasury -->|"tally y mark_executed"| governance
    treasury -->|"redeem_from_vault y withdraw_to"| pool
```

| Pieza | Qué hace | Dónde está |
|---|---|---|
| App Android | Paga, con señal y sin ella, registra comercios, canjea invitaciones, propone, vota, ejecuta propuestas, canjea premios y deposita con el anchor. Guarda la wallet de la persona | [`android/`](../android) |
| `raiz-relayer` | Firma las operaciones de la cuenta del operador y reparte USDC de prueba. También publica un índice de eventos y la métrica del aporte. Del pago diferido, revisa los teléfonos, firma los recibos y cobra sobres | [Su repositorio](https://github.com/JuanWimmin/raiz-relayer) |
| Pool | Cobra los pagos y guarda el fondo de cada territorio y el registro de territorios y comercios | [`contracts/pool`](../contracts/pool/src/lib.rs) |
| Governance | Emite y revoca credenciales, y lleva las propuestas, los votos y el recuento | [`contracts/governance`](../contracts/governance/src/lib.rs) |
| Treasury | Comprueba que una propuesta está aprobada y la paga del fondo | [`contracts/treasury`](../contracts/treasury/src/lib.rs) |
| Rewards | Da puntos por los aportes y lleva los premios y sus canjes | [`contracts/rewards`](../contracts/rewards/src/lib.rs) |
| `yield_adapter` | Deposita en Blend la parte del fondo que el operador invierte, y lleva la cuenta de cada territorio | [`contracts/yield_adapter`](../contracts/yield_adapter/src/lib.rs) |
| `pocket` | Pago diferido: paga sobres firmados sin señal con fondos bloqueados antes. La app lo usa desde la 0.6.0-beta.1, probada [entre un teléfono y una tableta](../evidence/s3/d3/device/README.md) | [`contracts/pocket`](../contracts/pocket/src/lib.rs), [especificación](protocol/pocket-envelope-v1.md) |
| RPC de Soroban y Horizon | Las dos puertas a la red. Por el RPC pasan los contratos y sus eventos; por Horizon, las cuentas clásicas y la conversión del depósito | Los de la Stellar Development Foundation para testnet |
| Relayer de wallets passkey | Envía y paga las transacciones de una wallet passkey | Un servicio público; su dirección, en [`PasskeyWalletManager.kt`](../android/app/src/main/java/com/raiz/app/data/stellar/PasskeyWalletManager.kt) |
| Friendbot | Regala XLM de prueba a una cuenta nueva. Si el relayer no cobra un pago sin señal, con eso se paga la comisión de la red | De la misma fundación, y solo existe en testnet |
| Anchor de prueba | Entrega USDC de prueba a cambio de un depósito simulado | [Qué hace y qué no](sep10-sep24-limits.md) |
| Mapbox | Da el mapa y la búsqueda de direcciones. Ve la zona que se mira y el texto que se busca | [Cómo se configura](raiz_mapbox_setup.md) |
| Landing | Página estática. Su panel pide al relayer cuántos pagos llevan aporte | [`landing/`](../landing), [metric.md](metric.md) |

Los contratos se llaman entre sí por las direcciones que recibieron al desplegarse, y ninguna función las cambia. La tabla de llamadas está en [contracts/README.md](contracts/README.md#cómo-se-relacionan).

La app lee los contratos v2 de su copia del archivo de despliegue, `android/app/src/main/assets/deployments.v2.json`, que escribe el mismo workflow que despliega. Sin esa copia, ninguna operación de v2 llega a la red.

## Quién firma qué

Casi siempre, una firma autoriza una transacción en la red. En esta tabla hay tres excepciones: las llaves de un bolsillo, que firman un pago sin señal; la clave de los recibos; y las llaves del operador, que firman peticiones al relayer.

| Quién | Qué firma | Dónde está su clave |
|---|---|---|
| Quien paga | `Pool.pay_merchant`, su pago. `pocket.open`, el dinero que separa para pagar sin señal, y `pocket.refund`, para recuperar lo que sobró. `Rewards.redeem`, el canje de sus puntos por un premio | En su teléfono |
| Las llaves de un bolsillo | Un pago sin señal cada una, y no firman nada más. No son la clave de la wallet, y se gastan al firmar | En el hardware de seguridad del teléfono de quien paga. De ahí no salen |
| Quien reside | `Governance.create_proposal` y `Governance.vote`. Necesita una credencial del territorio | En su teléfono |
| El comercio | Nada para cobrar, tampoco los pagos sin señal. `Pool.deregister_merchant`, si quiere darse de baja por sí mismo: el contrato lo admite, pero la app no lo ofrece | En su teléfono |
| El artesano de un premio | `Rewards.claim_redemption`, para marcar un canje como entregado. La app no lo ofrece | En su wallet |
| La cuenta del operador | El alta de territorios, comercios y premios; la baja de comercios; las credenciales de los territorios sin admin propio; `pocket.redeem`, para cobrar los pagos sin señal; el USDC de prueba que se pide desde la app; y los movimientos del fondo entre el Pool y el adaptador | En el servidor del relayer |
| La clave de los recibos | Los recibos de un bolsillo: que está en la red, y qué nivel de seguridad tiene cada una de sus llaves. No mueve dinero | En el servidor del relayer |
| Una cuenta de un solo uso | `pocket.redeem`, cuando el relayer no cobra un pago sin señal. Solo paga la comisión de la red: el contrato no le pide permiso a nadie | En la memoria del teléfono que lo cobra, que la crea para ese envío y no la guarda |
| El admin de un territorio | Las credenciales de su territorio, en lugar del operador. Es un rol opcional, que nombra el admin | La decide quien tenga ese rol |
| El admin | `upgrade` en los cinco contratos y en `pocket`, `set_operator`, `set_territory_admin`, `set_cushion_bps` y `claim_blnd` | En frío: nunca en CI ni en el relayer |
| Una llave del operador | Peticiones HTTP al relayer, nunca transacciones. Cada llave sirve para una sola cosa: invitaciones (`invites`), alta de territorios y baja de comercios (`registry`) o revocación de credenciales (`credentials`) | En el equipo de la persona que la usa. El relayer solo tiene la clave pública |
| Cualquiera | `Governance.tally`, `Treasury.execute_proposal` y `pocket.refund`, que no piden ningún rol. Lo que devuelve `pocket.refund` va siempre a quien separó el dinero | En su wallet |

Tres consecuencias que conviene tener claras:

- Quien tenga la clave del admin puede cambiar el código de los cinco contratos y el de `pocket`, sin retardo ni segunda firma. Con eso alcanza el fondo de cada territorio y lo que haya en los bolsillos abiertos.
- Quien emite las credenciales decide quién vota. Donde no hay admin de territorio, es la cuenta del operador.
- El fondo solo sale por una propuesta aprobada: la cuenta del operador no puede pagar de él. Pero quien controle esa cuenta puede emitir credenciales a direcciones suyas y aprobar con ellas una propuesta. Qué se puede hacer entonces está en [Un relayer comprometido](contracts/roles.md#un-relayer-comprometido).

Qué puede hacer quien ataque cada pieza, y qué test comprueba que no puede hacer más, está en el [modelo de amenazas](threat-model.md). El detalle, función por función y con sus tests, está en [contracts/roles.md](contracts/roles.md). Las llaves del operador están en [el manual de operación del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#llaves-del-operador-y-sus-propósitos).

### Dos tipos de wallet

- **Frase semilla.** Es una cuenta normal de Stellar, con dirección `G…`. El teléfono firma la transacción y la cuenta paga la comisión de la red.
- **Passkey.** Es un contrato, con dirección `C…`. La persona autoriza con la passkey del teléfono, y la transacción la envía y la paga un servicio público de terceros. La app nunca firma por esta wallet con otra clave.

Para los contratos son iguales: los dos tipos pagan, proponen y votan. Cambia el depósito con el anchor, como explica [sep10-sep24-limits.md](sep10-sep24-limits.md).

## Dónde queda cada dato

Lo que está en la cadena es público y no se borra. Esta tabla recoge lo que más importa a quien usa RAÍZ. El [inventario de datos](data-inventory.md) lo cuenta entero: para qué es cada dato, quién lo ve, cuánto dura y cómo se borra.

| Dato | En la cadena | En el relayer | En el teléfono |
|---|---|---|---|
| Un pago | El comercio, el territorio, el precio y el aporte, en el evento `payment_v2`. Ese evento no dice quién pagó, pero sí lo dicen la transacción y los eventos del contrato del activo | El evento y el hash de la transacción, sin quién pagó | El recibo. Guarda hasta 200 por wallet |
| Un pago sin señal | Hasta que se cobra, nada: solo el bolsillo del que sale, y quién lo abrió. Al cobrarse, lo mismo que otro pago, con `pocket` como quien paga, y el evento `pocket_redeemed` | Los recibos del bolsillo. Si lo cobró él, el digest del sobre y la transacción | El sobre firmado, en el teléfono de quien paga y en el de quien cobra |
| Un comercio | Su dirección, su nombre si lo dio, la categoría, la celda del mapa y el hash del consentimiento | Su dirección, el territorio y el hash del consentimiento, en un registro que no se borra. El nombre y la celda, solo en la transacción firmada, que se borra 24 horas después de terminar | Su ficha, como estaba la última vez que se leyó la lista de comercios. En el suyo, además, cuándo dijo la red que podía cobrar. La posición sin redondear no sale hacia el relayer ni hacia la cadena |
| Una credencial | La dirección del residente, el territorio y la fecha | La invitación con la que se pidió y la dirección que la usó. No se borra | El territorio y la hora del canje |
| Un código de invitación | No llega | Solo su hash | No se guarda |
| Propuestas y votos | Todo, también qué votó cada dirección | No los guarda | No los guarda |
| Puntos y canjes de premios | Los puntos de cada pagador y sus canjes, con su dirección | No los guarda | No los guarda |
| Las claves | No llegan | La de la cuenta del operador y la de los recibos del pago diferido, como secretos del servidor | La frase semilla, cifrada con una clave del Android Keystore. De una wallet passkey, solo el identificador de la credencial y la dirección. Las del pago sin señal no salen del Keystore: cada una firma un pago y desaparece. La de una cuenta de un solo uso no se guarda |
| La IP | No llega | Un seudónimo que cambia cada día. La IP no se guarda | No aplica |

Cerrar la sesión de la app borra del teléfono la wallet, los recibos y el territorio. Lo demás se queda: entre otras cosas, lo del pago sin señal y la cuenta puente que usa una wallet passkey para depositar, porque podría haber dinero en camino. Desinstalar la app borra todo lo que guardó. La lista, archivo por archivo, está en el [inventario](data-inventory.md#el-teléfono).

## Los flujos que importan

### Pago con aporte

1. La app lee del Pool el comercio y lo enseña con su precio. El aporte viene encendido y se puede apagar.
2. La app simula `pay_merchant` en el RPC. El aporte y el total que enseña son los que devuelve el contrato: en este pago, que se hace con señal, la app no los calcula.
3. La persona autoriza el pago con su wallet. Lo que firma incluye el comercio, el precio, si hay aporte y cuánto es. Si para entonces el contrato pide otro total, la app no firma, y hay que ver el nuevo antes de pagar.
4. El Pool pasa el precio entero al comercio. Si hay aporte, pasa además el 2 % del precio al fondo, lo suma al territorio del comercio y pide a Rewards los puntos del pagador. No hay comisión de RAÍZ.
5. El Pool publica `payment_v2`. La app saca de ese evento el recibo y lo guarda en el teléfono.

Con un precio de menos de 50 stroops el aporte se redondea a cero y el pago vale igual. Código: [`PayViewModel.kt`](../android/app/src/main/java/com/raiz/app/ui/pay/PayViewModel.kt), [`PoolClient.kt`](../android/app/src/main/java/com/raiz/app/data/chain/PoolClient.kt) y `pay_merchant` en el [Pool](contracts/reference.md#pool).

### Pago sin señal

```mermaid
sequenceDiagram
    participant P as Teléfono de quien paga
    participant C as Teléfono de quien cobra
    participant R as raiz-relayer
    participant S as La red: pocket y el Pool

    Note over P,S: Con señal, antes
    P->>S: open: bloquea el tope de cada pago y su aporte
    P->>R: los certificados de las llaves
    R->>S: lee el bolsillo
    R-->>P: firma un recibo para cada llave
    C->>S: por qué ledger va, y si puede cobrar

    Note over P,C: Sin señal
    P->>P: firma el sobre con una llave de un solo uso
    P->>C: un QR con el sobre y su recibo
    C->>C: once comprobaciones, y la persona confirma el monto

    Note over C,S: Al volver la señal
    C->>R: el sobre
    R->>S: redeem, y RAÍZ paga la comisión
    opt Si el contrato dice que falta por cobrar
        C->>S: redeem, desde una cuenta de un solo uso
    end
    C->>S: status y la transacción: está cobrado

    Note over P,S: Acabado el plazo para cobrar, a los tres días
    P->>S: refund: lo que sobró vuelve a quien lo separó
```

Esto es lo que hace **el teléfono de quien paga**:

1. **Con señal, separa el dinero.** La persona elige el tope de cada pago y cuántos quiere. La app comprueba primero que lo separado vaya a servir: que el relayer y los contratos sean los que conoce, que el aporte siga siendo el que calcula y que haya comercios a los que pagar. Crea una llave por pago en el hardware del teléfono y llama a `pocket.open`, que bloquea el tope y su aporte. Lo que se bloquea lo dice el contrato, y si al firmar pide otra cifra no se firma.
2. **Pide los recibos.** La app manda al relayer los certificados de esas llaves. Si el relayer los da por buenos, firma un recibo por llave, y ya se puede pagar. Si no, el dinero queda en el contrato hasta el reembolso, y la app dice qué día vuelve.
3. **Sin señal, firma un sobre.** Se puede durante cerca de un día desde que se separó el dinero, y la app enseña hasta qué hora. La persona elige el comercio de la lista guardada o de su QR, escribe el monto y decide si aporta. El sobre se guarda antes de firmarlo, y el QR solo aparece cuando la firma también está guardada. El aporte que se ve lo calcula el teléfono, y la pantalla lo dice.
4. **Al volver la señal, mira qué pasó.** Un pago sale como cobrado cuando el contrato lo dice y se ve su transacción. Desde entonces las cifras son las del contrato.
5. **Acabado el plazo para cobrar, recupera lo que sobró.** Son unos tres días desde que separó el dinero: uno para pagar y dos más para que el comercio cobre. Lo puede pedir cualquiera, y siempre vuelve a la wallet que lo separó.

Y esto, **el de quien cobra**:

1. **Con señal, aprende lo que va a necesitar.** Cada vez que la app se usa con internet anota por qué ledger va la red y si la cuenta es de un comercio que puede recibir el USDC. Sin lo primero no sabría si un pago sigue en plazo. Sin lo segundo podría entregar una venta que el contrato no le va a pagar. La pantalla de cobros dice hasta qué hora puede comprobar pagos sin volver a conectarse: como mucho, un día.
2. **Escanea el sobre y lo comprueba.** Sin señal lo hace el teléfono solo, con las once comprobaciones de la especificación. Con señal pregunta al contrato, y manda lo que conteste. Si en 12 segundos no contesta, o contesta algo que no se entiende, decide como sin señal.
3. **La persona confirma que el monto es el de la venta.** Hasta entonces solo se guarda una cosa: si la red dice que esa llave ya pagó, se anota, para que el mismo QR no valga después sin señal. Al aceptar se anota la llave, y después se cobra. Con señal va en el mismo orden, para que un QR no pague dos ventas.
4. **Al volver la señal, lo cobra solo,** con la app abierta o cerrada. Se lo manda al relayer, que paga la comisión de la red. Si después el contrato dice que falta por cobrar, lo manda el teléfono desde una cuenta nueva, de un solo uso, que recibe XLM de Friendbot. El comercio no firma ni paga nada. Está cobrado cuando el contrato lo dice y se ve su transacción. Hasta entonces es una promesa, y no se suma con las ventas.
5. **Si este teléfono no lo consigue, lo puede cobrar otro.** El QR sigue en la pantalla hasta que se cobra, y otro teléfono con RAÍZ y señal lo puede mandar. Va por los mismos dos caminos, así que a quien ayuda no le cuesta nada. El dinero le llega al comercio del sobre, y el teléfono que ayuda no guarda nada. Fuera de la app lo cobra cualquier cuenta con XLM, con [`raiz-relayer redeem`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#cobrar-un-sobre-desde-una-terminal).

Código: [`PocketOpener.kt`](../android/app/src/main/java/com/raiz/app/data/pocket/PocketOpener.kt), [`EnvelopeSigner.kt`](../android/app/src/main/java/com/raiz/app/data/pocket/EnvelopeSigner.kt), [`PocketKeeper.kt`](../android/app/src/main/java/com/raiz/app/data/pocket/PocketKeeper.kt) y las pantallas de [`ui/pocket/`](../android/app/src/main/java/com/raiz/app/ui/pocket), de quien paga; [`EnvelopeReceiver.kt`](../android/app/src/main/java/com/raiz/app/data/pocket/EnvelopeReceiver.kt), [`EnvelopeSettler.kt`](../android/app/src/main/java/com/raiz/app/data/pocket/EnvelopeSettler.kt) y las de [`ui/cobros/`](../android/app/src/main/java/com/raiz/app/ui/cobros), de quien cobra. Lo que tienen que cumplir los dos está en la [especificación](protocol/pocket-envelope-v1.md), y cómo se prueba con dos teléfonos, en [checklist-offline.md](checklist-offline.md).

### Invitación y credencial

1. Una persona con una llave `invites` genera los códigos en su equipo, para un territorio y con fecha de vencimiento. Al relayer le manda solo los hashes.
2. Esa persona entrega cada código a un residente, por fuera de RAÍZ. Comprobar que de verdad reside ahí es cosa suya.
3. El residente escribe el código en la app. La app comprueba que esté bien escrito y lo manda al relayer con la dirección de la wallet.
4. El relayer comprueba que el código existe y sigue valiendo, y firma `Governance.issue_credential` con la cuenta del operador.
5. La app lee la credencial en Governance. Desde ese momento la persona puede proponer, y votar lo que se proponga después.

El código es al portador: lo puede usar quien lo tenga, y no prueba quién controla la dirección. Una dirección solo tiene una credencial, en un solo territorio. En un territorio con admin propio el contrato rechaza al relayer, y las credenciales las firma ese admin. Para revocar hace falta una llave `credentials`; los votos ya emitidos siguen contando.

Formato del código: [invite-code.md](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/invite-code.md) del relayer. Código de la app: [`InviteCode.kt`](../android/app/src/main/java/com/raiz/app/data/invite/InviteCode.kt) y [`ui/invite/`](../android/app/src/main/java/com/raiz/app/ui/invite).

### Propuesta, voto y ejecución

1. Un residente crea una propuesta con una descripción, un monto, un destinatario y un plazo de 3 a 14 días. Governance guarda cuántos residentes tenía el territorio en ese momento: ese es el censo de la propuesta.
2. Los residentes votan una vez por dirección. El voto es público. Una credencial emitida después de la propuesta no vota en ella.
3. Cuando vence el plazo, cualquiera puede pedir la ejecución al Treasury. Este hace el recuento en Governance: la propuesta pasa si votó al menos el 30 % del censo y hubo más votos a favor que en contra.
4. Si pasó, el Treasury rescata lo que el territorio tuviera invertido, paga el monto al destinatario, registra la ejecución y publica `execution_v2`. Todo va en una sola transacción.
5. Si el fondo no alcanza, la ejecución falla y nada cambia. Se puede volver a intentar más adelante.

No hay forma de anular una propuesta. Los casos límite, como los votos en el mismo ledger en que se crea la propuesta, están en [contracts/limits.md](contracts/limits.md#governance).

### Registro y baja de comercio

1. La app enseña el [consentimiento](consent/README.md) y no deja seguir sin aceptarlo.
2. La persona da la categoría, el territorio, la posición y, si quiere, un nombre. La app redondea la posición a la milésima de grado, una celda de unos 111 m de lado en latitud.
3. La app manda esos datos al relayer con el hash del consentimiento. La dirección es la de la wallet del teléfono.
4. El relayer comprueba que ese consentimiento está en su lista y que el territorio existe, y firma `Pool.register_merchant` con la cuenta del operador.
5. Desde entonces se le puede pagar. El evento `merchant_registered` no lleva el nombre, pero cualquiera lo lee en el Pool.

Para darse de baja, el comercio se lo pide a quien opera el territorio, que usa una llave `registry`. El contrato también acepta la baja firmada por el propio comercio, aunque la app no la ofrece. Un comercio dado de baja no puede cobrar. Lo que ya se publicó en la cadena no se borra.

Código: [`ui/become_merchant/`](../android/app/src/main/java/com/raiz/app/ui/become_merchant) y [`GeoCell.kt`](../android/app/src/main/java/com/raiz/app/data/model/v2/GeoCell.kt). Para montar un territorio entero, con sus comercios y residentes: [onboarding-territorio.md](onboarding-territorio.md).

## Dónde sigue

- [limits.md](limits.md): lo que RAÍZ no garantiza.
- [contracts/](contracts/README.md): cada función, evento, error y clave de los contratos.
- [ttl.md](ttl.md): cómo se mantienen vivos los contratos y cuánto cuesta.
- [deployment.md](deployment.md): del commit al despliegue, y cómo comprobarlo.
- [gateway.md](gateway.md): cómo cobrar pagos sin señal y revisar los teléfonos sin depender del servidor de RAÍZ.
