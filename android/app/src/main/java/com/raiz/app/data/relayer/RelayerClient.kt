package com.raiz.app.data.relayer

import com.raiz.app.BuildConfig
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.data.pocket.Envelope
import com.raiz.app.data.pocket.PocketRef
import io.ktor.client.HttpClient
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Cliente HTTP de `raiz-relayer` (D1 del SOW Instaward).
 *
 * Reemplaza a los métodos de [com.raiz.app.data.stellar.SorobanClient] que
 * firmaban con el KeyPair del admin (0.1.0): la clave admin del protocolo ya
 * NO vive en el APK, vive en la variable de entorno del servidor. La app llama a un
 * endpoint JSON y recibe el `txHash`.
 *
 * ## Sin credenciales en el APK
 *
 * El relayer es un servicio público de testnet: no exige ninguna cabecera de
 * autenticación y contiene el abuso del lado del servidor con cupos (por IP,
 * por address y diarios → `429 RATE_LIMITED`, ver [RaizErrorCode.RATE_LIMITED]).
 * Por eso este cliente no lleva ni envía ninguna credencial propia: lo único
 * configurable es la URL. La autenticación por wallet (SEP-10 para cuentas G…,
 * SEP-45 para smart accounts C…) está planificada; mientras tanto, un `401` se
 * mapea de forma defensiva a [RaizErrorCode.UNAUTHORIZED] por si el servidor
 * volviera a exigir sesión (ver [MSG_RELAYER_UNAUTHORIZED]).
 *
 * Contrato completo: `raiz-relayer/README.md` (Endpoints, tabla HTTP↔code) y
 * `raiz-relayer/docs/SESION_B_APP.md` (mapeo a [RaizResult]/[RaizErrorCode]).
 *
 * ## Idempotencia (`idempotency-key`)
 *
 * Todos los POST aceptan un `idempotencyKey` (≤ 64 chars) que se envía tal
 * cual en el header `idempotency-key`. La key es **por intento de usuario**,
 * no por request HTTP: el ViewModel la genera al iniciar un intento
 * ([newIdempotencyKey]), la conserva mientras la acción no llegue a éxito
 * definitivo y la reutiliza en cada "Reintentar" con el mismo body. El relayer
 * cachea la respuesta 10 min por (ruta, key, hash del body) — también un
 * `TX_TIMEOUT` con `details.txHash` —, así que reintentar con la misma key
 * devuelve el mismo resultado en vez de firmar una segunda transacción. Misma
 * key con body distinto → `422 IDEMPOTENCY_MISMATCH`: si el usuario cambia el
 * formulario, toca key nueva (ver `attemptKey` en los ViewModels).
 *
 * El canje del código de invitación ([redeemInvite]) no usa esa cabecera: el
 * relayer no la lee, porque la llave de un canje es el par (código, dirección).
 * Las dos rutas del pago sin señal ([pocketReceipts] y [settleEnvelope]) tampoco:
 * repetir el mismo bolsillo o el mismo sobre devuelve lo mismo.
 *
 * @param http HttpClient inyectado con `@Named("relayer")` (CIO + JSON,
 *   timeout 95 s — ver `di/DataModule.kt`).
 * @param baseUrl URL base del relayer, sin `/` final. Parámetro del constructor
 *   primario (en vez de leerlo directo de [BuildConfig] en el cuerpo de la
 *   clase) para poder inyectar una URL de prueba con `MockEngine` en tests JVM
 *   sin tocar `BuildConfig`.
 * @param log el registro (Logcat en la app); los tests ponen uno que pueden leer.
 *
 * Hilt usa el constructor secundario `@Inject` (sin la URL): Dagger no
 * entiende los valores por defecto de Kotlin y pediría un binding para
 * `String` si el `@Inject` estuviera en el primario.
 */
