package com.raiz.app.data.chain

import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.Envelope
import com.raiz.app.data.pocket.PocketDeployment
import com.raiz.app.data.pocket.PocketDeploymentSource
import com.raiz.app.data.pocket.PocketRef
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cliente del contrato `pocket`: abrir un bolsillo, cobrar un sobre, recuperar lo que sobre y mirar cómo está. Lo que
 * significa cada cosa está en `docs/protocol/pocket-envelope-v1.md`.
 *
 * Cada envío se hace una sola vez. Si no llega la respuesta, se dice ([TxOutcome.Pending] u `OUTCOME_UNKNOWN`) y se
 * averigua leyendo: [openedBy] para una apertura y [status] para un cobro o un reembolso. Mientras no se sepa, una
 * apertura solo se puede repetir con el mismo identificador, que el contrato no abre dos veces. Con otro, el dinero se
 * bloquearía dos veces.
 */
@Singleton
class PocketClient @Inject constructor(
    invoker: ContractInvoker,
    deployments: DeploymentsV2Source,
    private val source: PocketDeploymentSource,
) {
    private val calls = ChainCalls(invoker, deployments) { source.load().getOrNull()?.contract }

    suspend fun config(): RaizResult<PocketConfig> =
        onPocket { d -> calls.read("pocket.config", { CONFIG.call(d.contract) }, ::decodeConfig) }

    suspend fun status(pocketId: String): RaizResult<PocketStatus> =
        onPocket { d -> calls.readAt("pocket.status", { STATUS.call(d.contract, ScWrite.bytes32(pocketId)) }, ::decodeStatus) }

    /** El último ledger cerrado, desde el que se cuentan los plazos. */
    suspend fun latestLedger(): RaizResult<Long> = calls.latestLedger("pocket.latest_ledger")

    /** Lo que bloquearía [open] si [payer] lo enviara ahora, o `null` si ya lo tiene abierto. No envía nada. */
    suspend fun quoteOpen(payer: String, terms: PocketTerms): RaizResult<Long?> {
        val quote = onPocket { d -> calls.read("pocket.open", { openCall(d, payer, terms) }) { ScRead.amount(it, "open") } }
        return unlessMine(payer, terms.pocketId, quote, mine = null)
    }

    /**
     * Abre un bolsillo desde una cuenta `G…`. Lo que sobre vuelve a ella. [locked] es lo que la pantalla dijo que se iba a
     * separar: si el contrato pide otra cosa, no se firma (`PAYMENT_CHANGED`).
     */
    suspend fun open(signer: TxSigner, terms: PocketTerms, locked: Long, journal: TxJournal? = null): RaizResult<PocketOpening> =
        onPocket { d ->
            val sent = calls.submit("pocket.open", signer, journal, { openCall(d, signer.accountId, terms, locked) }) { confirmed, _ ->
                ScRead.amount(confirmed.value.returnValue, "open")
            }
            opening(signer.accountId, terms.pocketId, sent)
        }

    /** Lo mismo desde una wallet passkey. */
    suspend fun open(account: SmartAccountCaller, terms: PocketTerms, locked: Long): RaizResult<PocketOpening> =
        onPocket { d ->
            val sent = calls.submitThrough("pocket.open", account, { openCall(d, account.accountId, terms, locked) }) { confirmed, _ ->
                ScRead.amount(confirmed.value.returnValue, "open")
            }
            opening(account.accountId, terms.pocketId, sent)
        }

    /**
     * Quién abrió un bolsillo. Solo lo dice el registro que guarda el contrato: `status` y los eventos no llevan al
     * pagador. La app lo lee para compararlo con su propia cuenta.
     *
     * `null` es que en ese ledger no estaba. Puede que nadie lo abriera o que la apertura siga en camino, y no se sabe
     * hasta que el ledger pasa de su `valid_until`: entonces el contrato ya no la admite.
     */
    suspend fun openedBy(pocketId: String): RaizResult<AtLedger<String?>> =
        onPocket { d ->
            calls.entry(
                "pocket.record",
                d.contract,
                { Scv.toVec(listOf(ScWrite.symbol("Pocket"), ScWrite.bytes32(pocketId))) },
            ) { record ->
                val payer = ScRead.map(record, "Pocket")["payer"] ?: throw ScParseException("Pocket: falta payer")
                ScRead.address(payer, "Pocket.payer")
            }
        }

    /** El aporte que pondría el contrato si [redeem] se enviara ahora, o por qué no lo cobraría. No envía nada, y no pide una cuenta. */
    suspend fun quoteRedeem(pocketId: String, envelope: Envelope, signature: String): RaizResult<Long> =
        onPocket { d -> calls.read("pocket.redeem", { redeemCall(d, pocketId, envelope, signature) }) { ScRead.amount(it, "redeem") } }

    /**
     * Cobra un sobre desde cualquier cuenta `G…`, que paga la comisión. El dinero va al comercio del sobre.
     *
     * Un error no dice que el sobre siga sin cobrar: `redeem` mira el plazo antes que la llave, y uno que ya cobró otro
     * da «vencido» (610). Lo dice [status].
     */
    suspend fun redeem(
        signer: TxSigner,
        pocketId: String,
        envelope: Envelope,
        signature: String,
        journal: TxJournal? = null,
    ): RaizResult<TxOutcome<Redemption>> =
        onPocket { d ->
            var digest = ""
            val build = { _: DeploymentsV2 ->
                // Aquí y no al leer la respuesta: un dato mal formado tiene que fallar antes de enviar nada.
                digest = envelope.digest(PocketRef(d.networkPassphrase, d.contract, pocketId))
                redeemCall(d, pocketId, envelope, signature)
            }
            calls.submit("pocket.redeem", signer, journal, build) { confirmed, _ ->
                redemptionIn(confirmed, d.contract, digest) ?: throw ScParseException("pocket.redeem: no trae el cobro de ese sobre")
            }
        }

    /**
     * El cobro del sobre [digest] en la transacción [txHash], que envió otro (el relayer, por ejemplo). Confirmada con
     * `null` es una transacción que no cobró ese sobre.
     */
    suspend fun redemption(txHash: String, digest: String): RaizResult<TxOutcome<Redemption?>> =
        onPocket { d -> calls.transaction("pocket.redeem", txHash) { redemptionIn(it, d.contract, digest) } }

    /**
     * Lo que cobró [merchant] de un bolsillo desde [fromLedger], cada cobro con su transacción. Para un sobre que cobró
     * otra cuenta. Se pide solo lo de ese comercio: lo demás diría en qué otros compró esa persona.
     */
    suspend fun redemptions(pocketId: String, merchant: String, fromLedger: Long): RaizResult<EventSweep<Redemption>> =
        onPocket { d ->
            val topics = { listOf(ScWrite.symbol(POCKET_REDEEMED.prefix), ScWrite.bytes32(pocketId), ScWrite.address(merchant)) }
            calls.events("pocket.pocket_redeemed", { EventQuery(d.contract, topics(), fromLedger) }) { event, _ ->
                decodeRedemption(event, d.contract)
            }
        }

    /** Recupera lo que sobre después de `redeem_until`. Lo puede enviar cualquiera: el dinero vuelve a quien lo abrió. */
    suspend fun refund(signer: TxSigner, pocketId: String, journal: TxJournal? = null): RaizResult<TxOutcome<Long>> =
        onPocket { d ->
            calls.submit("pocket.refund", signer, journal, { refundCall(d, pocketId) }) { confirmed, _ ->
                ScRead.amount(confirmed.value.returnValue, "refund")
            }
        }

    /** Lo mismo desde una wallet passkey. */
    suspend fun refund(account: SmartAccountCaller, pocketId: String): RaizResult<TxOutcome<Long>> =
        onPocket { d ->
            calls.submitThrough("pocket.refund", account, { refundCall(d, pocketId) }) { confirmed, _ ->
                ScRead.amount(confirmed.value.returnValue, "refund")
            }
        }

    private suspend fun <T> onPocket(block: suspend (PocketDeployment) -> RaizResult<T>): RaizResult<T> =
        when (val loaded = source.load()) {
            is RaizResult.Success -> block(loaded.data)
            is RaizResult.Error -> loaded
        }

    private suspend fun opening(payer: String, pocketId: String, sent: RaizResult<TxOutcome<Long>>): RaizResult<PocketOpening> {
        val opening = when (sent) {
            is RaizResult.Success -> RaizResult.Success(PocketOpening.Sent(sent.data))
            is RaizResult.Error -> sent
        }
        return unlessMine(payer, pocketId, opening, mine = PocketOpening.AlreadyMine)
    }

    /**
     * El 602 (ese identificador ya está usado) puede ser de una apertura de [payer] cuya respuesta se perdió, y entonces
     * el resultado es [mine]. Solo lo prueba que lo abriera esa cuenta: lo demás se lo pudo copiar otro. Si no se puede
     * leer quién fue, no se sabe, y no se da por ajeno: quien llama abriría otro bolsillo y bloquearía el dinero dos veces.
     */
    private suspend fun <T> unlessMine(payer: String, pocketId: String, result: RaizResult<T>, mine: T): RaizResult<T> {
        if (result !is RaizResult.Error || result.code != RaizErrorCode.POCKET_ID_TAKEN) return result
        return when (openedBy(pocketId).getOrNull()?.value) {
            payer -> RaizResult.Success(mine)
            null -> RaizResult.Error(RaizErrorCode.OUTCOME_UNKNOWN, result.message)
            else -> result
        }
    }

    companion object {
        private val BYTES32 = ScType.BytesN(32)
        private val POCKET_ID = Param("pocket_id", BYTES32)
        private const val PUBLIC_KEY_SIZE = 65

        val CONFIG = FunctionSpec("config", emptyList(), ScType.Udt("PocketConfig"), fallible = false)
        val OPEN = FunctionSpec(
            "open",
            listOf(
                Param("payer", ScType.Address),
                POCKET_ID,
                Param("public_keys", ScType.Vec(ScType.BytesN(PUBLIC_KEY_SIZE))),
                Param("cap", ScType.I128),
                Param("valid_until", ScType.U32),
                Param("redeem_until", ScType.U32),
                Param("attestation_hash", BYTES32),
            ),
            ScType.I128,
            fallible = true,
        )
        val REDEEM = FunctionSpec(
            "redeem",
            listOf(
                POCKET_ID,
                Param("key_index", ScType.U32),
                Param("merchant", ScType.Address),
                Param("amount", ScType.I128),
                Param("contribute", ScType.Bool),
                Param("signature", ScType.BytesN(64)),
            ),
            ScType.I128,
            fallible = true,
        )
        val REFUND = FunctionSpec("refund", listOf(POCKET_ID), ScType.I128, fallible = true)
        val STATUS = FunctionSpec("status", listOf(POCKET_ID), ScType.Udt("PocketStatus"), fallible = true)

        /** Las funciones de `pocket` que esta app invoca. */
        val FUNCTIONS = listOf(CONFIG, OPEN, REDEEM, REFUND, STATUS)

        val POCKET_CONFIG = StructSpec(
            "PocketConfig",
            listOf(
                Param("admin", ScType.Address),
                Param("asset", ScType.Address),
                Param("contribution_bps", ScType.U32),
                Param("pool", ScType.Address),
            ),
        )
        val POCKET_STATUS = StructSpec(
            "PocketStatus",
            listOf(
                Param("asset", ScType.Address),
                Param("attestation_hash", BYTES32),
                Param("cap", ScType.I128),
                Param("keys", ScType.Vec(ScType.Udt("KeyStatus"))),
                Param("redeem_until", ScType.U32),
                Param("remaining", ScType.I128),
                Param("state", ScType.Udt("PocketState")),
                Param("valid_until", ScType.U32),
            ),
        )
        val KEY_STATUS = StructSpec(
            "KeyStatus",
            listOf(Param("public_key", ScType.BytesN(PUBLIC_KEY_SIZE)), Param("state", ScType.Udt("KeyState"))),
        )
        val STRUCTS = listOf(POCKET_CONFIG, POCKET_STATUS, KEY_STATUS)

        val POCKET_STATE = UnionSpec("PocketState", listOf("Open", "Refunded"))
        val KEY_STATE = UnionSpec("KeyState", listOf("Unused", "Redeemed", "Refunded"), mapOf("Redeemed" to BYTES32))
        val UNIONS = listOf(POCKET_STATE, KEY_STATE)

        val POCKET_REDEEMED = EventSpec(
            name = "PocketRedeemed",
            prefix = "pocket_redeemed",
            topics = listOf(POCKET_ID, Param("merchant", ScType.Address)),
            data = listOf(
                Param("key_index", ScType.U32),
                Param("amount", ScType.I128),
                Param("contribution", ScType.I128),
                Param("digest", BYTES32),
            ),
        )

        private fun openCall(deployment: PocketDeployment, payer: String, terms: PocketTerms) = OPEN.call(
            deployment.contract,
            ScWrite.address(payer),
            ScWrite.bytes32(terms.pocketId),
            Scv.toVec(terms.publicKeys.map { ScWrite.bytes(it, PUBLIC_KEY_SIZE) }),
            ScWrite.i128(terms.cap),
            ScWrite.u32(terms.validUntil),
            ScWrite.u32(terms.redeemUntil),
            ScWrite.bytes32(terms.attestationHash),
        )

        private fun openCall(deployment: PocketDeployment, payer: String, terms: PocketTerms, locked: Long) =
            openCall(deployment, payer, terms)
                .copy(shown = listOf(TokenTransfer(deployment.asset, payer, deployment.contract, locked)))

        private fun redeemCall(deployment: PocketDeployment, pocketId: String, envelope: Envelope, signature: String) = REDEEM.call(
            deployment.contract,
            ScWrite.bytes32(pocketId),
            ScWrite.u32(envelope.keyIndex.toLong()),
            ScWrite.address(envelope.merchant),
            ScWrite.i128(envelope.amount),
            ScWrite.bool(envelope.contribute),
            ScWrite.bytes(signature, 64),
        ).copy(byAnyone = true)

        private fun refundCall(deployment: PocketDeployment, pocketId: String) =
            REFUND.call(deployment.contract, ScWrite.bytes32(pocketId)).copy(byAnyone = true)

        internal fun decodeConfig(value: SCValXdr): PocketConfig {
            val f = POCKET_CONFIG.read(value)
            return PocketConfig(
                admin = ScRead.address(f["admin"], f.label("admin")),
                pool = ScRead.address(f["pool"], f.label("pool")),
                asset = ScRead.address(f["asset"], f.label("asset")),
                contributionBps = ScRead.u32(f["contribution_bps"], f.label("contribution_bps")),
            )
        }

        internal fun decodeStatus(read: AtLedger<SCValXdr>): PocketStatus {
            val f = POCKET_STATUS.read(read.value)
            return PocketStatus(
                ledger = read.ledger,
                state = if (POCKET_STATE.read(f["state"]) == "Open") PocketState.OPEN else PocketState.REFUNDED,
                asset = ScRead.address(f["asset"], f.label("asset")),
                cap = ScRead.amount(f["cap"], f.label("cap")),
                remaining = ScRead.amount(f["remaining"], f.label("remaining")),
                validUntil = ScRead.u32(f["valid_until"], f.label("valid_until")),
                redeemUntil = ScRead.u32(f["redeem_until"], f.label("redeem_until")),
                attestationHash = ScRead.bytes32(f["attestation_hash"], f.label("attestation_hash")),
                keys = ScRead.vec(f["keys"], f.label("keys")).map(::decodeKey),
            )
        }

        private fun decodeKey(value: SCValXdr): KeyStatus {
            val f = KEY_STATUS.read(value)
            val (case, digest) = KEY_STATE.readCase(f["state"])
            val state = when {
                digest != null -> KeyState.Redeemed(ScRead.bytes32(digest, "KeyState.Redeemed"))
                case == "Unused" -> KeyState.Unused
                else -> KeyState.Refunded
            }
            return KeyStatus(ScRead.bytes(f["public_key"], PUBLIC_KEY_SIZE, f.label("public_key")), state)
        }

        private fun decodeRedemption(event: ContractEvent, contract: String): Redemption {
            val f = POCKET_REDEEMED.read(event, contract)
            return Redemption(
                merchant = ScRead.address(f["merchant"], f.label("merchant")),
                keyIndex = ScRead.u32(f["key_index"], f.label("key_index")).toInt(),
                amount = ScRead.amount(f["amount"], f.label("amount")),
                contribution = ScRead.amount(f["contribution"], f.label("contribution")),
                digest = ScRead.bytes32(f["digest"], f.label("digest")),
            )
        }

        /** El cobro del sobre [digest] entre los eventos de una transacción, o `null` si no está. */
        private fun redemptionIn(confirmed: TxOutcome.Confirmed<SubmittedCall>, contract: String, digest: String): Redemption? =
            confirmed.value.events
                .filter { it.contractId == contract && (it.topics.firstOrNull() as? SCValXdr.Sym)?.value?.value == POCKET_REDEEMED.prefix }
                .map { decodeRedemption(it, contract) }
                .find { it.digest == digest }
    }
}
