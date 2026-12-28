> **Esto es una copia.** Es la [API de raiz-relayer](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/api.md), versión 0.6.0 (`v0.6.0`, commit `f68d3a1`). Los enlaces a otros documentos del relayer llevan a ese mismo commit. La escribe `scripts/pin_relayer_docs.py`: no se edita a mano.

# API de raiz-relayer

> **Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

La API HTTP de la versión 0.6.0: rutas, respuestas, errores, idempotencia y cupos. Quien integra la
app Android tiene además [`docs/SESION_B_APP.md`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/SESION_B_APP.md), con lo que afecta al
código Kotlin.

| Ruta | Credenciales | Qué hace |
|---|---|---|
| [`GET /v1/live`](#get-v1live-público-sin-red) | ninguna | Dice que el proceso está vivo. No toca la red |
| [`GET /v1/health`](#get-v1health-público-cache-10-s) | ninguna | Estado del relayer y de su cuenta en la red |
| [`GET /v1/events`](#get-v1events-público-sin-red) | ninguna | Los pagos y las ejecuciones indexados, con los tramos en los que puede faltar algo |
| [`GET /v1/metrics/contribution`](#get-v1metricscontribution-público-sin-red) | ninguna | La métrica del aporte en un tramo de ledgers: los pagos, los que llevaban el aporte encendido y la proporción. Solo con un despliegue v2 |
| [`POST /v1/register-merchant`](#post-v1register-merchant--poolregister_merchantmerchantdata) | ninguna | Registra un comercio en un barrio. Con un despliegue de esquema 2, [otro cuerpo](#post-v1register-merchant--poolregister_merchantmerchant-territory_id-name-category-lat_e3-lng_e3-consent-esquema-2): territorio, coordenadas en milésimas y consentimiento |
| [`POST /v1/invites/redeem`](#post-v1invitesredeem--mint_resident-esquema-1-o-issue_credential-esquema-2) | el código de invitación | Emite la credencial de residente |
| [`POST /v1/mint-resident`](#post-v1mint-resident-retirado-en-la-040) | — | Retirado: responde siempre `403 INVITE_REQUIRED` |
| [`POST /v1/faucet`](#post-v1faucet--20-unidades-del-activo-del-faucet-faucet_amount_stroops) | ninguna | Envía 20 unidades del activo del faucet (con el esquema 1, el USDC de Blend en testnet) a una cuenta |
| [`POST /v1/pockets/:id/receipts`](#post-v1pocketsidreceipts--los-recibos-de-un-bolsillo-esquema-2) | ninguna | Comprueba la atestación de las llaves de un bolsillo y firma sus recibos, para el pago diferido. Solo con un despliegue de esquema 2 que tenga `pocket` y la clave de los recibos |
| [`POST /v1/envelopes`](#post-v1envelopes--cobrar-un-sobre-esquema-2) | ninguna: vale la firma del sobre | Cobra un sobre del pago diferido y paga la comisión. Solo con un despliegue de esquema 2 que tenga `pocket` |
| [`POST /v1/vault/deposit` y `POST /v1/vault/redeem`](#post-v1vaultdeposit-y-post-v1vaultredeem-extensión-fuera-del-sow) | ninguna | Mueven el fondo ocioso de un barrio entre líquido y Blend. Apagadas por defecto desde la 0.5.0 (`VAULT_ENDPOINTS_ENABLED`) |
| [`POST /v1/operator/invites`, `GET /v1/operator/invites` y `POST /v1/operator/invites/revoke`](#rutas-del-operador-firmadas) | firma del operador | Emiten, consultan y revocan invitaciones |
| [`POST /v1/operator/territories`](#post-v1operatorterritories--poolregister_territoryid-name-esquema-2) | firma del operador (llave `registry`) | Da de alta un territorio en el Pool de v2. Solo con un despliegue de esquema 2 |
| [`POST /v1/operator/merchants/deregister`](#post-v1operatormerchantsderegister--poolderegister_merchantcaller-merchant-esquema-2) | firma del operador (llave `registry`) | Da de baja un comercio del Pool de v2. Solo con un despliegue de esquema 2. La baja que pide el propio comercio no pasa por el relayer |
| [`POST /v1/operator/credentials/revoke`](#post-v1operatorcredentialsrevoke--governancerevoke_credentialissuer-resident-esquema-2) | firma del operador (llave `credentials`) | Revoca la credencial de residente de una dirección en Governance de v2. Solo con un despliegue de esquema 2 |

**CORS solo en tres lecturas, y solo con un despliegue v2.** `GET /v1/events`,
`GET /v1/metrics/contribution` y `GET /v1/health` llevan `Access-Control-Allow-Origin: *`: una
página de otro origen, como el panel de la métrica, puede leerlas desde el navegador. Ninguna otra
ruta lleva cabeceras `Access-Control-*` ([CORS](#cors-de-las-lecturas-públicas)). Con un archivo
de despliegue v1, como en la 0.4.0, ninguna.

## Endpoints

Base: `/v1`. Todos JSON (`content-type: application/json`), body ≤ 8 KB (64 KB en las rutas del
operador y 192 KB en la de los recibos).

**Sin autenticación para la app:** ningún endpoint de la app pide credenciales (no hay API key).
Las únicas rutas con credenciales son las del operador, `/v1/operator/*`: van
[firmadas](#rutas-del-operador-firmadas) y sin una firma válida responden `401`.
Todas las rutas —también `GET /v1/live`, `GET /v1/health`, `GET /v1/events`, las del operador y las inexistentes: un
404 cuenta— están bajo el limitador por IP y minuto, y los `POST` de la app, menos los del pago
diferido, tienen además sus [cupos](#límites-y-cupos). Queda fuera lo que no llega a ser una
petición: lo que el servidor HTTP de Node corta por no ser HTTP válido (línea de petición o cabeceras mal formadas, más de 16 KiB de
cabeceras, HTTP/1.1 sin `Host`, un `CONNECT`) y lo que llega mientras el proceso se cierra. Eso no
cuenta en el cupo, sale sin el sobre de error y sin línea de log, y la conexión se cierra.

**Idempotencia (opcional, durable):** header `idempotency-key` (≤ 64 chars). Cada operación que
pasa la validación y los preflights queda registrada como una tarea en la base de datos
([diario de tareas](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#diario-de-tareas)), y reintentar con la misma key devuelve **lo que pasó con
esa tarea**, no una ejecución nueva:

| La tarea… | Reintento con la misma key |
|---|---|
| se aplicó | la misma respuesta `200`, durante 24 h (`IDEMPOTENCY_TTL_MS`) contadas desde que terminó |
| está corriendo en este proceso | espera la misma promesa (no se firma dos veces) |
| dejó un sobre firmado del que aún no se sabe el resultado | el relayer le pregunta a la red y responde lo que pasó: el `200` con ese hash si se aplicó, `502 TX_FAILED` si se aplicó con fallo, `503 TX_EXPIRED` si caducó sin aplicarse y, si sigue sin saberse, `503 TX_TIMEOUT` con el **mismo** `details.txHash`. Nunca re-firma |
| falló de forma definitiva y no dejó nada en vuelo | la key queda libre: la operación se ejecuta de nuevo |
| no se pudo determinar | `503 TX_OUTCOME_UNKNOWN`, no reintentable, hasta que quien opera la cierre ([runbook](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#runbook-una-tarea-en-revisión)) |

Misma key con body distinto → `422 IDEMPOTENCY_MISMATCH`. La key vale por endpoint. Todo esto sale
de la base y no de la memoria: vale igual después de un reinicio, de un redeploy o de un `SIGKILL`.

Un error deja la key libre (un `RPC_UNREACHABLE`, un `RATE_LIMITED`, un `TX_FAILED`… se pueden
reintentar con la misma key y vuelven a ejecutarse), **salvo cuando hay un sobre firmado cuyo
resultado no se conoce**. Ahí la respuesta es siempre `503 TX_TIMEOUT` con `details.txHash`, diga lo
que diga el error que cortó la petición: el envelope puede aplicarse todavía, y re-firmar con una
secuencia nueva sería doble gasto (p. ej. dos `deposit_idle_to_vault`). La app debe reintentar **con
la misma key** al cabo de unos segundos —recibirá lo que pasó en la cadena— o consultar ese hash
(RPC `getTransaction`); nunca repetir la operación con una key nueva. Un `TX_TIMEOUT` con
`txHash: null` significa que no salió nada y sí es seguro reintentar: la cola venció antes de
firmar, o (`details.stage: "pending"`) el relayer espera el resultado del sobre de otra operación y
no firma ninguno más hasta tenerlo.

Sin `idempotency-key` la tarea se registra igual —el diario es lo que impide el doble envío— pero
el cliente no tiene con qué preguntar por ella: tras un `TX_TIMEOUT` con hash solo le queda consultar
el hash.

`POST /v1/invites/redeem` no lee esta cabecera: la llave de un canje es el par (código, dirección),
y repetirlo devuelve siempre lo que pasó con ese canje. `POST /v1/operator/territories` tampoco: va
firmada y la firma no cubre la cabecera, así que su llave es el alta misma, el territorio y su nombre
([cómo se reenvía](#post-v1operatorterritories--poolregister_territoryid-name-esquema-2)). Ni
`POST /v1/operator/credentials/revoke`, cuya llave es la credencial que revoca
([cómo se reenvía](#post-v1operatorcredentialsrevoke--governancerevoke_credentialissuer-resident-esquema-2)).
`POST /v1/operator/merchants/deregister` tampoco la lee, y no tiene llave: cada petición es una
baja nueva, y repetir una que ya se aplicó responde `404 MERCHANT_NOT_FOUND`
([cómo se reenvía](#post-v1operatormerchantsderegister--poolderegister_merchantcaller-merchant-esquema-2)).
`POST /v1/envelopes` tampoco: su llave es el sobre, y el mismo devuelve siempre el mismo resultado
([cómo se reenvía](#post-v1envelopes--cobrar-un-sobre-esquema-2)).
Los [recibos de un bolsillo](#post-v1pocketsidreceipts--los-recibos-de-un-bolsillo-esquema-2) no mandan nada a la red: pedirlos otra vez devuelve los mismos.

### Envelope

```jsonc
// éxito
{ "ok": true, "txHash": "<hex64>", "ledger": 4365434, ...extras }
// error (nunca se devuelve el sim.error crudo)
{ "ok": false, "error": { "code": "…", "message": "…(español)", "retryable": false, "details": { … } } }
```

### HTTP ↔ `error.code`

| HTTP | `error.code` | Cuándo |
|---|---|---|
| 400 | `VALIDATION_ERROR` | body inválido (`details` con el campo). Con el esquema 2, también un `latE6` o un `lngE6` en el registro de un comercio, con un mensaje que lo dice |
| 400 | `INVITE_MALFORMED` | el código de invitación no tiene la forma de uno o su símbolo de control no cuadra (un error de tecleo). No se busca ni cuenta como intento |
| 401 | `OPERATOR_UNAUTHORIZED` | una ruta `/v1/operator/*` sin firma válida. Siempre con el mismo mensaje; el motivo va al log |
| 403 | `INVITE_REQUIRED` | `POST /v1/mint-resident`: desde la 0.4.0 la credencial solo se emite canjeando una invitación |
| 403 | `NOT_ISSUING_AUTHORITY` | (esquema 2) Governance `Unauthorized` (#201): el relayer no es la autoridad que emite y revoca las credenciales de ese territorio. `details.reason` dice por qué: `territory_admin` (el territorio tiene admin propio, y emite y revoca él) o `operator_changed` (el operador de Governance ya no es la cuenta del relayer: está mal configurado, y va al log como error). En el canje y en la revocación lo detecta la lectura previa: no se gasta el código ni se firma nada. No reintentable |
| 404 | `INVITE_NOT_FOUND` | código bien formado que nadie emitió |
| 404 | `BARRIO_NOT_FOUND` | Pool #6 |
| 404 | `BARRIO_ADMIN_NOT_SET` | Governance #4 |
| 404 | `ACCOUNT_NOT_FOUND` | faucet a G… sin crear (Horizon 404 / SAC #6) → "usa friendbot primero"; faucet a C… cuyo contrato no está desplegado |
| 404 | `NOT_FOUND` | ruta inexistente (o `/v1/vault/*` con `VAULT_ENDPOINTS_ENABLED=false`, o `/v1/operator/territories`, `/v1/operator/merchants/deregister` y `/v1/operator/credentials/revoke` con el esquema 1). Con el esquema 2 y `CONSENT_HASHES` vacía, también `POST /v1/register-merchant`, con un mensaje propio: el registro de comercios está apagado |
| 404 | `TERRITORY_NOT_FOUND` | (esquema 2) Pool `TerritoryNotFound` (#102): el territorio no existe. En el registro de un comercio lo dice la lectura previa `get_territory`, sin firmar nada; en el canje, la misma lectura (el territorio de la invitación no está en el Pool), y el código no se gasta |
| 404 | `MERCHANT_NOT_FOUND` | (esquema 2) Pool `MerchantNotFound` (#104): el comercio no está registrado. En la baja lo dice la lectura previa `get_merchant`, sin firmar nada; en un reenvío de la baja es la señal de que [ya estaba hecha](#post-v1operatormerchantsderegister--poolderegister_merchantcaller-merchant-esquema-2). Al cobrar un sobre, el comercio al que paga no está registrado |
| 404 | `NOT_A_RESIDENT` | (esquema 2) Governance `NotAResident` (#203): la dirección no tiene credencial, o la tiene de otro territorio. En la revocación, la lectura previa `get_credential`: no hay nada que revocar (`details.resident`) |
| 404 | `POCKET_NOT_FOUND` | (esquema 2) `pocket` `PocketNotFound` (#601): no hay ningún bolsillo con ese identificador. Si se acaba de abrir, el RPC puede tardar unos segundos en verlo. También, si el sobre que se quiere cobrar es de otro contrato `pocket` |
| 409 | `ALREADY_RESIDENT` | Governance #5 (en v2, `AlreadyResident`, #202): la dirección ya tiene credencial. En el canje lo detecta la lectura previa, y el código no se gasta |
| 409 | `MERCHANT_EXISTS` | preflight `get_merchant`: ya registrado, no se sobrescribe. En v2 también Pool `MerchantExists` (#105); para cambiar los datos de un comercio hay que darlo de baja y registrarlo otra vez |
| 409 | `TERRITORY_EXISTS` | (esquema 2) el territorio ya está registrado: la lectura previa `get_territory` en el alta, o Pool `TerritoryExists` (#103). En un reenvío del alta es la señal de que [ya estaba](#post-v1operatorterritories--poolregister_territoryid-name-esquema-2) |
| 409 | `INVITE_ALREADY_REDEEMED` | el código ya lo canjeó otra dirección |
| 409 | `INVITE_IN_USE` | otra dirección lo está canjeando ahora mismo. **Reintentable**: si ese canje no se completa, el código vuelve a quedar libre |
| 409 | `INVITE_ALREADY_ISSUED` | (operador) alguno de los hashes del lote ya estaba emitido; no se emite ninguno (`details.alreadyIssued`) |
| 409 | `ENVELOPE_CONFLICT` | (esquema 2) `pocket` `KeyUsed` (#608): la llave de ese sobre ya pagó otro. `details.paidDigest` es el digest del que se pagó. Definitivo |
| 410 | `INVITE_REVOKED` | el operador revocó el código |
| 410 | `INVITE_EXPIRED` | el código venció |
| 410 | `INVITE_ISSUER_RETIRED` | se retiró la llave del operador que lo emitió |
| 410 | `ENVELOPE_EXPIRED` | (esquema 2) `pocket` `RedeemExpired` (#610): pasó el plazo para cobrar los sobres de ese bolsillo sin que nadie cobrara este. Definitivo |
| 413 | `PAYLOAD_TOO_LARGE` | body > 8 KB (> 64 KB en las rutas del operador, > 192 KB en la de los recibos) |
| 422 | `NO_TRUSTLINE` | G… sin trustline al activo del faucet (preflight Horizon / `op_no_trust` / SAC #13). El mensaje nombra el activo (`USDC`, `EURC`…) |
| 422 | `TRUSTLINE_DEAUTHORIZED` | SAC #11 / `op_not_authorized`: la trustline al activo del faucet está desautorizada |
| 422 | `IDEMPOTENCY_MISMATCH` | misma `idempotency-key`, body distinto |
| 422 | `CONSENT_NOT_ALLOWED` | (esquema 2) `POST /v1/register-merchant`: el `consent` no está en la lista `CONSENT_HASHES` del relayer (`details.consent`). No se lee la cadena, no se gasta cupo y no se firma nada |
| 422 | `ATTESTATION_REJECTED` | (esquema 2) la atestación de las llaves de un bolsillo no vale, y no se firma ningún recibo. `details.reasons` lleva los [motivos](#post-v1pocketsidreceipts--los-recibos-de-un-bolsillo-esquema-2), separados por comas, y `details.keyIndex`, la llave, si el problema es de una |
| 422 | `ENVELOPE_REJECTED` | (esquema 2) el sobre no vale para ese bolsillo. `details.reason` dice [por qué](#post-v1envelopes--cobrar-un-sobre-esquema-2). Definitivo |
| 422 | `CONTRACT_ERROR` | otro error de contrato; `details.contract`, `details.contractCode`, `details.name?` ([con el esquema 2](#errores-de-los-contratos-de-v2)) |
| 429 | `RATE_LIMITED` | `details.retryAfterSeconds` + header **`Retry-After`**. En los cupos de los `POST`, `details.limit` (y el mensaje) dicen cuál se agotó: `… de esta red/IP` (el diario de tu IP), `… global` (el diario de todos), `faucet por address`, `canjes rechazados desde esta red/IP` o `cobros fallidos de esa llave` |
| 502 | `UNAUTHORIZED_ADMIN` | El relayer no puede actuar como admin (mal configurado): #3 en Pool/Governance/adapter (esquema 1), o la red rechaza su firma (`txBadAuth` / `opBadAuth`) porque la clave del relayer (`RELAYER_SIGNER_SECRET`) no está autorizada para firmar por la cuenta firmante (`details.txResult`, `details.admin` —la cuenta firmante: en v2, la del operador—, `details.signer`) → [rotación](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#runbook-rotación-de-la-clave-del-admin) |
| 502 | `TX_FAILED` | tx aplicada con fallo; `details.txResult` |
| 503 | `FAUCET_EMPTY` | saldo del activo del faucet en la cuenta firmante < monto (`details.signerAssetStroops`, `details.amountStroops`) → [runbook](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#runbook-re-fondear-el-faucet) |
| 503 | `RPC_UNREACHABLE` | RPC/Horizon caídos o sin responder a tiempo (`/v1/health` corta a los 8 s; cada request al RPC a los `RPC_REQUEST_TIMEOUT_MS`). En `/v1/health`, `details.reason` dice por qué ([tabla](#get-v1health-público-cache-10-s)) |
| 503 | `REVOCATION_LIST_UNAVAILABLE` | (esquema 2) no se pudo descargar la lista de llaves revocadas de Google. Sin ella no se firma ningún recibo nuevo |
| 503 | `QUEUE_FULL` | cola > `QUEUE_CAP` (20) |
| 503 | `RESTORE_REQUIRED` | TTL vencido en entradas de Blend (vault) |
| 503 | `TX_TIMEOUT` | Hay un envelope firmado del que todavía no se sabe el resultado; `details.txHash` — **puede aplicarse después**. Reintentar con la misma `idempotency-key` devuelve lo que pasó en la cadena y nunca re-firma. Con `txHash: null` no salió nada: la cola venció antes de firmar, o (`details.stage: "pending"`) el relayer espera el resultado del sobre de otra operación |
| 503 | `TX_EXPIRED` | El envelope caducó sin aplicarse (`details.txHash`): no pasó nada en la cadena. Reintentable, también con la misma key |
| 503 | `TX_OUTCOME_UNKNOWN` | No se pudo determinar si el envelope se aplicó (`details.txHash`, `details.jobId`). **No reintentable**: la tarea queda en revisión hasta que quien opera la cierre ([runbook](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#runbook-una-tarea-en-revisión)) |
| 503 | `RELAYER_RESTARTED` | El relayer se reinició antes de firmar nada por esa operación. Es el código con el que la tarea queda anotada en el diario (`jobs list`); hoy ninguna respuesta HTTP lo lleva, porque su key queda libre y el reintento se ejecuta de nuevo |
| 500 | `INTERNAL` | error no clasificado, o relayer mal desplegado: la cuenta firmante no existe en la red (`details.signerAccount`), o `RPC_URL` es de otra red que `NETWORK` (`details.reason: "network_mismatch"`) |

`retryable: true` solo en `RATE_LIMITED`, `RPC_UNREACHABLE`, `QUEUE_FULL`, `TX_TIMEOUT`, `RESTORE_REQUIRED`,
`TX_EXPIRED`, `RELAYER_RESTARTED`, `INVITE_IN_USE` y `REVOCATION_LIST_UNAVAILABLE`. `TX_OUTCOME_UNKNOWN` es un 503 **no** reintentable: no se sabe
si se aplicó, y repetir la operación podría ejecutarla dos veces.

Los mensajes que hablan del activo del faucet (`NO_TRUSTLINE`, `TRUSTLINE_DEAUTHORIZED` y
`FAUCET_EMPTY`) nombran el de la configuración: `USDC` con el esquema 1, el código de `asset` con
el 2. Al cobrar un sobre, `NO_TRUSTLINE` es que la cuenta del comercio no existe o no tiene
trustline, y `TRUSTLINE_DEAUTHORIZED`, que el emisor congeló su saldo, el de los bolsillos o el del
Pool. Desde la 0.5.0 los que hablan de la cuenta que firma dicen "cuenta firmante" (el admin en v1,
el operador en v2). El código de error no cambia: la app decide por el código, no por el texto.

### Errores de los contratos de v2

Con un despliegue de esquema 2, el número de un `Error(Contract, #N)` se lee según el contrato que
lo devolvió. Quién lo devolvió se decide como siempre: por los eventos de diagnóstico de la
simulación, su log y, si no, el contrato invocado. Qué nombre tiene ese número en ese contrato lo
dice [`config/vectors/errors.json`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/config/vectors/errors.json), la copia exacta de
`contracts/vectors/errors.json` del monorepo; del nombre salen el código y el mensaje del relayer.
`details` lleva `contract`, `contractCode`, `contractId` y `name`. Con el esquema 1 se usan las
tablas de v1 de siempre, y los errores del SAC del activo son los mismos con los dos esquemas.

| Contrato | Error (#) | `error.code` |
|---|---|---|
| Pool | `TerritoryNotFound` (102) | `TERRITORY_NOT_FOUND` (404) |
| Pool | `TerritoryExists` (103) | `TERRITORY_EXISTS` (409) |
| Pool | `MerchantNotFound` (104) | `MERCHANT_NOT_FOUND` (404) |
| Pool | `MerchantExists` (105) | `MERCHANT_EXISTS` (409) |
| Pool | `Unauthorized` (101), `InvalidAmount` (106), `InvalidName` (107), `InvalidCoordinates` (108), `ConsentRequired` (109), `InsufficientLiquidity` (110), `InvalidBps` (111), `InvalidPage` (112), `InvalidOperator` (113), `NotAContract` (114) | `CONTRACT_ERROR` (422) |
| Governance | `Unauthorized` (201) | `NOT_ISSUING_AUTHORITY` (403) |
| Governance | `AlreadyResident` (202) | `ALREADY_RESIDENT` (409) |
| Governance | `NotAResident` (203) | `NOT_A_RESIDENT` (404) |
| Governance | `NotEligible` (204), `ProposalNotFound` (205), `InvalidDuration` (206), `InvalidAmount` (207), `AlreadyVoted` (208), `ProposalClosed` (209), `ProposalNotActive` (210), `InvalidOperator` (211), `NotAContract` (212) | `CONTRACT_ERROR` (422) |
| Treasury | `ProposalNotPassed` (301), `NotAContract` (302) | `CONTRACT_ERROR` (422) |
| Rewards | `Unauthorized` (401), `RewardNotFound` (402), `InsufficientPoints` (403), `OutOfStock` (404), `RedemptionNotFound` (405), `AlreadyClaimed` (406), `InvalidParams` (407), `InvalidOperator` (408), `NotAContract` (409) | `CONTRACT_ERROR` (422) |
| yield_adapter | `InvalidAmount` (501), `InsufficientShares` (502), `NotAContract` (503) | `CONTRACT_ERROR` (422) |
| pocket | `PocketNotFound` (601) | `POCKET_NOT_FOUND` (404) |
| pocket | `KeyUsed` (608) | `ENVELOPE_CONFLICT` (409) |
| pocket | `RedeemExpired` (610) | `ENVELOPE_EXPIRED` (410) |
| pocket | `InvalidAmount` (604), `KeyNotFound` (607), `AmountOverCap` (609) | `ENVELOPE_REJECTED` (422) |
| pocket | `PaymentMismatch` (613) | `CONTRACT_ERROR` (422) |

`pocket` se despliega aparte y sus errores no están en ese archivo: los que usa el relayer están en
`src/errors.ts`.

- **Siempre con el contrato.** Los números de v2 no se repiten entre contratos, pero el relayer no
  traduce un número sin saber de qué contrato viene: un número que ese contrato no tiene —o uno de
  un contrato que el relayer no conoce, como el pool de Blend— sale como `CONTRACT_ERROR` con
  `details.contractCode` y sin `details.name`.
- **Dos diferencias con v1.** `Unauthorized` no es `UNAUTHORIZED_ADMIN`: el del Pool y el de
  Rewards son `CONTRACT_ERROR`, y el de Governance, que solo sale de emitir o revocar una credencial
  sin ser la autoridad de su territorio, `NOT_ISSUING_AUTHORITY`. Y `ProposalNotFound` es
  `CONTRACT_ERROR` y no `NOT_FOUND`, que queda para las rutas que no existen.
- **Sin la tabla no arranca.** Con el esquema 2 el relayer lee y comprueba el archivo al arrancar
  (su SHA-256 va en `src/errorVectors.ts`): si falta o es otro, no arranca y lo dice. Los mensajes
  de cada nombre están en `V2_CONTRACT_ERRORS` (`src/errors.ts`).

### `GET /v1/live` (público, sin red)

```jsonc
200 { "ok": true, "uptimeSeconds": 123 }
```

**Liveness**: "el proceso responde". No consulta Stellar, no tiene caché y nunca devuelve 503.
Es lo que sondean el `[[http_service.checks]]` de `fly.toml` y el `HEALTHCHECK` del Dockerfile.
**No lo use la app** como feature-flag: no dice nada del estado de la red.

### `GET /v1/health` (público, cache 10 s)

```jsonc
// Con un archivo de despliegue v1 (esquema 1)
200 { "ok": true, "network": "testnet", "deploymentsSchema": 1, "protocolVersion": 30, "protocolVerified": true,
      "admin": "GBLS7PL5…", "signerAccount": "GBLS7PL5…", "signer": "GB42NCO6…", "signerAuthorized": true,
      "contracts": { "pool": "…", "governance": "…", "treasury": "…", "rewards": "…", "yield_adapter": "…", "usdc_sac": "CAQCFVLO…" },
      "asset": { "contract": "CAQCFVLO…", "code": "USDC", "issuer": "GATALTGT…" }, "blendPool": "…",
      "faucet": { "enabled": true, "amountStroops": "200000000", "signerAssetStroops": "3412750000",
                  "adminUsdcStroops": "3412750000", "remainingToday": 50 },
      "limits": { "faucetPerAddressMinutes": 10, "faucetDaily": 50, "registerDaily": 20, "mintDaily": 20, "vaultDaily": 20,
                  "faucetPerIpDaily": 10, "registerPerIpDaily": 10, "vaultPerIpDaily": 20, "redeemFailuresPerIpPerHour": 10 },
      "vaultEndpoints": false, "queue": { "pending": 0 }, "jobs": { "inFlight": 0, "needsReview": 0 },
      "invites": { "enabled": true, "audience": "testnet:GBLS7PL5…", "rejected": { "malformed": 0, "unknown": 0 } },
      "audit": { "count": 42, "head": "<hex64>" },
      "events": { "enabled": true, "throughLedger": 6155229, "gaps": 0 },
      "version": "0.6.0", "uptimeSeconds": 123 }

// Con un archivo de despliegue v2 (esquema 2): lo que cambia
200 { …, "deploymentsSchema": 2, "release": "v0.5.0-alpha.1",
      "admin": "<cuenta admin>", "signerAccount": "<cuenta del operador>", "signer": "G…", "signerAuthorized": true,
      "contracts": { "pool": "C…", "governance": "C…", "treasury": "C…", "rewards": "C…", "yield_adapter": "C…" },
      "asset": { "contract": "C…", "code": "USDC", "issuer": "G…" }, "blendPool": "C…",
      "pocket": { "contract": "C…", "receiptKey": "G…" },
      "faucet": { "enabled": true, "amountStroops": "200000000", "signerAssetStroops": "…", "remainingToday": 50 },
      "invites": { …, "audience": "testnet:<cuenta del operador>", … },
      "events": { "enabled": true, "throughLedger": 6155229, "gaps": 0 }, … }

503 { "ok": false, "error": { "code": "RPC_UNREACHABLE", "message": "…", "retryable": true,
                              "details": { "stage": "networkInfo", "reason": "network" } } }
```

**Feature-flag** de la app: `ok` (relayer + Stellar operativos), `faucet.enabled` y
`vaultEndpoints` para mostrar u ocultar botones. Devuelve **503 `RPC_UNREACHABLE` cuando RPC/Horizon
fallan o tardan más de 8 s** (el error no se cachea; el siguiente GET reintenta). Por eso el proxy
NO sondea esta ruta: una caída de Stellar debe verse como `ok:false`, no como "relayer muerto".

**Cómo lee la red** (desde la 0.3.1). Con dos llamadas al RPC cuya respuesta es JSON plano,
`getHealth` y `getNetwork`, más la cuenta firmante en Horizon. A propósito **no** usa
`getLatestLedger`: el SDK decodifica ahí la cabecera y los metadatos del ledger, y un SDK anterior
al protocolo de la red lanza al encontrar un tipo que no conoce. Así dejó de responder este endpoint
cuando testnet pasó al Protocolo 30 ([incidente](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/incidente_health_protocolo30.md)).
Cuando la lectura de red falla, `details.reason` dice por qué, sin texto crudo de la red (ese va al
log):

| `details.reason` | HTTP · `code` | Qué pasó | Qué hacer |
|---|---|---|---|
| `network` | 503 · `RPC_UNREACHABLE` | El RPC no contestó: red, timeout o HTTP ≠ 2xx | Esperar; si dura, revisar `RPC_URL` y el estado del proveedor |
| `rpc_error` | 503 · `RPC_UNREACHABLE` | Contestó con un error JSON-RPC o no se declara `healthy` (nodo atrasado o arrancando) | Esperar; el log lleva el código y el mensaje del nodo |
| `unexpected_response` | 503 · `RPC_UNREACHABLE` | Contestó algo que esta versión no entiende | No se arregla sola: correr `npm run sonda` y actualizar el relayer |
| `network_mismatch` | 500 · `INTERNAL` | `RPC_URL` pertenece a otra red que `NETWORK` | Corregir el despliegue: en esa red todas las firmas serían inválidas |

Un fallo de Horizon llega como `details.stage: "horizon.loadAccount"`, sin `reason`.

`protocolVerified` dice si esta versión está **verificada** contra el protocolo que anuncia la red
(`VERIFIED_PROTOCOL` en `src/stellar/reads.ts`; hoy, 30). `false` no apaga nada —`ok` sigue en
`true`, porque la mayoría de los upgrades no rompe a los clientes— pero avisa a quien opera, también
con una línea `warn` en el log por cada protocolo nuevo, de que toca correr [la sonda](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/README.md#tests) y,
si falla, actualizar `@stellar/stellar-sdk`. La app no usa este campo.

`limits` son los cupos configurados (no lo que queda): los tres `*PerIpDaily` son los diarios por
IP, y `redeemFailuresPerIpPerHour`, los canjes de invitación rechazados que se le admiten a una IP
en una hora. `mintPerIpDaily` salió en la 0.4.0, con el endpoint que acotaba; `mintDaily` son ahora
las credenciales que se emiten al día, por canje. Todos sus valores son **enteros**, y así deben
seguir: la app los lee como `Map<String, Int>` (admite claves nuevas y que falte alguna, no otros
tipos). `faucet.remainingToday` es lo que queda hoy del cupo **global** del faucet.

`invites` y `audit` son para quien opera (la app no los usa). `invites.enabled` dice si hay alguna
llave de operador activa: sin ninguna no se emiten códigos y los ya emitidos no se canjean.
`invites.audience` es la audiencia que el operador firma en cada petición: la red y la cuenta por
la que firma el relayer (`signerAccount`, no la clave de `signer`). `invites.rejected` cuenta, desde que arrancó el proceso, los canjes rechazados que no
dejan evento de auditoría: códigos mal formados y códigos que nadie emitió. `audit` es el punto de
control del [registro de auditoría](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#auditoría): cuántos eventos tiene y el hash del último. Quien
lo guarde fuera puede comprobar más tarde que nadie recortó ni reescribió la cadena.

`jobs` cuenta las tareas abiertas del [diario](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#diario-de-tareas) (para quien opera; la app no usa
este campo): `inFlight`, las que tienen un sobre firmado del que aún no se sabe el resultado —lo
normal es 0, o 1 durante unos segundos—, y `needsReview`, las que el relayer no pudo determinar.
**`needsReview` distinto de cero pide una persona** ([runbook](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#runbook-una-tarea-en-revisión)). Se
leen de la base en cada llamada, sin caché y sin red.

`events` resume el [índice de eventos](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#índice-de-eventos) (para quien opera; la app no usa este
campo): `enabled` dice si este proceso lo está leyendo (`EVENT_INDEX_ENABLED`); `throughLedger`,
hasta qué ledger están leídas todas las fuentes —`null` mientras alguna no haya leído nada—; y
`gaps`, cuántos tramos hay anotados en los que puede faltar algo. Con el índice encendido,
`throughLedger` sube cada pocos segundos: **si se queda quieto, el índice no está leyendo**
([qué mirar](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#cuando-una-fuente-se-detiene)). El detalle está en
[`GET /v1/events`](#get-v1events-público-sin-red). Se lee de la base en cada llamada, sin caché.

**Qué despliegue lee** (para quien opera): `deploymentsSchema` es el esquema del
[archivo de despliegue](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/deployment.md#el-archivo-de-despliegue-deployments_file), `1` (v1) o `2`
(v2), y `release`, solo con el 2, su tag. `contracts` son los contratos de la configuración: los
cinco y, con el esquema 1, también el del activo (`usdc_sac`), como en la 0.4.0. `asset` es el
activo del faucet, con su contrato, su código y su emisor, y `blendPool`, el pool de Blend del
despliegue (`null` si un archivo v1 no lo trae).

**El pago diferido** (`pocket`, solo con el esquema 2). `contract` es el contrato de los bolsillos y
`receiptKey`, la clave pública con la que este relayer firma los [recibos](#post-v1pocketsidreceipts--los-recibos-de-un-bolsillo-esquema-2).
La app mira las dos antes de abrir un bolsillo: si no son las que trae fijadas, sus recibos no le
sirven. `pocket` es `null` con el pago diferido apagado, y `receiptKey` es `null` si este relayer no
firma recibos. Con `pocket`, el relayer [cobra sobres](#post-v1envelopes--cobrar-un-sobre-esquema-2), firme recibos o no.

**Quién firma** (para quien opera; la app no usa estos campos): `signerAccount` es la **cuenta**
firmante: origen de las transacciones y dueña del saldo del faucet. Con el esquema 1 es el `admin`
del archivo; con el 2, el `operator`. `admin` es la cuenta admin del despliegue: con el esquema 1
coincide con `signerAccount`, como siempre; con el 2 solo se informa, porque el relayer no firma
por ella ni tiene su clave. `signer` es la clave pública con la que firma el relayer —la que deriva
de `RELAYER_SIGNER_SECRET`: la maestra de la cuenta firmante o un firmante suyo— y
`signerAuthorized` dice si esa clave puede firmar por `signerAccount` según el ledger:

| `signerAuthorized` | Significado |
|---|---|
| `true` | `signer` está entre los `signers` de la cuenta con peso suficiente |
| `false` | no lo está: p. ej. se retiró la clave con el relayer en marcha, sin redesplegar. Los POST responden `502 UNAUTHORIZED_ADMIN` |
| `null` | aún no se pudo verificar: Horizon no ha respondido a esa comprobación, ni al arrancar ni después |

Se comprueba [al arrancar](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/deployment.md#verificación-del-firmante-al-arrancar) y se repite con cada lectura de
salud (misma caché de 10 s), así que sigue al ledger aunque los firmantes cambien con el relayer en
marcha. Una comprobación que falla no borra el último resultado verificado. Mira la cuenta en el
ledger, no los contratos: no dice si los contratos reconocen a `signerAccount` como operador
([en medio de una rotación](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#runbook-rotar-la-cuenta-del-operador-v2)).

`faucet.signerAssetStroops` es el saldo del activo de `asset` en la cuenta firmante, y es lo que
decide `faucet.enabled` (saldo ≥ `faucet.amountStroops`). Con el esquema 1 el mismo valor sale
también como `faucet.adminUsdcStroops`, su nombre hasta la 0.4.0, porque la app publicada lo exige;
con el 2 no sale: ahí la cuenta del saldo no es la del admin.

**Lo que cambia en la 0.5.0.** Con el esquema 1 no se quita ningún campo ni cambia de sentido
ninguno: solo se añaden. Con el 2, lo que difiere se dice en la tabla.

| Campo | Qué cambia |
|---|---|
| `deploymentsSchema` | Nuevo: `1` o `2` |
| `release` | Nuevo, solo con el esquema 2: el tag del despliegue |
| `signerAccount` | Nuevo: la cuenta firmante. Con el esquema 1, la misma que `admin` |
| `asset` | Nuevo: `contract`, `code` e `issuer` del activo del faucet |
| `blendPool` | Nuevo: el pool de Blend del despliegue, o `null` |
| `faucet.signerAssetStroops` | Nuevo: el saldo que decide `faucet.enabled`. Sustituye a `faucet.adminUsdcStroops` |
| `faucet.adminUsdcStroops` | Con el esquema 1, igual que antes. Con el 2 no sale |
| `admin` | Con el esquema 1, igual que antes. Con el 2 es la cuenta admin, que ya no es la que firma: solo se informa |
| `signer`, `signerAuthorized` | Se refieren a `signerAccount`. Con el esquema 1 es la misma cuenta de antes |
| `contracts` | Con el esquema 1, igual que antes. Con el 2, los cinco, sin `usdc_sac`: el contrato del activo va en `asset` |
| `invites.audience` | La red y `signerAccount`. Con el esquema 1, el mismo valor de antes |
| `events.throughLedger`, `events.gaps` | Con el esquema 2 cuentan las cuatro fuentes de v2, también las de credenciales, que `GET /v1/events` no sirve |

Fuera del health cambian tres detalles de error: en `FAUCET_EMPTY`, `details.adminUsdcStroops`
pasa a llamarse `details.signerAssetStroops`; en el `INTERNAL` de una cuenta firmante que no existe,
`details.admin` pasa a `details.signerAccount`; y en `UNAUTHORIZED_ADMIN` por una firma rechazada,
`details.admin` conserva su nombre pero lleva la cuenta firmante, que con el esquema 2 es la del
operador.

| | `/v1/live` | `/v1/health` |
|---|---|---|
| Quién la usa | Fly / Docker (proceso vivo) | La app (feature-flag) |
| Toca la red | No | Sí (RPC + Horizon, cache 10 s, tope 8 s) |
| 503 posible | Nunca | Sí, cuando cae Stellar |

### `GET /v1/events` (público, sin red)

Los pagos (`payment`, del Pool) y las ejecuciones de propuestas (`execution`, del Treasury) que el
relayer tiene en su [índice de eventos](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#índice-de-eventos). Son datos que ya están en la cadena:
aquí salen decodificados, y siguen disponibles cuando el RPC, que conserva unos siete días, ya no
los tiene. Responde desde la base, sin ir a la red, así que contesta también cuando Stellar no lo
hace.

Con un archivo de despliegue v1 son los eventos `payment` y `execution` de sus contratos; con uno
v2, los `payment_v2` y `execution_v2` de los contratos v2. Salen con el mismo `kind` y cada evento
dice en `schemaVersion` la versión de su formato, que es lo que decide su `payload` (la tabla de
abajo). Las credenciales de residente que el índice también lee con un despliegue v2
[no salen por aquí](#las-credenciales-no-se-sirven).

```jsonc
GET /v1/events?kind=payment&territoryId=ce4712…0001&limit=100

200 { "ok": true,
      "events": [
        { "id": "00231650…-0000000003", "kind": "payment", "schemaVersion": 1, "contractId": "CD775D33…",
          "ledger": 5393540, "closedAt": 1792991287, "txHash": "41619717…e559", "eventIndex": 3,
          "territoryId": "ce4712…0001",
          "payload": { "merchant": "GA7CDZDQ…", "amount": "7500000", "tip": "150000" } } ],
      "nextAfter": null,
      "throughLedger": 6155229, "complete": true,
      "sources": [ { "kind": "payment", "contractId": "CD775D33…", "schemaVersion": 1, "active": true,
                     "startLedger": 5380000, "lastLedger": 6155229, "updatedAt": 1796799796 } ],
      "gaps": [], "gapCount": 0 }

// Con un despliegue v2, un pago con el aporte encendido
        { "id": "00264359…-0000000001", "kind": "payment", "schemaVersion": 2, "contractId": "CCLFMQ4G…",
          "ledger": 6155100, "closedAt": 1796799150, "txHash": "9f1c07d2…3a07", "eventIndex": 1,
          "territoryId": "32371b84…71c8",
          "payload": { "merchant": "GBO6REG6…", "asset": "CAQCFVLO…", "price": "42000000",
                       "contribution": "840000", "contribute": true } }
```

| Parámetro | Valores | Qué hace |
|---|---|---|
| `kind` | `payment` o `execution` | Solo ese tipo. `sources`, `gaps`, `throughLedger` y `complete` pasan a hablar solo de sus fuentes. Otro valor, también `credential_issued` o `credential_revoked`, es un `400` |
| `territoryId` | 64 caracteres hex | Solo los eventos de ese territorio (en v1, el barrio) |
| `after` | el `id` de un evento | Solo los posteriores a ese, en el orden de la cadena |
| `limit` | de 1 a 200 (por defecto, 100) | Cuántos eventos como mucho |

Los cuatro son opcionales. Un parámetro que no esté en la tabla, o con otro formato, es un
`400 VALIDATION_ERROR`.

**De cada evento:** `id` es el que le da el RPC —19 dígitos con el ledger, la transacción y la
operación, un guion y 10 dígitos con el número del evento— y ordena los eventos como la cadena.
`closedAt` es el cierre de su ledger, en segundos Unix, y `eventIndex`, su posición entre los
eventos de su transacción. `payload` depende del tipo y de la versión de su formato
(`schemaVersion`):

| `kind` | `schemaVersion` | `payload` |
|---|---|---|
| `payment` | 1 | `merchant` (el comercio que cobró), `amount` y `tip` |
| `payment` | 2 | `merchant` (el comercio que cobró), `asset` (el contrato del activo), `price` (lo que recibió el comercio), `contribution` (el aporte al fondo del territorio) y `contribute` (si el interruptor del aporte estaba encendido) |
| `execution` | 1 y 2 | `proposalId`, `amount` y `recipient` (quien recibió los fondos) |

Los montos van en stroops y, como todos los enteros de 64 bits o más (`proposalId` también), en un
string decimal: igual que en el resto de la API. `contribute` es un booleano de JSON, `true` o
`false`. Con el interruptor encendido el aporte puede ser `"0"`: se redondea hacia abajo, y con un
aporte del 2 % un precio de menos de 50 stroops da 0. Quien pagó desembolsó `price` más
`contribution`. Un cliente que no conozca una `schemaVersion` no debe leer su `payload` como el de
otra.

**La dirección de quien pagó no está**, en ninguna de las dos versiones: el evento de v1 la trae y el
relayer no la guarda ni la sirve ([qué guarda](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#qué-guarda)); el de v2 ya no la lleva.
Aparte del contrato que lo emite (`contractId`), ningún evento lleva una dirección que no esté en
sus temas o en sus datos en la cadena.

**Para leerlo todo y seguir al día:** pedir sin `after`; mientras `nextAfter` no sea `null`, repetir
con `after=<nextAfter>`; y más tarde, para ver lo nuevo, repetir con `after` igual al `id` del
último evento recibido. Solo se sirven eventos de ledgers hasta `throughLedger`, que es hasta donde
están leídas **todas** las fuentes de la consulta: lo que una fuente ya tenga de ledgers posteriores
no sale hasta que las demás lleguen ahí. Así, **mientras las fuentes activas de la consulta sean
las mismas**, no se pierde ni se repite ninguno: nunca aparece más tarde un evento con un `id` anterior
a uno ya servido. `throughLedger` es `null` —y `events` viene vacío— mientras alguna fuente no haya
leído nada.

**De un despliegue a otro.** Las fuentes activas son las del archivo de despliegue: con el esquema 2,
las de los contratos v2. Si la base trae fuentes de un despliegue v1 anterior, salen en `sources`
como inactivas y sus eventos se siguen sirviendo, con `schemaVersion: 1`, junto a los de v2.

**Si cambian las fuentes activas, eso deja de valer.** Pasa cuando el relayer arranca con otro
archivo de despliegue (otros contratos), y también cuando vuelve a uno anterior. La fuente que
entra empieza en su `startLedger`, en general una semana atrás; la que vuelve retoma la lectura
donde la dejó. En los dos casos sus eventos de esos ledgers entran con `id` anteriores a los ya
servidos. Quien siga con `after` no los recibe nunca, y la respuesta no lo marca como hueco. Se nota
con lo que ya trae cada respuesta: si cambia el conjunto de fuentes con `active: true` en `sources`
—aparece una (`kind` y `contractId`) que no estaba, o una que estaba con `active: false` pasa a
`true`—, hay que volver a leer desde el principio, sin `after`; lo que ya se tenía llega otra vez
con el mismo `id`.

**¿Está todo?** `sources` dice desde qué ledger responde cada fuente (`startLedger`) y hasta cuál
lleva leído (`lastLedger`). De antes de `startLedger` el índice no tiene nada, y no dice tenerlo.
`complete: true` significa que entre el `startLedger` de cada fuente y `throughLedger` no consta que
falte nada. Si falta, `complete` es `false` y `gaps` trae los tramos, con su motivo:

```jsonc
"complete": false, "gapCount": 1,
"gaps": [ { "kind": "payment", "contractId": "CD775D33…", "fromLedger": 5380000, "toLedger": 6034357,
            "reason": "retention", "detectedAt": 1796799796 } ]
```

`reason` es `retention` (el RPC ya no conservaba esos ledgers cuando el relayer fue a leerlos) o
`undecodable` (en ese ledger hay un evento que esta versión no supo leer); el detalle está en
[Huecos](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#huecos). `gaps` trae como mucho 100, del ledger más antiguo al más reciente, y `gapCount`
es el total. `active: false` en una fuente dice que es de un despliegue anterior: lo que tiene se
sigue sirviendo, y ya no se lee. **Quien use estos datos para dar una cifra debe mirar `complete` y
`sources` antes de presentarla como un total.** Para la proporción de pagos con el aporte encendido
está [`GET /v1/metrics/contribution`](#get-v1metricscontribution-público-sin-red), que ya hace esas
comprobaciones.

#### Las credenciales no se sirven

Con un despliegue v2 el índice lee también las credenciales de residente que emite y revoca
Governance (`credential_issued` y `credential_revoked`), para cruzarlas con los canjes
(`audit reconcile`). **`GET /v1/events` no las sirve**: ni sus eventos, ni sus fuentes en `sources`,
ni sus huecos en `gaps`, y `?kind=` no las acepta. Cada una dice qué dirección es residente de qué
territorio. Están en la cadena, pero servirlas aquí, ya decodificadas, juntas y legibles desde
cualquier web, abarataría hacer el censo de residentes de un territorio. `throughLedger` y `complete`
de esta ruta hablan solo de las fuentes de pagos y ejecuciones; el `events.throughLedger` de
[`/v1/health`](#get-v1health-público-cache-10-s), de todas.

Público, como `/v1/health`, y solo bajo el limitador por IP y minuto. Sin caché: cada llamada lee
la base. Con un despliegue v2 lleva [CORS](#cors-de-las-lecturas-públicas); con uno v1, como en la
0.4.0, no.

### `GET /v1/metrics/contribution` (público, sin red)

La métrica del aporte (definición 9.5 del plan del SOW 2): de los pagos al Pool en un tramo de
ledgers, cuántos se hicieron con el interruptor del aporte encendido. La lee el panel de la métrica
de la landing, y el job `metric` la compara con lo que calcula `tools/metric` desde la cadena. Solo
existe con un archivo de despliegue v2: con uno v1 responde `404 NOT_FOUND`, como una ruta que no
existe (los contratos v1 no emiten `payment_v2`).

```jsonc
GET /v1/metrics/contribution?fromLedger=6034000&toLedger=6155229

200 { "ok": true,
      "contractId": "CCLFMQ4G…",
      "fromLedger": 6034000, "toLedger": 6155229,
      "total": 25, "contributeOn": 20, "ratio": 0.8, "noData": false,
      "complete": true, "incompleteReasons": [],
      "source": { "startLedger": 6030000, "lastLedger": 6155300, "updatedAt": 1796799796 },
      "gaps": [], "gapCount": 0 }

// La fuente todavía no ha leído el tramo entero, y un hueco lo toca
200 { "ok": true, "contractId": "CCLFMQ4G…", "fromLedger": 6034000, "toLedger": 6160000,
      "total": 25, "contributeOn": 20, "ratio": 0.8, "noData": false,
      "complete": false, "incompleteReasons": ["not_read_through", "gaps"],
      "source": { "startLedger": 6030000, "lastLedger": 6155300, "updatedAt": 1796799796 },
      "gaps": [ { "fromLedger": 6100412, "toLedger": 6100412, "reason": "undecodable", "detectedAt": 1796501000 } ],
      "gapCount": 1 }
```

**La definición.** Se toman los eventos `payment_v2` del Pool del archivo de despliegue
(`contractId`) con ledger entre `fromLedger` y `toLedger`, los dos incluidos, y cada pago cuenta una
vez por hash de transacción e índice de evento: el mismo evento leído dos veces cuenta una. Solo
están los pagos que se aplicaron: una transacción que falla no deja eventos en el ledger.

| Campo | Qué es |
|---|---|
| `contractId` | El Pool del archivo de despliegue: el único cuyos pagos cuentan |
| `fromLedger`, `toLedger` | El tramo pedido, los dos incluidos |
| `total` | Los pagos del tramo |
| `contributeOn` | De ellos, los que llevan `contribute: true`, también con `contribution` `"0"` |
| `ratio` | `contributeOn / total`, un número de JSON entre 0 y 1; `null` si `total` es 0 |
| `noData` | `true` si `total` es 0: no hay proporción ("sin datos") |
| `complete` | `true` solo si la fuente cubre el tramo entero sin huecos; si no, `incompleteReasons` dice por qué |
| `incompleteReasons` | Las causas, en este orden; vacía si `complete` es `true` |
| `source` | La fuente de los pagos del Pool: desde qué ledger responde (`startLedger`), hasta cuál lleva leído entero (`lastLedger`, `null` si todavía nada) y cuándo avanzó por última vez (`updatedAt`, segundos Unix, o `null`). `null` si no existe |
| `gaps`, `gapCount` | Los huecos de esa fuente que tocan el tramo, como en `GET /v1/events` (como mucho 100, del más antiguo al más reciente), y cuántos son en total |

| `incompleteReasons` | Qué pasa | Qué hacer |
|---|---|---|
| `no_source` | El índice todavía no tiene la fuente de los pagos de v2 de este Pool (va sola: los conteos son 0 y `source` es `null`) | Esperar a la primera pasada del índice; si no aparece, mirar `events.enabled` de `/v1/health` |
| `starts_after_from` | La fuente empezó después de `fromLedger`: de antes no tiene nada | Pedir desde `source.startLedger`, o arrancar el índice antes ([desde dónde empieza](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#desde-dónde-empieza)) |
| `not_read_through` | La fuente todavía no ha leído hasta `toLedger` | Volver a pedir cuando `source.lastLedger` llegue a `toLedger` |
| `gaps` | Un hueco de la fuente toca el tramo | Ver [qué hacer con un hueco](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#runbook-una-fuente-con-huecos) |

Con `complete: false` los conteos son lo que el índice tiene, no el total: **no se presentan como la
métrica**. Con `complete: true` el tramo ya está leído y no cambia: repetir la consulta da los mismos
números.

**Parámetros.** Los dos son obligatorios: números de ledger en decimal, enteros de 0 a 2147483647,
sin signo ni ceros a la izquierda. `fromLedger` no puede ser mayor que `toLedger`, y el tramo tiene
como mucho **1 000 000 ledgers** contando los dos extremos (unos 58 días, con un ledger cada ~5 s;
una semana son unos 121 000). Para más, se piden varios tramos. Un parámetro de más, repetido o con
otro formato es un `400 VALIDATION_ERROR`.

Público y sin red, como `GET /v1/events`: cuenta lo que el índice ya tiene, sin caché, y solo lo
acota el limitador por IP y minuto. Lleva [CORS](#cors-de-las-lecturas-públicas).

**Para el job `metric`:** comparar `total` y `contributeOn` con los de `tools/metric` sobre el mismo
tramo, y fallar si difieren o si `complete` no es `true`. `ratio` sale de esos dos conteos; para
comparar, mejor los conteos.

### CORS de las lecturas públicas

Solo con un archivo de despliegue v2, y solo en `GET /v1/events`, `GET /v1/metrics/contribution` y
`GET /v1/health`. Son lecturas públicas, sin credenciales, de datos que ya están en la cadena o que
el relayer publica para cualquiera; el panel de la métrica las lee desde el navegador.

| Petición | Respuesta |
|---|---|
| `GET` | La de siempre, con `Access-Control-Allow-Origin: *`. También en los errores: un `400`, el `429` del limitador, el `503` de `/v1/health` |
| `HEAD` | La misma que el `GET`, sin cuerpo |
| `OPTIONS` (el preflight) | `204`, sin cuerpo, con `Access-Control-Allow-Origin: *` y `Access-Control-Allow-Methods: GET, HEAD` |

Nada más: ni `Access-Control-Allow-Headers` (un `GET` sin cabeceras propias no necesita
preflight), ni `Access-Control-Max-Age`, ni **nunca** `Access-Control-Allow-Credentials`. Con `*`
el navegador no manda cookies ni credenciales, y esta API no las usa.

Las demás rutas no llevan ninguna cabecera `Access-Control-*`: ni `GET /v1/live`, ni las que
escriben, ni las del operador, ni un `404`. A un `OPTIONS` o un `HEAD` responden `404 NOT_FOUND`. Una
página de otro origen no puede leer su respuesta, y su `POST` con JSON no sale del navegador sin un
preflight que no se contesta. Los `HEAD` y los `OPTIONS` cuentan en el limitador por IP como
cualquier petición. Con un archivo de despliegue v1, como en la 0.4.0, ninguna ruta lleva CORS ni
responde a `HEAD` ni a `OPTIONS`.

### `POST /v1/register-merchant` → `Pool.register_merchant(MerchantData)`

```jsonc
req  { "address": "G…|C…", "name": "Cafe Don Aurelio" /* 2..40 */, "barrioId": "<hex64>",
       "latE6": 10421500 /* [-90e6, 90e6] */, "lngE6": -75547800 /* [-180e6, 180e6] */,
       "category": "cafe|restaurante|artesania|tienda|cultura|hospedaje|otro" }
200  { "ok": true, "txHash": "…", "ledger": n, "merchant": { "address": "…", "barrioId": "…" } }
409  MERCHANT_EXISTS · 404 BARRIO_NOT_FOUND · 502 UNAUTHORIZED_ADMIN · 429 RATE_LIMITED
```

`verified = true` se fija server-side (como hacía la app). El contrato sobrescribe sin comprobar
existencia, por eso el preflight `get_merchant` devuelve `409` (re-registrar = intervención manual
del admin). Cupo: 10/día por IP · 20/día global.

Este es el cuerpo con un despliegue de esquema 1, el de la 0.4.0. Con el esquema 2 la misma ruta
pide [otro](#post-v1register-merchant--poolregister_merchantmerchant-territory_id-name-category-lat_e3-lng_e3-consent-esquema-2),
y este responde `400`.

### `POST /v1/register-merchant` → `Pool.register_merchant(merchant, territory_id, name, category, lat_e3, lng_e3, consent)` (esquema 2)

Nueva en la 0.5.0. Con un despliegue de esquema 2, el registro de un comercio lleva el territorio,
las coordenadas en milésimas de grado y el hash del consentimiento que aceptó. Lo firma la cuenta
firmante (el operador), que es la que el contrato exige.

```jsonc
req  { "address": "G…|C…", "territoryId": "<hex64>", "name": "Panadería La Esquina" /* opcional: "" o 2..40 */,
       "category": "panaderia" /* Symbol: 1..32 de [A-Za-z0-9_] */,
       "latE3": 4597 /* [-90000, 90000] */, "lngE3": -74072 /* [-180000, 180000] */,
       "consent": "<hex64: SHA-256 del manifiesto de consentimiento>" }
200  { "ok": true, "txHash": "…", "ledger": n, "merchant": { "address": "…", "territoryId": "<hex64>" } }
400  VALIDATION_ERROR                 un campo que falta, de más o mal formado; un latE6 o un lngE6; una coordenada con decimales
404  NOT_FOUND                        CONSENT_HASHES vacía: el registro de comercios está apagado
404  TERRITORY_NOT_FOUND              el territorio no existe (details.territoryId); no se firma nada
409  MERCHANT_EXISTS                  el comercio ya está registrado (details.address); no se firma nada
422  CONSENT_NOT_ALLOWED              el consent no está en CONSENT_HASHES (details.consent); no se firma nada
422  CONTRACT_ERROR                   lo rechazó el Pool (details.name)
429  RATE_LIMITED · 502 UNAUTHORIZED_ADMIN · TX_FAILED · 503 TX_TIMEOUT · TX_EXPIRED · RPC_UNREACHABLE · QUEUE_FULL · TX_OUTCOME_UNKNOWN
```

- **El cuerpo es estricto**: un campo de más o que falta es `400`, sin leer la cadena ni gastar
  cupo. `territoryId` y `consent` son hex de 64 caracteres, en mayúsculas o minúsculas (al contrato
  van los mismos 32 bytes).
- **Las coordenadas van en milésimas de grado**, enteras: `latE3` en [−90 000, 90 000] y `lngE3`
  en [−180 000, 180 000]. Una milésima de grado son unos 110 m. Una coordenada con decimales es
  `400`, y también un `latE6` o un `lngE6` —las coordenadas de v1, en millonésimas—, aunque vengan
  además `latE3` y `lngE3`, con un mensaje que lo dice: con el esquema 2 el relayer nunca recibe ni
  reenvía una coordenada más precisa que la milésima (TM-V2-01, en el
  [modelo de amenazas](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/threat-model.md#interfaz-v2)).
- **El nombre es opcional.** Sin él, o vacío, al contrato va la cadena vacía. Si viene, de 2 a 40
  caracteres, contados como caracteres (puntos de código) y no como bytes, sin recortar espacios y
  en texto Unicode bien formado: las reglas del Pool.
- **La categoría** es un `Symbol` de Soroban: de 1 a 32 letras sin tilde, cifras o guiones bajos.
  El Pool no tiene una lista de categorías. La vacía, que el contrato aceptaría, el relayer no la
  admite.
- **El consentimiento** es el SHA-256 de los bytes del manifiesto de consentimiento que la app le
  mostró al comercio. Tiene que estar en la lista `CONSENT_HASHES` del relayer
  ([despliegue](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/deployment.md#variables-de-entorno)): si no, `422 CONSENT_NOT_ALLOWED`, sin leer la
  cadena ni gastar cupo (TM-V2-03). Un hash a cero no es un consentimiento: `400`. **Con la lista
  vacía la ruta está apagada**: responde `404 NOT_FOUND` con un mensaje que nombra
  `CONSENT_HASHES`, lleve lo que lleve el cuerpo, y el resto del relayer funciona.
- **Antes de firmar**, dos lecturas, en el orden del contrato: `get_territory` (si el territorio no
  existe, `404 TERRITORY_NOT_FOUND`) y `get_merchant` (si el comercio ya existe, `409
  MERCHANT_EXISTS`). Ninguna gasta cupo ni deja tarea. Nada se sobrescribe: para cambiar los datos
  de un comercio hay que [darlo de baja](#post-v1operatormerchantsderegister--poolderegister_merchantcaller-merchant-esquema-2)
  y registrarlo de nuevo.
- **Cupos**: los de v1, 10 al día por IP y 20 al día en total ([Límites y cupos](#límites-y-cupos)).
- **`idempotency-key`**, como en las demás rutas de la app. Con la misma llave, otro nombre u otras
  coordenadas son otro cuerpo: `422 IDEMPOTENCY_MISMATCH`.
- **El nombre y las coordenadas no quedan en el relayer** (TM-V2-02): ni en el log ni en la
  auditoría. De la tarea, el diario guarda la dirección, el territorio, la categoría y el
  consentimiento, y la huella de la petición, que es un hash del cuerpo entero. El sobre firmado sí
  los lleva, porque son los argumentos de la llamada, y se borra con su tarea
  ([inventario de datos](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/data-inventory.md#lo-que-queda-en-la-base)). En la cadena quedan
  públicos: el nombre en los datos del comercio y las coordenadas en el evento
  `merchant_registered`.
- El relayer comprueba que el hash del consentimiento esté en la lista, no que el comercio lo haya
  aceptado: eso lo declara quien llama, como el resto del cuerpo.

### `POST /v1/invites/redeem` → `mint_resident` (esquema 1) o `issue_credential` (esquema 2)

```jsonc
req  { "code": "04HMA-SW9NF-6YY09-38NKM", "address": "G…|C…" }
200  { "ok": true, "txHash": "…", "ledger": n, "territoryId": "<hex64>" }
400  INVITE_MALFORMED · 404 INVITE_NOT_FOUND · 410 INVITE_REVOKED | INVITE_EXPIRED | INVITE_ISSUER_RETIRED
409  INVITE_ALREADY_REDEEMED | INVITE_IN_USE (reintentable) | ALREADY_RESIDENT
404  BARRIO_ADMIN_NOT_SET · 502 UNAUTHORIZED_ADMIN · 429 RATE_LIMITED
     (esquema 2) 404 TERRITORY_NOT_FOUND · 403 NOT_ISSUING_AUTHORITY
```

Desde la 0.4.0 es la única forma de obtener la credencial de residente. **El territorio sale de la
invitación**, no de la petición: quien canjea no elige barrio. Soulbound: nunca hay `transfer`. La
llamada que emite depende del despliegue; el resto del canje (los pasos, los códigos de error, el
diario, la reserva y la liberación del código) es el mismo:

- **Esquema 1 (v1).** `Governance.mint_resident(barrio_admin, resident, territorio)`. El relayer
  actúa como `barrio_admin = GBLS7PL5…` (la cuenta admin; el seed la configura como admin de los 3
  barrios). Es el canje de la 0.4.0, sin cambios.
- **Esquema 2 (v2).** `Governance.issue_credential(issuer, resident, territory_id)`, firmada por la
  cuenta del operador, que va como `issuer`. Governance solo deja emitir a la autoridad del
  territorio: su admin propio si lo tiene y, si no, el operador. Antes de reservar el código, tres
  lecturas previas que rechazan **sin gastar el código ni el cupo del día**: que el territorio de la
  invitación exista en el Pool (`404 TERRITORY_NOT_FOUND`; Governance no conoce el Pool y emitiría
  igual); que el relayer sea la autoridad de ese territorio (`403 NOT_ISSUING_AUTHORITY`, con
  `details.reason`: `territory_admin` si el territorio tiene admin propio, que es quien emite ahí, u
  `operator_changed` si el operador de Governance ya no es la cuenta del relayer); y que la dirección
  no tenga ya una credencial, de ese territorio o de otro (`409 ALREADY_RESIDENT`). Como en el
  contrato, la autoridad se mira antes: una dirección que ya es residente de un territorio con admin
  propio recibe `403`. Ninguna de estas respuestas cuenta como canje rechazado.

- **El código se acepta como lo teclea una persona**: con o sin guiones y espacios, en mayúsculas o
  minúsculas, y con `I` o `L` por `1` y `O` por `0` ([formato](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/invite-code.md)). Si no tiene la forma
  de un código, o su símbolo de control no cuadra, responde `400 INVITE_MALFORMED` sin buscarlo y
  sin contarlo como intento.
- **Repetir es seguro.** El mismo código con la misma dirección devuelve el resultado de ese canje,
  también después de un reinicio y sin `idempotency-key`. Con otra dirección: `409 INVITE_IN_USE`
  mientras el primer canje está en curso (reintentable: si no se completa, el código vuelve a quedar
  libre) y `409 INVITE_ALREADY_REDEEMED` después.
- **Un código, una credencial.** Con peticiones simultáneas para el mismo código, una sola llega a
  la red.
- **Si la dirección ya es residente**, responde `409 ALREADY_RESIDENT` antes de reservar nada: el
  código no se gasta y sirve para otra persona.
- **Revocar la credencial no toca la invitación** (esquema 2, [revocación](#post-v1operatorcredentialsrevoke--governancerevoke_credentialissuer-resident-esquema-2)).
  La invitación sigue canjeada, con la transacción de su canje, y su código no vuelve a servir: con
  la misma dirección, el canje responde lo que pasó entonces (el mismo `200`, que habla de ese canje
  y no de si la credencial sigue vigente), y con otra, `409 INVITE_ALREADY_REDEEMED`. Volver a
  emitir es otro canje, con otro código: la dirección revocada ya no es residente y puede recibirlo.
- **El código es al portador.** Quien lo tiene elige la dirección. El relayer no comprueba que quien
  canjea controle esa dirección, ni que sea la persona a quien se le dio el código.
- **Sin llaves de operador.** En un relayer que nunca tuvo una llave en `OPERATOR_KEYS` esta ruta
  responde `404 NOT_FOUND`, como cualquier ruta que no existe.

Cupos: 20 credenciales al día en total (`RATE_MINT_DAILY`) y 10 canjes **rechazados** por IP y hora
(`REDEEM_FAILURES_PER_IP_PER_HOUR`); los canjes que salen bien no gastan el segundo. Ver
[Límites y cupos](#límites-y-cupos).

### `POST /v1/mint-resident` (retirado en la 0.4.0)

Responde siempre `403 INVITE_REQUIRED`, llegue lo que llegue, con un mensaje que la app 0.4.0
muestra tal cual. La ruta se conserva, en vez de dar 404, por esa app, que la sigue llamando. No
hay configuración que la reabra: con llaves de operador o sin ellas, la emisión anónima de
credenciales está cerrada.

### Rutas del operador (firmadas)

Van firmadas por el operador, cada grupo con las llaves de un **propósito**: las de invitaciones,
con una llave `invites`; el [alta de territorios](#post-v1operatorterritories--poolregister_territoryid-name-esquema-2)
y la [baja de comercios](#post-v1operatormerchantsderegister--poolderegister_merchantcaller-merchant-esquema-2),
con una `registry`; la [revocación de credenciales](#post-v1operatorcredentialsrevoke--governancerevoke_credentialissuer-resident-esquema-2),
con una `credentials`. Una llave de un propósito no sirve en las rutas de otro: responden `401`, como
sin firma. Cómo se declara cada llave: [Llaves del operador](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#llaves-del-operador-y-sus-propósitos).

```jsonc
POST /v1/operator/invites          req { "territoryId": "<hex64>", "expiresAt": 1798761600, "codeHashes": ["<hex64>", …] }
                                   200 { "ok": true, "batchId": "<hex16>", "count": n }     409 INVITE_ALREADY_ISSUED
GET  /v1/operator/invites          ?batchId= &issuerKeyId= &status=issued|reserved|redeemed|revoked &after= &limit=
                                   200 { "ok": true, "invites": [ { "id", "batchId", "territoryId", "issuerKeyId", "issuerActive",
                                         "status", "expired", "issuedAt", "expiresAt", "residentAddress", "redeemedAt",
                                         "txHash", "ledger", "revokedAt", "revokedBy" }, … ],
                                         "counts": { "issued", "reserved", "redeemed", "revoked", "expired" }, "nextAfter": n | null }
POST /v1/operator/invites/revoke   req { "ids": [n, …] } | { "batchId": "…" } | { "issuerKeyId": "…" } | { "all": true }
                                   200 { "ok": true, "revoked": n, "inFlight": n, "unchanged"?: [n, …] }
401  OPERATOR_UNAUTHORIZED         sin firma válida; siempre el mismo cuerpo
```

Lo normal es no llamarlas a mano: las usa [`raiz-relayer invites`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#invitaciones).

- **La emisión recibe hashes, nunca códigos.** Los códigos se generan en la máquina del operador
  y aquí sube `SHA-256("raiz-invite-v1\0" || código)` de cada uno: hasta 500 por lote, con
  `expiresAt` entre 5 minutos y 90 días. El cuerpo es estricto —un campo de más se rechaza—, así
  que la API no tiene dónde poner un código en claro. Repetir exactamente el mismo lote devuelve la
  misma respuesta sin emitir dos veces; cualquier otro solapamiento es `409` y no se emite nada.
- **La consulta devuelve metadatos**: nunca un código, que el relayer no tiene, ni su hash.
  `counts` cuenta todo lo que cumple el filtro de lote y de llave, no solo la página; `expired`,
  cuántas de las `issued` ya vencieron.
- **Revocar** afecta a lo que no esté canjeado. `inFlight` son las que tenían un canje en curso.
  Si ese canje todavía no firmó su sobre, se detiene y responde `410 INVITE_REVOKED`. Una vez
  firmado el sobre, el canje no se puede cortar: la invitación queda canjeada si el sobre se aplica
  y revocada si no. `unchanged` (solo con `ids`) son las que no cambiaron: no existen, ya estaban
  canjeadas o ya estaban revocadas.
- Las fechas de estas rutas van en **segundos Unix**.

**La firma.** Cada petición lleva cuatro cabeceras:

| Cabecera | Contenido |
|---|---|
| `x-raiz-key-id` | el id de la llave, como está en `OPERATOR_KEYS` |
| `x-raiz-timestamp` | segundos Unix |
| `x-raiz-nonce` | 16 bytes al azar en base64url, sin relleno |
| `x-raiz-signature` | la firma, en base64 |

Lo que se firma, como mensaje de Stellar
([SEP-53](https://github.com/stellar/stellar-protocol/blob/master/ecosystem/sep-0053.md): lleva su
prefijo de dominio y no sirve como firma de una transacción), son siete líneas separadas por `\n`:

```
raiz-relayer-operator-v1
<audiencia>              <red>:<cuenta firmante>; la que publica /v1/health en invites.audience
<MÉTODO>
<ruta con su query>
<timestamp>
<nonce>
<SHA-256 en hex del cuerpo exacto>
```

El relayer comprueba, en este orden: que la llave conste, esté activa y sea del propósito de la
ruta; que el timestamp esté a menos de 120 segundos de su reloj; la firma; y que ese nonce no se
haya usado (el nonce se guarda solo después de verificar la firma: una petición sin autenticar no
llena la tabla). La audiencia impide reusar una petición en otro despliegue; el método, la ruta y
el hash del cuerpo, usar la firma para otra cosa; el timestamp y el nonce, repetirla. Como la firma
cubre los bytes exactos del cuerpo, estas rutas no lo interpretan hasta haberla verificado. Vector
de referencia: `test/operator/auth.test.ts`.

### `POST /v1/operator/territories` → `Pool.register_territory(id, name)` (esquema 2)

Nueva en la 0.5.0. Da de alta un territorio en el Pool de v2, firmada con una llave del operador
de propósito `registry`. **Solo existe con un despliegue de esquema 2**: con el 1 responde
`404 NOT_FOUND`, como cualquier ruta que no existe, y no mira la firma.

```jsonc
req  { "territoryId": "<hex64 en minúsculas>", "name": "La Candelaria" /* 2..40 caracteres */ }
200  { "ok": true, "txHash": "…", "ledger": n, "territory": { "id": "<hex64>", "name": "La Candelaria" } }
400  VALIDATION_ERROR                 un campo de más o que falta, un territoryId o un name mal formados; no se firma nada
401  OPERATOR_UNAUTHORIZED            sin firma válida, o con una llave que no es de `registry`
409  TERRITORY_EXISTS                 el territorio ya está registrado (details.territoryId); no se firma nada
422  CONTRACT_ERROR                   lo rechazó el Pool (details.name)
502  UNAUTHORIZED_ADMIN · TX_FAILED · 503 TX_TIMEOUT · TX_EXPIRED · RPC_UNREACHABLE · QUEUE_FULL · TX_OUTCOME_UNKNOWN   como en cualquier envío
```

- **El identificador** es `SHA-256("raiz/territory/<slug>")` en hex, en minúsculas: para
  `la-candelaria`, `32371b845c1dfcd76314af492b3ac3690b86f06978f354708891982fbc1571c8`
  ([cómo se calcula](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#dar-de-alta-un-territorio-v2)).
- **El nombre** sigue las reglas del Pool: de 2 a 40 caracteres, contados como caracteres (puntos
  de código) y no como bytes, sin recortar espacios. El relayer exige además que sea texto Unicode
  bien formado. Es público: queda en la cadena, en el evento `territory_registered`.
- **Antes de firmar**, una lectura de `get_territory`: si el territorio ya existe, `409
  TERRITORY_EXISTS` sin firmar ni gastar nada. Después, `register_territory(id, name)` por la cola
  y el [diario de tareas](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#diario-de-tareas), firmado por la cuenta firmante (el operador), que es la que
  el contrato exige.
- **Sin cupos propios.** Va firmada; queda solo bajo el limitador por IP y minuto.

**Reenviar tras un corte.** La firma lleva un nonce de un solo uso: reenviar la misma petición, byte
a byte, responde `401`. Si la respuesta se perdió, se firma **otra vez el mismo cuerpo** (otro
nonce, otro timestamp) y se envía:

| Lo que pasó con la primera | Lo que responde el reenvío |
|---|---|
| Se aplicó | el mismo `200`, con el mismo `txHash`: el diario la recuerda por el alta misma (territorio y nombre), no por la cabecera `idempotency-key`, que esta ruta no lee |
| Sigue en vuelo | lo que diga la red sobre ese sobre; mientras no se sepa, `503 TX_TIMEOUT` con su `details.txHash`. No se firma otro |
| Falló sin aplicarse | se vuelve a intentar |
| Se aplicó hace más de `IDEMPOTENCY_TTL_MS` (24 h) | `409 TERRITORY_EXISTS`: la lectura previa ve el territorio que dejó la primera |

**Un `409 TERRITORY_EXISTS` en un reenvío es la señal de que el territorio ya estaba**: lo registró
la primera petición (o alguien antes). No hay que hacer nada más. El mismo `territoryId` con otro
nombre es otra alta, y también responde `409`: el Pool no cambia el nombre de un territorio. En
ningún caso se registra dos veces: dos envíos a la vez del mismo alta comparten una sola tarea, y el
contrato rechaza un territorio que ya existe.

Ejemplo de petición firmada (las [siete líneas](#rutas-del-operador-firmadas) se firman con la
clave secreta de la llave `registry`, como mensaje SEP-53):

```bash
BODY='{"territoryId":"32371b845c1dfcd76314af492b3ac3690b86f06978f354708891982fbc1571c8","name":"La Candelaria"}'
# Lo que se firma (audiencia: invites.audience de /v1/health):
#   raiz-relayer-operator-v1
#   testnet:G…operador
#   POST
#   /v1/operator/territories
#   1797000000
#   q2b7mFJbzXzL0kq3rQv1Zw
#   <SHA-256 en hex de los bytes exactos de BODY>
curl -s https://<relayer>/v1/operator/territories \
  -H 'content-type: application/json' \
  -H 'x-raiz-key-id: op-registro-2026-12' \
  -H 'x-raiz-timestamp: 1797000000' \
  -H 'x-raiz-nonce: q2b7mFJbzXzL0kq3rQv1Zw' \
  -H 'x-raiz-signature: <firma en base64>' \
  --data-binary "$BODY"
# 200 { "ok": true, "txHash": "…", "ledger": n,
#       "territory": { "id": "32371b84…71c8", "name": "La Candelaria" } }
```

El cuerpo que se envía tiene que ser, byte a byte, el que se firmó (`--data-binary`, no `-d`, que
puede quitar saltos de línea). Cómo firmarlo en la práctica:
[Dar de alta un territorio](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#dar-de-alta-un-territorio-v2).

### `POST /v1/operator/merchants/deregister` → `Pool.deregister_merchant(caller, merchant)` (esquema 2)

Nueva en la 0.5.0. Da de baja un comercio del Pool de v2, firmada con una llave del operador de
propósito `registry`, la misma del alta de territorios. **Solo existe con un despliegue de esquema
2**: con el 1 responde `404 NOT_FOUND`, como cualquier ruta que no existe, y no mira la firma.

**La baja que pide el propio comercio no pasa por el relayer.** El Pool deja darse de baja al
propio comercio: esa transacción la firma su billetera en la app (`deregister_merchant` con el
comercio como `caller`), y el relayer no la ve. Esta ruta es la baja que decide el operador.

```jsonc
req  { "merchant": "G…|C…" }
200  { "ok": true, "txHash": "…", "ledger": n, "merchant": { "address": "G…|C…" } }
400  VALIDATION_ERROR                 un campo de más o que falta, o un merchant que no es una dirección; no se firma nada
401  OPERATOR_UNAUTHORIZED            sin firma válida, o con una llave que no es de `registry`
404  MERCHANT_NOT_FOUND               el comercio no está registrado (details.merchant); no se firma nada
422  CONTRACT_ERROR                   lo rechazó el Pool (details.name); `Unauthorized` si la cuenta firmante ya no es la del operador
502  UNAUTHORIZED_ADMIN · TX_FAILED · 503 TX_TIMEOUT · TX_EXPIRED · RPC_UNREACHABLE · QUEUE_FULL · TX_OUTCOME_UNKNOWN   como en cualquier envío
```

- **Antes de firmar**, una lectura de `get_merchant`: si el comercio no está, `404
  MERCHANT_NOT_FOUND` sin firmar ni dejar tarea. Después, `deregister_merchant(caller, merchant)`
  por la cola y el [diario de tareas](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#diario-de-tareas), con `caller` = la cuenta
  firmante (el operador), que es quien la autoriza.
- **Lo que queda**: el Pool borra el comercio y emite `merchant_removed` con `by_merchant: false`.
  En la [auditoría](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#auditoría), un evento `merchant.deregistration_accepted` con la
  llave que firmó, la petición, el comercio y la tarea.
- **Sin cupos propios.** Va firmada; queda solo bajo el limitador por IP y minuto.

**Sin llave de idempotencia, y repetir es seguro.** La cabecera `idempotency-key` no se lee (la
firma no la cubre) y cada petición es una baja nueva. No hace falta más: una baja no se aplica dos
veces, porque la segunda encuentra que el comercio ya no está. La firma lleva un nonce de un solo
uso: reenviar la misma petición, byte a byte, responde `401`. Si la respuesta se perdió, se firma
**otra vez el mismo cuerpo** (otro nonce, otro timestamp) y se envía:

| Lo que pasó con la primera | Lo que responde el reenvío |
|---|---|
| Se aplicó | `404 MERCHANT_NOT_FOUND`: el comercio ya está de baja. No hay que hacer nada más |
| Sigue en vuelo | un `503` reintentable (`TX_TIMEOUT`): el relayer no firma otro sobre mientras el primero pueda aplicarse. Se vuelve a enviar al cabo de unos segundos |
| Falló sin aplicarse | la baja se hace ahora |

Dos bajas a la vez del mismo comercio acaban en un solo sobre: la segunda responde `404
MERCHANT_NOT_FOUND` al simular el suyo. Una llave natural, la del comercio, no serviría: si el
comercio vuelve a registrarse, el reenvío de una baja antigua devolvería el `200` de la anterior
sin hacer nada.

Se firma igual que el [alta de un territorio](#post-v1operatorterritories--poolregister_territoryid-name-esquema-2),
con la ruta `/v1/operator/merchants/deregister` en la cuarta línea. Paso a paso:
[Dar de baja un comercio](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#dar-de-baja-un-comercio-v2).

### `POST /v1/operator/credentials/revoke` → `Governance.revoke_credential(issuer, resident)` (esquema 2)

Nueva en la 0.5.0. Revoca la credencial de residente de una dirección en Governance de v2, firmada
con una llave del operador de propósito `credentials`. **Solo existe con un despliegue de esquema
2**: con el 1 responde `404 NOT_FOUND`, como cualquier ruta que no existe, y no mira la firma
(Governance de v1 no tiene forma de retirar una credencial).

```jsonc
req  { "resident": "G…|C…" }
200  { "ok": true, "txHash": "…", "ledger": n,
       "credential": { "resident": "G…|C…", "territoryId": "<hex64>", "issuedAt": 1796000000 } }
400  VALIDATION_ERROR                 un campo de más o que falta, o un resident que no es una cuenta G… ni un contrato C…; no se firma nada
401  OPERATOR_UNAUTHORIZED            sin firma válida, o con una llave que no es de `credentials`
403  NOT_ISSUING_AUTHORITY            el relayer no es la autoridad del territorio de la credencial (details.reason); no se firma nada
404  NOT_A_RESIDENT                   la dirección no tiene credencial (details.resident); no se firma nada
422  CONTRACT_ERROR                   lo rechazó Governance (details.name)
502  UNAUTHORIZED_ADMIN · TX_FAILED · 503 TX_TIMEOUT · TX_EXPIRED · RPC_UNREACHABLE · QUEUE_FULL · RESTORE_REQUIRED · TX_OUTCOME_UNKNOWN   como en cualquier envío
```

- **Lo que se revoca** es la credencial que la dirección tiene ahora. Una lectura de
  `get_credential` dice de qué territorio es y cuándo se emitió (`issuedAt`, segundos Unix: la hora
  del ledger que la emitió), y eso es lo que devuelve `credential`. Sin credencial, `404
  NOT_A_RESIDENT`.
- **Antes de firmar**, la misma llamada que se va a enviar, simulada. Governance solo deja revocar a
  la autoridad del territorio de la credencial: su admin propio y, si no tiene, el operador. Si no
  es el relayer, `403 NOT_ISSUING_AUTHORITY` con `details.reason`: `territory_admin` (la revoca su
  admin, con su propia cuenta) u `operator_changed` (el operador de Governance ya no es la cuenta del
  relayer; además, error en el log). Después, `revoke_credential(cuenta del operador, resident)` por
  la cola y el [diario de tareas](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#diario-de-tareas).
- **Qué hace en la cadena** (D-22): borra la credencial, baja en uno el censo de su territorio y
  emite `credential_revoked`. Los votos que esa dirección ya dio cuentan, y una propuesta ya creada
  usa el censo guardado al crearla.
- **La invitación no cambia.** La que se canjeó para emitir esa credencial sigue canjeada, con la
  transacción de su canje, y su código no vuelve a servir: ni para otra dirección ni para volver a
  emitir a esta ([canje](#post-v1invitesredeem--mint_resident-esquema-1-o-issue_credential-esquema-2)).
  Para que la dirección vuelva a ser residente hace falta otro canje, con otro código.
- **Sin cupos propios.** Va firmada; queda solo bajo el limitador por IP y minuto.
- **Auditoría.** Un evento `credential.revocation_accepted` al aceptarla (la llave que firmó, la
  petición, el residente, el territorio y la tarea) y otro `credential.revoked` cuando se aplica,
  con la transacción. Cómo listar las aplicadas:
  [Revocar una credencial](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#revocar-una-credencial-v2).

**Reenviar tras un corte.** Reenviar la misma petición, byte a byte, responde `401` (el nonce es de
un solo uso). Si la respuesta se perdió, se firma **otra vez el mismo cuerpo** y se envía. La llave
de la tarea es la credencial misma (la dirección, el territorio y `issuedAt`), no la cabecera
`idempotency-key`, que esta ruta no lee:

| Lo que pasó con la primera | Lo que responde el reenvío |
|---|---|
| Se aplicó (lo sepa ya el relayer o no) | `404 NOT_A_RESIDENT`: la credencial ya no existe |
| Su sobre sigue en vuelo, sin aplicarse | lo que diga la red sobre ese sobre; mientras no se sepa, `503 TX_TIMEOUT` con su `details.txHash`. No se firma otro |
| Falló sin aplicarse | se vuelve a intentar |

**Un `404 NOT_A_RESIDENT` en un reenvío es la señal de que la revocación ya está hecha**: la hizo la
primera petición (o alguien antes), y si fue la primera consta en la auditoría con su transacción.
Dos envíos a la vez por la misma credencial comparten una sola tarea. Si a esa dirección se le
emite después otra credencial, revocarla es otra revocación, con su propia tarea, aunque el diario
recuerde todavía la primera.

Lo que esta ruta no cubre: si entre la lectura de la credencial y el envío alguien la revocara y la
volviera a emitir, el sobre revocaría la nueva, y la respuesta y la auditoría dirían la que se leyó.
En los territorios del relayer la única autoridad es el operador, así que eso solo pasa si el propio
operador lo hace a la vez.

La firma es la de las [rutas del operador](#rutas-del-operador-firmadas), con la llave
`credentials`; cómo firmar en la práctica:
[Revocar una credencial](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#revocar-una-credencial-v2).

### `POST /v1/faucet` → 20 unidades del activo del faucet (`FAUCET_AMOUNT_STROOPS`)

```jsonc
req  { "address": "G…|C…" }
200  { "ok": true, "txHash": "…", "ledger": n, "amountStroops": "200000000",
       "asset": "USDC:GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56", "method": "payment|sac_transfer" }
404  ACCOUNT_NOT_FOUND · 422 NO_TRUSTLINE · 422 TRUSTLINE_DEAUTHORIZED · 503 FAUCET_EMPTY · 429 RATE_LIMITED
```

- `G…` → op **`payment` clásica** (aparece en Horizon `/payments`, que es lo que lee el historial de la app).
- `C…` → **SAC `transfer(<cuenta firmante>, C…, i128)`** sobre el contrato del activo (`asset.contract`), **solo si la smart account está
  desplegada** (el preflight comprueba que el contrato existe en la red; si no, `404
  ACCOUNT_NOT_FOUND`). Una C… derivada pero aún no desplegada no recibe faucet: la app debe
  desplegar la smart account primero.

Paga desde la cuenta firmante, con el activo de `asset` en `/v1/health`: con el esquema 1, el USDC
de Blend; con el 2, el del archivo de despliegue. En la respuesta, `asset` es `código:emisor`.

Cupo: 1 por address cada 10 min · 10/día por IP · 50/día global.

### `POST /v1/pockets/:id/receipts` → los recibos de un bolsillo (esquema 2)

```jsonc
req  { "bundle": "<paquete de atestación, en base64>" }
200  { "ok": true, "contract": "C…", "pocketId": "<hex64>", "asset": "C…", "cap": "50000000",
       "validUntil": 6217280, "redeemUntil": 6251840, "keyId": "<hex8>",
       "receipts": [ { "keyIndex": 0, "level": "B", "observedLedger": 6200100,
                       "signature": "<hex128>", "publicKey": "<hex130>" }, … ] }
404  POCKET_NOT_FOUND · 422 ATTESTATION_REJECTED · 503 REVOCATION_LIST_UNAVAILABLE | RPC_UNREACHABLE (reintentables)
```

Un recibo dice, firmado por el operador, qué había en la cadena para una llave de un bolsillo y qué
nivel dio su atestación. Con él un comercio sin señal puede comprobar un pago. El formato y lo que no
garantiza están en la [especificación](https://github.com/JuanWimmin/Protocolo_Raiz/blob/main/docs/protocol/pocket-envelope-v1.md#7-el-recibo).

`:id` es el identificador del bolsillo, en 64 caracteres hexadecimales. `bundle` es el paquete con la
[atestación](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/attestation.md) de sus llaves, el mismo cuyo SHA-256 se anotó al abrirlo.

Antes de firmar, el relayer comprueba, por este orden:

1. que el bolsillo está en la cadena. Si no, `404 POCKET_NOT_FOUND`;
2. que el paquete es el que se anotó al abrirlo;
3. que cada llave tiene nivel A o B, con las reglas del [verificador](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/attestation.md);
4. que hay tantas llaves como en el bolsillo, y que cada una es la que el bolsillo guarda en su
   índice.

O se firman los recibos de todas las llaves o ninguno. Lo que falla del punto 2 en adelante es `422
ATTESTATION_REJECTED`. `details.reasons` lleva los motivos separados por comas, y `details.keyIndex`,
la llave, si el problema es de una. Son los [motivos del verificador](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/attestation.md#motivos) y tres
de esta ruta:

| Motivo | Qué pasó |
|---|---|
| `wrong_bundle` | El paquete no es el que se anotó al abrir el bolsillo |
| `wrong_key_count` | El paquete no trae tantas llaves como tiene el bolsillo |
| `wrong_public_key` | La llave no es la que guarda el bolsillo en ese índice |

- **Los bytes firmados no vienen en la respuesta.** Son los 264 de la especificación y se arman con
  estos campos. `cap` va en stroops. `keyId` es la pista de la clave del operador; la clave entera
  está en `pocket.receiptKey`, en [`/v1/health`](#get-v1health-público-cache-10-s).
- **Repetir es seguro.** Los recibos se guardan: pedirlos otra vez, con el mismo paquete, devuelve los
  mismos sin verificar de nuevo. La ruta no lee `idempotency-key`.
- **Un recibo no dice si la llave ya se usó, y no se retira.** Si Google revoca después un
  certificado de su cadena, vale el que ya se dio.
- **No manda nada a la red** y no tiene más cupo que el de por IP y minuto.
- **Existe** con un despliegue de esquema 2, el archivo de `pocket` (`POCKET_DEPLOYMENT_FILE`) y la
  clave que firma los recibos (`RECEIPT_SIGNING_SECRET`): [cómo se
  enciende](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#los-recibos-del-pago-diferido-v2). Si falta algo, `404 NOT_FOUND`.

### `POST /v1/envelopes` → cobrar un sobre (esquema 2)

```jsonc
req  { "contract": "C…", "pocketId": "<hex64>", "keyIndex": 0, "merchant": "G…|C…",
       "amount": "125000000", "contribute": true, "signature": "<hex128>" }
200  { "ok": true, "digest": "<hex64>", "txHash": "<hex64>" | null, "ledger": n | null }
422  ENVELOPE_REJECTED · 409 ENVELOPE_CONFLICT · 410 ENVELOPE_EXPIRED                     (definitivos)
404  POCKET_NOT_FOUND | MERCHANT_NOT_FOUND
422  NO_TRUSTLINE | TRUSTLINE_DEAUTHORIZED | CONTRACT_ERROR
502  TX_FAILED | UNAUTHORIZED_ADMIN · 503 TX_OUTCOME_UNKNOWN
503  RPC_UNREACHABLE | QUEUE_FULL | TX_TIMEOUT | TX_EXPIRED | RESTORE_REQUIRED             (reintentables)
429  RATE_LIMITED                                                                          (reintentable)
```

Un [sobre](https://github.com/JuanWimmin/Protocolo_Raiz/blob/main/docs/protocol/pocket-envelope-v1.md#4-el-sobre) es un pago que una persona firmó sin señal. Lo puede mandar el comercio
que lo cobra, o cualquiera: el relayer lo comprueba, arma la llamada a `pocket.redeem` y paga la
comisión. El dinero va al comercio que nombra el sobre. En el resto de este documento «sobre» es una
transacción firmada; en esta sección, no.

El cuerpo son los campos del sobre y nada más: con un campo de más, como una transacción armada por el
cliente, es un `400`. `amount` va en stroops, como texto, y `signature` son los 64 bytes de la firma,
r ‖ s, con `s` en la mitad baja: la red no admite la otra forma.

Antes de firmar ninguna transacción, el relayer comprueba que:

1. el sobre es del contrato `pocket` que tiene configurado. Si no, `404 POCKET_NOT_FOUND`: lo puede
   cobrar un relayer que tenga el suyo;
2. el bolsillo está en la cadena y puede pagar ese sobre: tiene la llave, el monto no pasa del tope y la
   firma es suya. Si no, `422 ENVELOPE_REJECTED`;
3. la llave no pagó otro sobre y el plazo para cobrar sigue abierto;
4. el contrato lo pagaría ahora: simula el cobro. Aquí sale, por ejemplo, un comercio sin registrar o
   sin trustline.

| `details.reason` | Qué pasa con el sobre |
|---|---|
| `unknown_key` | El bolsillo no tiene una llave con ese índice |
| `amount_over_cap` | El monto pasa del tope del bolsillo |
| `invalid_signature` | La firma no es de esa llave para ese contrato, comercio, monto y aporte, o tiene `s` en la mitad alta |

- **Repetir es seguro.** Un sobre es su `digest`, y la ruta no lee `idempotency-key`. El mismo sobre,
  a la vez o días después, se cobra una sola vez y devuelve el mismo resultado.
- **`txHash` puede ser `null`.** Un sobre lo puede cobrar cualquier cuenta. Si ya está pagado y no fue
  con una transacción de este relayer, `txHash` y `ledger` van a `null`. Está igual de pagado.
- **Solo tres errores son definitivos:** `ENVELOPE_REJECTED`, `ENVELOPE_CONFLICT` y
  `ENVELOPE_EXPIRED`. Repetir la petición dará siempre lo mismo. Con cualquier otro el sobre todavía se
  puede cobrar, aquí o con otra cuenta, aunque `retryable` sea `false`. Por ejemplo, con `502
  TX_FAILED` si el relayer se quedó sin XLM para la comisión. Con `503 TX_OUTCOME_UNKNOWN` este
  relayer no sabe qué pasó con su transacción y no manda otra hasta que quien opera lo aclare: hay que
  cobrarlo con otra cuenta. El contrato no paga dos veces.
- **Si está pagado, vencido o en conflicto lo dice la cadena.** Cuando otra cuenta cobra la llave
  mientras la transacción del relayer va de camino, la del relayer falla y su comisión se pierde. La
  respuesta sale de leer el bolsillo otra vez.
- **No tiene cupo diario**, solo el de por IP y minuto. Pero si tres transacciones de una llave fallan
  en la cadena sin que la llave pague, el relayer no manda otra hasta que pasen 24 h desde la primera:
  `429 RATE_LIMITED`. Cada una le cuesta una comisión. Mientras tanto, el sobre se cobra con otra cuenta.
- **No hace falta un relayer:** el mismo sobre se cobra [desde una
  terminal](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#cobrar-un-sobre-desde-una-terminal), con cualquier cuenta que tenga XLM.
- **Existe** con un despliegue de esquema 2 y el archivo de `pocket`
  ([`POCKET_DEPLOYMENT_FILE`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/deployment.md#el-contrato-del-pago-diferido-pocket_deployment_file)).
  Sin él, `404 NOT_FOUND`.

### `POST /v1/vault/deposit` y `POST /v1/vault/redeem` (extensión fuera del SOW)

Necesarios para la pantalla Yield (`YieldViewModel`), que también firmaba como admin.
**Apagadas por defecto desde la 0.5.0** (`VAULT_ENDPOINTS_ENABLED`, D-47 del plan del SOW 2): sin
`VAULT_ENDPOINTS_ENABLED=true` responden `404 NOT_FOUND` ("vault endpoints deshabilitados") sin
gastar cupo, y `/v1/health` dice `vaultEndpoints: false`. La app 0.4.0 lo lee de ahí y deja "Mover
fondos" en modo lectura; el APY y las posiciones los lee de la cadena y no dependen del relayer. La
app de Fly `raiz-relayer` sigue en la 0.3.1, con la bóveda encendida. Encendidas con un despliegue
de esquema 2, llaman a los contratos con la interfaz de v1, que con v2 no se ha probado.

```jsonc
deposit req { "barrioId": "<hex64>", "amountStroops": "20000000" }  → Pool.deposit_idle_to_vault(admin, barrio_id, amount)
redeem  req { "barrioId": "<hex64>", "shares": "12345" }            → Pool.redeem_from_vault(admin, barrio_id, shares)
200 { "ok": true, "txHash": "…", "ledger": n }
422 CONTRACT_ERROR  // details.contract ∈ { pool, yield_adapter, blend_pool }; details.name ∈
                    //   pool: INSUFFICIENT_LIQUIDITY(#10) | ADAPTER_NOT_CONFIGURED(#9) | INVALID_AMOUNT(#7) | INVALID_BPS(#12)
                    //   yield_adapter: INVALID_AMOUNT(#4) | INSUFFICIENT_SHARES(#5) | UNAUTHORIZED(#3)
                    //   blend_pool: código crudo
404 BARRIO_NOT_FOUND · 503 RESTORE_REQUIRED
```

Montos como **string decimal** (i128, stroops con 7 decimales). Solo mueven fondos Pool ↔ adapter
(sin pérdida posible). Cupo (deposit + redeem juntos): 20/día por IP · 20/día global.

## Límites y cupos

| Recurso | Límite | Ámbito |
|---|---|---|
| Cualquier ruta (incluidos 404 y `/v1/live`) | 60 req/min | por IP ([de dónde sale](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/data-inventory.md#la-ip-del-cliente)) |
| `POST /v1/faucet` | 1 cada 10 min | por `address` |
| `POST /v1/faucet` | 10/día (UTC) | por IP |
| `POST /v1/faucet` | 50/día (UTC) | global |
| `POST /v1/register-merchant` (los dos esquemas) | 10/día (UTC) | por IP |
| `POST /v1/register-merchant` (los dos esquemas) | 20/día (UTC) | global |
| `POST /v1/invites/redeem` | 20 credenciales/día (UTC) | global |
| `POST /v1/invites/redeem` | 10 canjes rechazados/hora | por IP; los canjes que salen bien no cuentan |
| `POST /v1/vault/*` | 20/día (UTC) conjunto | por IP |
| `POST /v1/vault/*` | 20/día (UTC) conjunto | global |
| `POST /v1/envelopes` | 3 transacciones fallidas en la cadena | por llave de un bolsillo, durante lo que recuerda el diario (24 h) |
| Cola | 20 jobs en espera | global (`503 QUEUE_FULL`) |
| Body | 8 KB (64 KB en `/v1/operator/*`, 192 KB en los recibos) | por request |

Todos son configurables por entorno ([variables](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/deployment.md#variables-de-entorno)), menos el de los
sobres; los de la tabla son los valores por defecto.

Aclaraciones:

- **Cupos por IP (desde la 0.3.0).** Como ya no hay API key, cualquiera puede llamar; sin ellos una
  sola IP podría agotar el cupo global del día y dejar sin servicio a los demás. Usan la misma clave
  que el limitador por minuto ([el seudónimo del día de la IP](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/data-inventory.md#la-ip-del-cliente), IPv6 agrupado
  por /64) y la misma ventana que los globales (día UTC). El `429` dice cuál se agotó:
  `Cupo agotado (faucet diario de esta red/IP)…`
  frente a `Cupo agotado (faucet diario global)…` (el nombre va también en `details.limit`). Con
  los dos agotados se nombra el global: cambiar de red ya no serviría.
- **Eventos y redes compartidas.** Todos los teléfonos que salen por la misma IP pública —el wifi
  de un evento, la NAT de una operadora— comparten el cupo por IP. Antes de una demo con muchos
  dispositivos en la misma red, súbelo (`FAUCET_PER_IP_DAILY`, `REGISTER_PER_IP_DAILY`,
  `VAULT_PER_IP_DAILY`) y, si hace falta, también el global.
- **Canjes de invitación.** No tienen cupo diario por IP: los canjes aceptados ya están acotados
  por los códigos que emitió el operador y por el global del día (`RATE_MINT_DAILY`), y así una
  jornada de inscripción detrás de una sola red no se bloquea. Lo que se limita por IP son los
  **rechazos**: 10 por hora (`REDEEM_FAILURES_PER_IP_PER_HOUR`). Cuenta todo rechazo por el estado
  del código —no existe, revocado, vencido, de una llave retirada, ya canjeado o en uso por otra
  dirección—. No cuentan un código mal formado (un error de tecleo: `400`), `ALREADY_RESIDENT` (el
  problema es la dirección), `TERRITORY_NOT_FOUND` ni `NOT_ISSUING_AUTHORITY` (el problema es el
  territorio o el relayer), un fallo de la red ni un cupo. Agotado el límite, esa IP recibe `429`
  también con códigos buenos, hasta una hora después de su primer rechazo o hasta las 00:00 UTC, lo
  que llegue antes: la cuenta va por el seudónimo del día de la IP y a esa hora empieza de cero,
  aunque el `Retry-After` haya anunciado más ([qué no impide](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/threat-model.md#qué-no-impide)).
- **Vault** (si está encendida): por defecto el cupo por IP (20) es igual al global (20), así que ahí una sola IP sí
  puede gastar el cupo del día. Baja `VAULT_PER_IP_DAILY` si quieres el mismo reparto que en los
  demás.
- El SOW dice "20/día global" para register/mint; se implementa como **20 por endpoint**
  (contadores independientes), que es la lectura más útil operativamente.
- Los cupos se guardan **en la base de datos**: un reinicio o un redeploy no los devuelve. La
  ventana de 10 minutos de una dirección sigue contando desde su primer uso y los diarios, hasta las
  00:00 UTC. Hasta la 0.3.1 vivían en memoria y un reinicio los ponía a cero. El limitador de 60
  por minuto sí sigue en memoria: su ventana dura menos que un reinicio.
- Los cupos de una petición (por address, por IP y global) se **consumen juntos, después de la
  validación y los preflights y justo antes de entrar en la cola de envío**, en una sola transacción:
  o quedan consumidos todos o ninguno, también si el proceso muere en ese momento. Lo que se detecta antes
  no quema cupo: un `400` y los errores de preflight (`ACCOUNT_NOT_FOUND`, `NO_TRUSTLINE`,
  `TRUSTLINE_DEAUTHORIZED` y `FAUCET_EMPTY` en el faucet; `MERCHANT_EXISTS` en el registro;
  `ALREADY_RESIDENT` y `BARRIO_ADMIN_NOT_SET` en el canje). Un código rechazado tampoco gasta el
  cupo de credenciales; lo que gasta es uno de los rechazos por hora de esa IP. La excepción es el
  canje que se detiene porque revocaron su código mientras esperaba turno: gasta las dos cosas,
  porque ya había consumido su unidad del cupo de credenciales al aceptarse. Lo que solo aparece
  al simular la transacción —ya dentro del envío— **sí** consume cupo: `BARRIO_NOT_FOUND`, los
  `CONTRACT_ERROR` del vault; y también un `TX_TIMEOUT` (la tx puede aplicarse después y no debe
  poder repetirse gratis).
- Los cupos **no se devuelven** cuando la tarea termina sin aplicarse (un `RPC_UNREACHABLE` a mitad
  del envío, un `TX_EXPIRED`, un reinicio antes de firmar): reintentar consume otra vez. Reintentar
  **con la misma `idempotency-key`** una operación que sí se aplicó, o que sigue en vuelo, no
  consume nada: la respuesta sale del [diario](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#diario-de-tareas). En el canje pasa lo mismo sin
  cabecera: el código que no llegó a canjearse vuelve a quedar libre, pero la credencial del cupo
  del día que gastó ese intento no vuelve.