@Singleton
class RelayerClient(
    private val http: HttpClient,
    private val baseUrl: String,
    private val log: AppLog = AppLog.Logcat,
) {

    @Inject
    constructor(@Named("relayer") http: HttpClient, log: AppLog) : this(
        http = http,
        baseUrl = BuildConfig.RELAYER_URL.trimEnd('/'),
        log = log,
    )

    /** Resultado exitoso de `POST /v1/faucet`. */
    data class FaucetOutcome(
        val txHash: String,
        val amountStroops: Long,
        /** `"payment"` (destino G…) o `"sac_transfer"` (destino C…). */
        val method: String,
    )

    private var cachedHealth: RelayerHealth? = null
    private var cachedHealthAtMs: Long = 0L

    /**
     * true si hay URL del relayer (`raiz.relayer.url` en local.properties; el build trae un
     * default, así que solo es false si se deja vacía a propósito). Sin ella no tiene sentido
     * llamar al relayer. No depende de ninguna credencial: el relayer es público.
     */
    fun isConfigured(): Boolean = baseUrl.isNotBlank()

    /**
     * `GET /v1/health` (sin autenticación). Cachea 30 s en memoria — pensado
     * como feature-flag para mostrar/ocultar los flujos admin (faucet,
     * volverse comercio, yield). Un 503 no se cachea
     * (el relayer tampoco cachea ese caso): el siguiente `health()` reintenta.
     *
     * Timeout propio y corto (10 s request / 5 s connect): el relayer corta su
     * consulta a RPC/Horizon a los 8 s (`SESION_B_APP.md` § 3), así que no tiene
     * sentido heredar los 95 s del cliente — pensados para los POST que firman —
     * y bloquear una pantalla de solo lectura mientras tanto (H2/H6).
     */
    suspend fun health(): RaizResult<RelayerHealth> {
        val now = System.currentTimeMillis()
        cachedHealth?.let { cached ->
            if (now - cachedHealthAtMs < HEALTH_CACHE_MS) return RaizResult.Success(cached)
        }
        return try {
            val response = http.get("$baseUrl/v1/health") {
                timeout {
                    requestTimeoutMillis = HEALTH_REQUEST_TIMEOUT_MS
                    connectTimeoutMillis = HEALTH_CONNECT_TIMEOUT_MS
                    socketTimeoutMillis = HEALTH_REQUEST_TIMEOUT_MS
                }
            }
            if (response.status == HttpStatusCode.OK) {
                val health = response.decodeOrNull(RelayerHealth.serializer())
                if (health == null) {
                    RaizResult.Error(RaizErrorCode.NETWORK_ERROR, invalidBodyMessage(response.status))
                } else {
                    cachedHealth = health
                    cachedHealthAtMs = now
                    RaizResult.Success(health)
                }
            } else {
                val envelope = response.decodeOrNull(RelayerEnvelope.serializer())
                val message = envelope?.error?.message
                    ?: "El relayer no está disponible (HTTP ${response.status.value})"
                log.w("RelayerClient.health: HTTP ${response.status.value} code=${envelope?.error?.code}")
                RaizResult.Error(RaizErrorCode.NETWORK_ERROR, message)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w("RelayerClient.health: excepción ${e.message}")
            RaizResult.Error(RaizErrorCode.NETWORK_ERROR, MSG_RELAYER_UNREACHABLE)
        }
    }

    /**
     * `POST /v1/register-merchant` con el esquema 2 (relayer 0.5.0, R3) →
     * `Pool.register_merchant(merchant, territory_id, name, category, lat_e3, lng_e3, consent)`,
     * firmado por el operador.
     *
     * El cuerpo es el estricto de R3 ([RegisterMerchantRequest]): la celda en milésimas de grado
     * ([GeoPointE3]; nunca `latE6` ni `lngE6`) y el SHA-256 del manifiesto de consentimiento que
     * aceptó el comercio. Un [name] `null` no va en el cuerpo, y el relayer manda al contrato la
     * cadena vacía.
     *
     * `409 MERCHANT_EXISTS` se trata como **éxito idempotente** (H3): el comercio ya está registrado y
     * el relayer no lo sobrescribe. En ese caso devuelve `Success(null)` (sin `txHash`, porque no se
     * envió transacción nueva); el ViewModel decide el texto. Los errores propios de esta ruta tienen
     * código propio ([REGISTER_MERCHANT_ERRORS]); los demás, los de cualquier envío. El `message` del
     * relayer queda en el [RaizResult.Error] y no se muestra.
     *
     * @param idempotencyKey key del intento de usuario; ver KDoc de la clase.
     */
    suspend fun registerMerchant(
        address: String,
        territoryId: String,
        name: String?,
        category: String,
        location: GeoPointE3,
        consent: String,
        idempotencyKey: String = newIdempotencyKey(),
    ): RaizResult<String?> =
        postEnvelope(
            path = "register-merchant",
            requestBody = RegisterMerchantRequest(
                address = address,
                territoryId = territoryId,
                name = name,
                category = category,
                latE3 = location.latE3,
                lngE3 = location.lngE3,
                consent = consent,
            ),
            idempotencyKey = idempotencyKey,
            idempotentCodes = setOf("MERCHANT_EXISTS"),
            routeErrors = REGISTER_MERCHANT_ERRORS,
        ).toOptionalTxHash()

    /**
     * `POST /v1/invites/redeem` → la credencial de residente de [address] a cambio del código de
     * invitación ([code], ya normalizado y comprobado en el teléfono con `InviteCode`). El territorio
     * no se manda: sale de la invitación, y vuelve en la respuesta.
     *
     * Sin `idempotency-key`: la llave del canje es el par (código, dirección). Repetir el mismo canje
     * devuelve lo que pasó con él (un `200` con el territorio, a veces sin `txHash` ni `ledger`) y
     * nunca emite dos credenciales. Por eso una respuesta que no llega o no se puede leer (timeout,
     * sin red, la página de error de un proxy, un cuerpo vacío) es un fallo reintentable: reintentar
     * es mandar lo mismo.
     *
     * El código solo sale de aquí en el cuerpo de la petición: no va al registro, ni al resultado, ni
     * al `toString` de [RedeemInviteRequest]. Del error del relayer se queda su código (con los
     * segundos de `RATE_LIMITED` y el motivo de `NOT_ISSUING_AUTHORITY`), nunca su mensaje.
     */
    suspend fun redeemInvite(code: String, address: String): InviteRedemption = try {
        val response = http.post("$baseUrl/v1/$REDEEM_PATH") {
            contentType(ContentType.Application.Json)
            setBody(RedeemInviteRequest(code, address))
        }
        val envelope = response.decodeOrNull(RelayerEnvelope.serializer())
        when {
            envelope == null -> {
                log.w("RelayerClient.$REDEEM_PATH: HTTP ${response.status.value} sin envelope JSON; se puede repetir")
                InviteRedemption.Failed(RaizErrorCode.NETWORK_ERROR, retryable = true)
            }
            response.status.isSuccess() && envelope.ok -> redeemed(envelope)
            else -> {
                log.w("RelayerClient.$REDEEM_PATH: HTTP ${response.status.value} code=${envelope.error?.code}")
                redeemFailure(response.status, envelope.error)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Solo el tipo: el mensaje de una excepción de transporte puede citar la petición.
        log.w("RelayerClient.$REDEEM_PATH: sin respuesta (${e.javaClass.simpleName}); se puede repetir")
        InviteRedemption.Failed(RaizErrorCode.NETWORK_ERROR, retryable = true)
    }

    /**
     * Un `200` del canje: la credencial está emitida y [RelayerEnvelope.territoryId] es su territorio,
     * en minúsculas. Sin un territorio de 64 hexadecimales es [RaizErrorCode.PARSE_ERROR] y no se
     * repite: la credencial está emitida, pero la app no sabe de qué territorio, y repetir devolvería
     * la misma respuesta.
     */
    private fun redeemed(envelope: RelayerEnvelope): InviteRedemption {
        val territory = envelope.territoryId?.takeIf { HEX_64.matches(it) }?.lowercase()
        if (territory == null) {
            log.e("RelayerClient.$REDEEM_PATH: 200 sin un territoryId de 64 hexadecimales")
            return InviteRedemption.Failed(RaizErrorCode.PARSE_ERROR, retryable = false)
        }
        log.i(
            "RelayerClient.$REDEEM_PATH: credencial emitida (territorio ${territory.take(8)}…, " +
                "tx ${envelope.txHash?.take(8) ?: "ninguna: canje repetido"})",
        )
        return InviteRedemption.Redeemed(territory, envelope.txHash, envelope.ledger)
    }

    /**
     * El error de un canje: el [RaizErrorCode] de su código, si se puede repetir con el mismo código
     * (los reintentables del relayer, [REDEEM_RETRYABLE]) y lo que la pantalla usa del detalle. Un
     * `401` es [RaizErrorCode.UNAUTHORIZED] sea cual sea su código, como en [mapRelayerError].
     */
    private fun redeemFailure(status: HttpStatusCode, error: RelayerErrorBody?): InviteRedemption.Failed {
        if (status == HttpStatusCode.Unauthorized) return InviteRedemption.Failed(RaizErrorCode.UNAUTHORIZED, retryable = false)
        val wire = error?.code
        val code = when (wire) {
            "INVITE_MALFORMED" -> RaizErrorCode.INVITE_MALFORMED
            "INVITE_NOT_FOUND" -> RaizErrorCode.INVITE_NOT_FOUND
            "INVITE_REVOKED" -> RaizErrorCode.INVITE_REVOKED
            "INVITE_EXPIRED" -> RaizErrorCode.INVITE_EXPIRED
            "INVITE_ISSUER_RETIRED" -> RaizErrorCode.INVITE_ISSUER_RETIRED
            "INVITE_ALREADY_REDEEMED" -> RaizErrorCode.INVITE_ALREADY_REDEEMED
            "INVITE_IN_USE" -> RaizErrorCode.INVITE_IN_USE
            "ALREADY_RESIDENT" -> RaizErrorCode.ALREADY_RESIDENT
            "TERRITORY_NOT_FOUND" -> RaizErrorCode.TERRITORY_NOT_FOUND
            // Esquema 1: el barrio no tiene admin, o el relayer no es su admin. Como el 403 del
            // esquema 2: este relayer no emite la credencial de ese territorio, y el código no se gasta.
            "NOT_ISSUING_AUTHORITY", "BARRIO_ADMIN_NOT_SET", "UNAUTHORIZED_ADMIN" -> RaizErrorCode.NOT_ISSUING_AUTHORITY
            "RATE_LIMITED" -> RaizErrorCode.RATE_LIMITED
            // Un relayer sin llaves de operador para invitaciones responde que la ruta no existe.
            "NOT_FOUND" -> RaizErrorCode.NOT_FOUND
            "VALIDATION_ERROR", "PAYLOAD_TOO_LARGE" -> RaizErrorCode.PARSE_ERROR
            // La red o la cola del relayer. TX_OUTCOME_UNKNOWN también, pero no se repite: no se sabe si
            // la credencial se emitió.
            "RPC_UNREACHABLE", "QUEUE_FULL", "RESTORE_REQUIRED", "TX_TIMEOUT", "TX_EXPIRED", "RELAYER_RESTARTED",
            "TX_OUTCOME_UNKNOWN",
            -> RaizErrorCode.NETWORK_ERROR
            "CONTRACT_ERROR", "TX_FAILED" -> RaizErrorCode.SIMULATION_FAILED
            else -> RaizErrorCode.UNKNOWN
        }
        val details = error?.details
        return InviteRedemption.Failed(
            code = code,
            retryable = wire in REDEEM_RETRYABLE,
            retryAfterSeconds = if (wire == "RATE_LIMITED") {
                (details?.get("retryAfterSeconds") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
            } else {
                null
            },
            reason = if (wire == "NOT_ISSUING_AUTHORITY") {
                NotIssuingReason.of((details?.get("reason") as? JsonPrimitive)?.contentOrNull)
            } else {
                null
            },
        )
    }

    /**
     * `POST /v1/pockets/:id/receipts` → un recibo por cada llave de un bolsillo ya abierto. [bundle] es el
     * paquete de atestación cuyo SHA-256 se anotó al abrirlo. Repetir es seguro: devuelve los mismos recibos.
     */
    suspend fun pocketReceipts(pocketId: String, bundle: ByteArray): PocketReceipts {
        val route = "pockets/:id/receipts"
        val request = PocketReceiptsRequest(Base64.getEncoder().encodeToString(bundle))
        return postRepeatable(route, "pockets/$pocketId/receipts", request, PocketReceiptsEnvelope.serializer()) { status, reply ->
            val error = reply?.error
            val receipts = reply?.receipts
            when {
                reply?.ok == true && reply.keyId != null && receipts != null ->
                    PocketReceipts.Issued(reply.keyId, receipts)
                error?.code == "ATTESTATION_REJECTED" -> PocketReceipts.Rejected(
                    reasons = error.detail("reasons").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    keyIndex = error.detail("keyIndex")?.toIntOrNull(),
                )
                else -> PocketReceipts.Failed(pocketErrorCode(status, error), error?.retryAfterSeconds())
            }
        }
    }

    /**
     * `POST /v1/envelopes` → manda a cobrar un sobre. Lo puede mandar cualquiera: la firma va dentro y el dinero
     * va al comercio que nombra. Repetir es seguro: se cobra una sola vez.
     *
     * Solo tres errores son definitivos ([FINAL_ENVELOPE_ERRORS]). Con cualquier otro el sobre todavía se puede
     * cobrar, diga lo que diga `retryable`.
     *
     * Se espera [SETTLE_TIMEOUT_MS] y no los 95 s del cliente: si el relayer no contesta, la app lo cobra por su cuenta.
     * Cortar una respuesta que iba a llegar no estropea nada: el relayer termina igual, y se paga una sola vez.
     */
    suspend fun settleEnvelope(pocket: PocketRef, envelope: Envelope, signature: String): EnvelopeSettlement {
        val request = SettleEnvelopeRequest(
            contract = pocket.contract,
            pocketId = pocket.pocketId,
            keyIndex = envelope.keyIndex,
            merchant = envelope.merchant,
            amount = envelope.amount.toString(),
            contribute = envelope.contribute,
            signature = signature,
        )
        return postRepeatable("envelopes", "envelopes", request, RelayerEnvelope.serializer(), SETTLE_TIMEOUT_MS) { status, reply ->
            val error = reply?.error
            val final = FINAL_ENVELOPE_ERRORS[error?.code]
            when {
                reply?.ok == true -> EnvelopeSettlement.Paid(reply.txHash, reply.ledger)
                final != null -> EnvelopeSettlement.Rejected(final)
                // En esta ruta quiere decir que el relayer atiende otro contrato. El bolsillo puede estar en la red.
                error?.code == "POCKET_NOT_FOUND" -> EnvelopeSettlement.NotYet(RaizErrorCode.OFFLINE_PAYMENTS_OFF)
                else -> EnvelopeSettlement.NotYet(pocketErrorCode(status, error), error?.retryAfterSeconds())
            }
        }
    }

    /**
     * Un POST que se puede repetir tal cual, sin `idempotency-key`. [read] recibe el estado HTTP y la respuesta ya
     * leída, o `null` lo que no llegó o no es el JSON esperado. [route] es lo que va al registro, sin el
     * identificador del bolsillo.
     */
    private suspend inline fun <reified TBody, TReply : RelayerReply, T> postRepeatable(
        route: String,
        path: String,
        body: TBody,
        reply: DeserializationStrategy<TReply>,
        timeoutMillis: Long? = null,
        read: (HttpStatusCode?, TReply?) -> T,
    ): T {
        val (status, decoded) = try {
            val response = http.post("$baseUrl/v1/$path") {
                contentType(ContentType.Application.Json)
                setBody(body)
                if (timeoutMillis != null) timeout { requestTimeoutMillis = timeoutMillis }
            }
            response.status to response.decodeOrNull(reply)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Solo el tipo: el mensaje puede citar la petición.
            log.w("RelayerClient.$route: sin respuesta (${e.javaClass.simpleName}); se puede repetir")
            return read(null, null)
        }
        log.i("RelayerClient.$route: HTTP ${status.value} ok=${decoded?.ok} code=${decoded?.error?.code}")
        return read(status, decoded)
    }

    /** El código de un error de las rutas del pago sin señal. Sin una respuesta legible, es de la red. */
    private fun pocketErrorCode(status: HttpStatusCode?, error: RelayerErrorBody?): RaizErrorCode = when {
        status == HttpStatusCode.Unauthorized -> RaizErrorCode.UNAUTHORIZED
        error == null -> RaizErrorCode.NETWORK_ERROR
        else -> POCKET_ERRORS[error.code] ?: RaizErrorCode.UNKNOWN
    }

    private fun RelayerErrorBody.detail(key: String): String? = (details?.get(key) as? JsonPrimitive)?.contentOrNull

    /** Lo que pide esperar, y un día como mucho: es lo más que pide el de RAÍZ. */
    private fun RelayerErrorBody.retryAfterSeconds(): Long? =
        if (code == "RATE_LIMITED") detail("retryAfterSeconds")?.toLongOrNull()?.takeIf { it > 0 }?.coerceAtMost(ONE_DAY_SECONDS) else null

    /**
     * `POST /v1/faucet` → 20 USDC de Blend a `address`. G… recibe un
     * `payment` clásico (visible en Horizon); C… recibe un `sac_transfer`
     * (solo si la smart account ya está desplegada, si no `404 ACCOUNT_NOT_FOUND`).
     *
     * @param idempotencyKey key del intento de usuario; ver KDoc de la clase.
     */
    suspend fun faucet(
        address: String,
        idempotencyKey: String = newIdempotencyKey(),
    ): RaizResult<FaucetOutcome> =
        when (val result = postEnvelope("faucet", FaucetRequest(address), idempotencyKey)) {
            is RaizResult.Success -> {
                val envelope = result.data
                val txHash = envelope.txHash
                val amount = envelope.amountStroops?.toLongOrNull()
                val method = envelope.method
                if (txHash != null && amount != null && method != null) {
                    RaizResult.Success(FaucetOutcome(txHash, amount, method))
                } else {
                    RaizResult.Error(RaizErrorCode.PARSE_ERROR, "El relayer respondió sin datos completos de faucet")
                }
            }
            is RaizResult.Error -> result
        }

    /**
     * `POST /v1/vault/deposit` → `Pool.deposit_idle_to_vault(admin, barrio_id, amount)`.
     * `amountStroops` en stroops (i128), viaja como string decimal.
     *
     * @param idempotencyKey key del intento de usuario; ver KDoc de la clase.
     */
    suspend fun vaultDeposit(
        barrioId: String,
        amountStroops: Long,
        idempotencyKey: String = newIdempotencyKey(),
    ): RaizResult<String> =
        postEnvelope("vault/deposit", VaultDepositRequest(barrioId, amountStroops.toString()), idempotencyKey)
            .toTxHash()

    /**
     * `POST /v1/vault/redeem` → `Pool.redeem_from_vault(admin, barrio_id, shares)`.
     *
     * @param idempotencyKey key del intento de usuario; ver KDoc de la clase.
     */
    suspend fun vaultRedeem(
        barrioId: String,
        shares: Long,
        idempotencyKey: String = newIdempotencyKey(),
    ): RaizResult<String> =
        postEnvelope("vault/redeem", VaultRedeemRequest(barrioId, shares.toString()), idempotencyKey)
            .toTxHash()

    // ── Internals ─────────────────────────────────────────────────────────

    private fun RaizResult<RelayerEnvelope>.toTxHash(): RaizResult<String> = when (this) {
        is RaizResult.Success -> data.txHash?.let { RaizResult.Success(it) }
            ?: RaizResult.Error(RaizErrorCode.PARSE_ERROR, "El relayer respondió sin txHash")
        is RaizResult.Error -> this
    }

    /**
     * Como [toTxHash] pero admite el éxito idempotente absorbido por
     * `idempotentCodes` (envelope con `ok=false`): ahí no hay tx nueva y el
     * resultado es `Success(null)`. Un `ok=true` sin `txHash` sigue siendo
     * `PARSE_ERROR`.
     */
    private fun RaizResult<RelayerEnvelope>.toOptionalTxHash(): RaizResult<String?> = when (this) {
        is RaizResult.Success -> if (data.ok) toTxHash() else RaizResult.Success(null)
        is RaizResult.Error -> this
    }

    /**
     * POST genérico con el header `idempotency-key` y ninguna cabecera de
     * autenticación (el relayer es público, ver KDoc de la clase).
     *
     * La `idempotencyKey` la decide el llamador y es POR INTENTO DE USUARIO:
     * el ViewModel la genera una vez, la guarda en su estado y la reutiliza en
     * los reintentos de ese mismo intento (mismo body). Nunca se genera aquí
     * una key nueva por request — eso volvería a firmar la transacción en cada
     * reintento (H1). La respuesta se decodifica a mano con [RelayerJson] para
     * que un body no JSON (502 `text/html` del proxy, 200 vacío) sea un
     * `NETWORK_ERROR` y no una excepción.
     *
     * @param idempotentCodes códigos de error del relayer que este endpoint
     *   trata como éxito (estado final ya cumplido): el envelope se devuelve
     *   como `Success` con `ok=false` y sin `txHash`.
     * @param routeErrors códigos de error del relayer que en este endpoint
     *   significan algo propio, con su [RaizErrorCode]. Se miran antes que
     *   [mapRelayerError], salvo en un `401`, que siempre es `UNAUTHORIZED`.
     */
    private suspend inline fun <reified TBody> postEnvelope(
        path: String,
        requestBody: TBody,
        idempotencyKey: String,
        idempotentCodes: Set<String> = emptySet(),
        routeErrors: Map<String, RaizErrorCode> = emptyMap(),
    ): RaizResult<RelayerEnvelope> {
        if (idempotencyKey.isBlank() || idempotencyKey.length > MAX_IDEMPOTENCY_KEY_LENGTH) {
            // Bug de programación del llamador; se devuelve error en vez de lanzar para no tumbar el ViewModel.
            log.e("RelayerClient.$path: idempotency-key inválida (len=${idempotencyKey.length})")
            return RaizResult.Error(
                RaizErrorCode.PARSE_ERROR,
                "idempotency-key inválida (vacía o de más de $MAX_IDEMPOTENCY_KEY_LENGTH caracteres)",
            )
        }
        return try {
            val response = http.post("$baseUrl/v1/$path") {
                contentType(ContentType.Application.Json)
                header(HEADER_IDEMPOTENCY_KEY, idempotencyKey)
                setBody(requestBody)
            }
            val envelope = response.decodeOrNull(RelayerEnvelope.serializer())
            when {
                envelope == null -> {
                    log.w("RelayerClient.$path: HTTP ${response.status.value} sin envelope JSON")
                    RaizResult.Error(RaizErrorCode.NETWORK_ERROR, invalidBodyMessage(response.status))
                }
                response.status.isSuccess() && envelope.ok -> RaizResult.Success(envelope)
                envelope.error?.code in idempotentCodes -> {
                    log.i("RelayerClient.$path: ${envelope.error?.code} tratado como éxito idempotente")
                    RaizResult.Success(envelope)
                }
                else -> {
                    log.w("RelayerClient.$path: HTTP ${response.status.value} code=${envelope.error?.code}")
                    val routeCode = envelope.error?.code?.let(routeErrors::get)
                    if (routeCode != null && response.status != HttpStatusCode.Unauthorized) {
                        RaizResult.Error(routeCode, envelope.error?.message ?: "Error del relayer (HTTP ${response.status.value})")
                    } else {
                        mapRelayerError(response.status, envelope)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w("RelayerClient.$path: excepción ${e.javaClass.simpleName}: ${e.message}")
            mapTransportException(e)
        }
    }

    /**
     * Decodifica el body con [RelayerJson]; `null` si está vacío o no es el JSON
     * esperado (p. ej. la página HTML de error de un proxy).
     *
     * El registro dice el tipo del fallo y no su mensaje: el de kotlinx.serialization cita el
     * cuerpo de la respuesta, y un relayer o un proxy que devolviera la petición la citaría entera
     * (en el canje, con el código de invitación).
     */
    private suspend fun <T> HttpResponse.decodeOrNull(deserializer: DeserializationStrategy<T>): T? {
        val text = bodyAsText()
        if (text.isBlank()) return null
        return runCatching { RelayerJson.decodeFromString(deserializer, text) }
            .onFailure { log.w("RelayerClient: body no decodificable (HTTP ${status.value}): ${it.javaClass.simpleName}") }
            .getOrNull()
    }

    private fun invalidBodyMessage(status: HttpStatusCode): String =
        "El relayer respondió sin JSON válido (HTTP ${status.value}); reintenta en unos segundos"

    /**
     * Excepciones de transporte de Ktor → [RaizErrorCode.NETWORK_ERROR].
     *
     * Los timeouts (request/socket/connect) NO significan "no se pudo contactar":
     * el relayer pudo recibir la petición y seguir firmando (cola + propagación
     * RPC, hasta 90 s). El mensaje pide reintentar con el MISMO intento — misma
     * `idempotency-key` — para recibir el resultado cacheado en vez de firmar otra
     * vez. `io.ktor.client.network.sockets.SocketTimeoutException` es, en JVM,
     * un typealias de [java.net.SocketTimeoutException]; se captura esta última.
     */
    private fun mapTransportException(e: Exception): RaizResult.Error = when (e) {
        is HttpRequestTimeoutException,
        is ConnectTimeoutException,
        is SocketTimeoutException,
        -> RaizResult.Error(RaizErrorCode.NETWORK_ERROR, MSG_RELAYER_STILL_PROCESSING)
        else -> RaizResult.Error(RaizErrorCode.NETWORK_ERROR, MSG_RELAYER_UNREACHABLE)
    }

    /**
     * Traduce `error.code` del relayer a [RaizResult] según la tabla de
     * `raiz-relayer/docs/SESION_B_APP.md` § 2. Única función de mapeo — todo
     * error HTTP del relayer que el endpoint no absorba como idempotente pasa
     * por aquí.
     *
     * Un `401` se mapea por status, sea cual sea su `error.code`: hoy el relayer
     * es público y no debería emitirlo, pero si volviera a exigir sesión
     * (autenticación por wallet planificada) la app tiene que verlo como
     * [RaizErrorCode.UNAUTHORIZED] con texto propio — no como un error
     * desconocido ni con el mensaje técnico del servidor.
     */
    private fun mapRelayerError(status: HttpStatusCode, envelope: RelayerEnvelope): RaizResult<RelayerEnvelope> {
        if (status == HttpStatusCode.Unauthorized) {
            return RaizResult.Error(RaizErrorCode.UNAUTHORIZED, MSG_RELAYER_UNAUTHORIZED)
        }
        val body = envelope.error
        val message = body?.message ?: "Error del relayer (HTTP ${status.value})"
        return when (body?.code) {
            // Relayer mal configurado (no es admin) / trustline desautorizada: no reintentar.
            "TRUSTLINE_DEAUTHORIZED", "UNAUTHORIZED_ADMIN" -> RaizResult.Error(RaizErrorCode.UNAUTHORIZED, message)
            "VALIDATION_ERROR", "PAYLOAD_TOO_LARGE" -> RaizResult.Error(RaizErrorCode.PARSE_ERROR, message)
            "RATE_LIMITED" -> RaizResult.Error(RaizErrorCode.RATE_LIMITED, withRetryAfter(message, body?.details))
            "ACCOUNT_NOT_FOUND", "BARRIO_NOT_FOUND", "BARRIO_ADMIN_NOT_SET", "NOT_FOUND", "NO_TRUSTLINE" ->
                RaizResult.Error(RaizErrorCode.NOT_FOUND, message)
            "CONTRACT_ERROR", "TX_FAILED" -> RaizResult.Error(RaizErrorCode.SIMULATION_FAILED, message)
            // Sin USDC en el admin: es un saldo insuficiente (del faucet), no un fallo de red.
            "FAUCET_EMPTY" -> RaizResult.Error(RaizErrorCode.INSUFFICIENT_BALANCE, message)
            // La tx puede aplicarse después: mensaje con el hash y la instrucción de reintentar con la misma key.
            "TX_TIMEOUT" -> RaizResult.Error(RaizErrorCode.NETWORK_ERROR, txTimeoutMessage(message, body?.details))
            "RPC_UNREACHABLE", "QUEUE_FULL", "RESTORE_REQUIRED" ->
                RaizResult.Error(RaizErrorCode.NETWORK_ERROR, message)
            // MERCHANT_EXISTS lo absorbe su endpoint (idempotentCodes); si llega aquí es desde otro endpoint
            // y no hay tratamiento especial. IDEMPOTENCY_MISMATCH = bug de reutilización de key. Los códigos
            // del canje de invitaciones los traduce redeemFailure.
            "MERCHANT_EXISTS", "IDEMPOTENCY_MISMATCH", "INTERNAL" ->
                RaizResult.Error(RaizErrorCode.UNKNOWN, message)
            else -> RaizResult.Error(RaizErrorCode.UNKNOWN, message)
        }
    }

    /**
     * Añade "(reintenta en Ns)" con `details.retryAfterSeconds` — salvo que el
     * relayer ya lo diga en el propio mensaje ("Cupo agotado (…). Reintenta en
     * 120 s."), para no duplicar la instrucción.
     */
    private fun withRetryAfter(message: String, details: JsonObject?): String {
        val seconds = (details?.get("retryAfterSeconds") as? JsonPrimitive)?.longOrNull ?: return message
        if (message.contains("reintenta en", ignoreCase = true)) return message
        return "$message (reintenta en ${seconds}s)"
    }

    /**
     * Mensaje de `TX_TIMEOUT`: si `details.txHash` viene informado, la tx ya se
     * envió a la red y puede aplicarse; se muestra el hash abreviado y se pide
     * reintentar con la MISMA key (el relayer cachea también este caso). Sin
     * hash se devuelve el mensaje del relayer tal cual.
     */
    private fun txTimeoutMessage(relayerMessage: String, details: JsonObject?): String {
        val hash = (details?.get("txHash") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return relayerMessage
        return "$MSG_TX_PENDING_PREFIX (hash ${abbreviateHash(hash)}). " +
            "Espera un minuto y reintenta: el relayer devolverá el mismo resultado."
    }

    private fun abbreviateHash(hash: String): String =
        if (hash.length <= 12) hash else hash.take(8) + "…" + hash.takeLast(4)

    companion object {
        private const val HEALTH_CACHE_MS = 30_000L
        private const val HEALTH_REQUEST_TIMEOUT_MS = 10_000L
        private const val HEALTH_CONNECT_TIMEOUT_MS = 5_000L
        private const val SETTLE_TIMEOUT_MS = 30_000L

        private const val ONE_DAY_SECONDS = 24 * 60 * 60L
        private const val HEADER_IDEMPOTENCY_KEY = "idempotency-key"

        /** La ruta del canje del código de invitación, bajo `/v1/`. */
        private const val REDEEM_PATH = "invites/redeem"

        /** Un `territoryId`: 32 bytes en hexadecimal. */
        private val HEX_64 = Regex("[0-9a-fA-F]{64}")

        /**
         * Los códigos del canje que se pueden repetir con el mismo código: los `RETRYABLE` del relayer
         * (`src/errors.ts`). `TX_OUTCOME_UNKNOWN` no está, como en el relayer: no se sabe si la
         * credencial se emitió.
         */
        private val REDEEM_RETRYABLE = setOf(
            "INVITE_IN_USE", "RATE_LIMITED", "RPC_UNREACHABLE", "QUEUE_FULL", "RESTORE_REQUIRED", "TX_TIMEOUT",
            "TX_EXPIRED", "RELAYER_RESTARTED",
        )

        /** Límite del relayer para `idempotency-key` (README § Idempotencia). */
        const val MAX_IDEMPOTENCY_KEY_LENGTH = 64

        /**
         * Texto propio para un `401` del relayer, sea cual sea su `error.code`.
         * Mapeo defensivo: el relayer es público y hoy no debería emitirlo.
         */
        const val MSG_RELAYER_UNAUTHORIZED = "El relayer no autorizó la petición (HTTP 401)"

        /** Fallo de transporte que NO es timeout (DNS, conexión rechazada, sin red…). */
        const val MSG_RELAYER_UNREACHABLE = "No se pudo contactar con el relayer"

        /** Timeout de Ktor: la operación puede seguir en curso en el relayer. */
        const val MSG_RELAYER_STILL_PROCESSING =
            "El relayer sigue procesando la operación; reintenta en unos segundos (mismo intento)"

        /** Prefijo del mensaje de `TX_TIMEOUT` con `details.txHash`. */
        const val MSG_TX_PENDING_PREFIX = "La transacción se envió y sigue pendiente"

        /**
         * Los errores de `POST /v1/register-merchant` (R3) que tienen código propio:
         * - `404 NOT_FOUND`: `CONSENT_HASHES` está vacía y el registro de comercios está apagado
         *   (en otra ruta, `NOT_FOUND` sigue siendo [RaizErrorCode.NOT_FOUND]);
         * - `404 TERRITORY_NOT_FOUND`: el territorio no existe; no se firmó nada;
         * - `422 CONSENT_NOT_ALLOWED`: el hash del consentimiento no está en `CONSENT_HASHES`;
         * - `503 TX_OUTCOME_UNKNOWN`: no se sabe si el sobre entró, como con un `TX_TIMEOUT`.
         */
        private val REGISTER_MERCHANT_ERRORS = mapOf(
            "NOT_FOUND" to RaizErrorCode.MERCHANT_REGISTRATION_OFF,
            "TERRITORY_NOT_FOUND" to RaizErrorCode.TERRITORY_NOT_FOUND,
            "CONSENT_NOT_ALLOWED" to RaizErrorCode.CONSENT_NOT_ALLOWED,
            "TX_OUTCOME_UNKNOWN" to RaizErrorCode.NETWORK_ERROR,
        )

        /** Los errores con los que un sobre ya no se podrá cobrar nunca. Son estos tres y ninguno más. */
        private val FINAL_ENVELOPE_ERRORS = mapOf(
            "ENVELOPE_REJECTED" to RaizErrorCode.ENVELOPE_INVALID,
            "ENVELOPE_CONFLICT" to RaizErrorCode.ENVELOPE_USED,
            "ENVELOPE_EXPIRED" to RaizErrorCode.ENVELOPE_EXPIRED,
        )

        /** Los demás errores de las dos rutas del pago sin señal. */
        private val POCKET_ERRORS = mapOf(
            // La ruta no existe: este relayer tiene apagado el pago sin señal.
            "NOT_FOUND" to RaizErrorCode.OFFLINE_PAYMENTS_OFF,
            "POCKET_NOT_FOUND" to RaizErrorCode.POCKET_NOT_FOUND,
            "MERCHANT_NOT_FOUND" to RaizErrorCode.MERCHANT_NOT_FOUND,
            "NO_TRUSTLINE" to RaizErrorCode.NO_TRUSTLINE,
            "TRUSTLINE_DEAUTHORIZED" to RaizErrorCode.UNAUTHORIZED,
            "UNAUTHORIZED_ADMIN" to RaizErrorCode.UNAUTHORIZED,
            "CONTRACT_ERROR" to RaizErrorCode.SIMULATION_FAILED,
            "TX_FAILED" to RaizErrorCode.SIMULATION_FAILED,
            // El relayer no sabe qué pasó con su transacción y no manda otra: se cobra con otra cuenta.
            "TX_OUTCOME_UNKNOWN" to RaizErrorCode.OUTCOME_UNKNOWN,
            "VALIDATION_ERROR" to RaizErrorCode.PARSE_ERROR,
            "PAYLOAD_TOO_LARGE" to RaizErrorCode.PARSE_ERROR,
            "RATE_LIMITED" to RaizErrorCode.RATE_LIMITED,
            "REVOCATION_LIST_UNAVAILABLE" to RaizErrorCode.NETWORK_ERROR,
            "RPC_UNREACHABLE" to RaizErrorCode.NETWORK_ERROR,
            "QUEUE_FULL" to RaizErrorCode.NETWORK_ERROR,
            "TX_TIMEOUT" to RaizErrorCode.NETWORK_ERROR,
            "TX_EXPIRED" to RaizErrorCode.NETWORK_ERROR,
            "RESTORE_REQUIRED" to RaizErrorCode.NETWORK_ERROR,
        )

        /** UUID v4 (36 chars, dentro del límite de 64): una key nueva por intento de usuario. */
        fun newIdempotencyKey(): String = UUID.randomUUID().toString()

        /**
         * true si [result] es un `NETWORK_ERROR` de la familia "la transacción
         * puede estar en vuelo" (timeout de Ktor o `TX_TIMEOUT` con hash): el
         * llamador debe reintentar con la MISMA key y, en flujos sin guard
         * on-chain (Yield), esperar antes de habilitar el botón.
         */
        fun isPendingTransactionError(result: RaizResult<*>): Boolean =
            result is RaizResult.Error &&
                result.code == RaizErrorCode.NETWORK_ERROR &&
                (result.message == MSG_RELAYER_STILL_PROCESSING || result.message.startsWith(MSG_TX_PENDING_PREFIX))
    }
}
