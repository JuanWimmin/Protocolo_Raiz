package com.raiz.app.data.chain

import com.raiz.app.data.model.RaizErrorCode

/** Un error de contrato de RAÍZ: el contrato que lo define y su nombre en el enum `Error`. */
data class ContractErrorName(val contract: String, val name: String)

/**
 * Errores de los contratos: número → nombre y número → [RaizErrorCode].
 *
 * - [RAIZ] es `errors.json` de la interfaz v2 (un test falla si difieren). Cada contrato numera en su
 *   rango (Pool 1xx, Governance 2xx, Treasury 3xx, Rewards 4xx, adaptador 5xx), así que un número
 *   de RAÍZ identifica su error aunque no se sepa qué contrato lo lanzó.
 * - [TOKEN] son los errores del contrato de activos de Stellar (SAC), que es el token del fondo:
 *   `ContractError` de `soroban-env-host/src/builtin_contracts/contract_error.rs` en rs-soroban-env
 *   (commit fced8a1241038f7b944f5e75bffda7023d55ddbf, 18-feb-2026). Usan números pequeños (1–15)
 *   que no son de RAÍZ, y se leen así cuando el host dice que los lanzó el contrato del activo
 *   (`asset.contract` del despliegue) o cuando no se sabe quién: el kit de las wallets passkey solo
 *   da el número.
 */
object ContractErrors {
    val RAIZ: Map<Long, ContractErrorName> = buildMap<Long, ContractErrorName> {
        fun add(contract: String, vararg errors: Pair<Long, String>) =
            errors.forEach { (number, name) -> put(number, ContractErrorName(contract, name)) }
        add(
            "pool",
            101L to "Unauthorized", 102L to "TerritoryNotFound", 103L to "TerritoryExists", 104L to "MerchantNotFound",
            105L to "MerchantExists", 106L to "InvalidAmount", 107L to "InvalidName", 108L to "InvalidCoordinates",
            109L to "ConsentRequired", 110L to "InsufficientLiquidity", 111L to "InvalidBps", 112L to "InvalidPage",
            113L to "InvalidOperator", 114L to "NotAContract",
        )
        add(
            "governance",
            201L to "Unauthorized", 202L to "AlreadyResident", 203L to "NotAResident", 204L to "NotEligible",
            205L to "ProposalNotFound", 206L to "InvalidDuration", 207L to "InvalidAmount", 208L to "AlreadyVoted",
            209L to "ProposalClosed", 210L to "ProposalNotActive", 211L to "InvalidOperator", 212L to "NotAContract",
        )
        add("treasury", 301L to "ProposalNotPassed", 302L to "NotAContract")
        add(
            "rewards",
            401L to "Unauthorized", 402L to "RewardNotFound", 403L to "InsufficientPoints", 404L to "OutOfStock",
            405L to "RedemptionNotFound", 406L to "AlreadyClaimed", 407L to "InvalidParams", 408L to "InvalidOperator",
            409L to "NotAContract",
        )
        add("yield_adapter", 501L to "InvalidAmount", 502L to "InsufficientShares", 503L to "NotAContract")
    }

    /**
     * Los errores de RAÍZ que la persona puede provocar y tienen un código propio. Los demás números
     * de [RAIZ] (configuración, operador, parámetros que la app no envía) dan `SIMULATION_FAILED`.
     */
    private val RAIZ_CODES: Map<Long, RaizErrorCode> = mapOf(
        101L to RaizErrorCode.UNAUTHORIZED,
        102L to RaizErrorCode.TERRITORY_NOT_FOUND,
        104L to RaizErrorCode.MERCHANT_NOT_FOUND,
        106L to RaizErrorCode.INVALID_AMOUNT,
        201L to RaizErrorCode.UNAUTHORIZED,
        203L to RaizErrorCode.NOT_A_RESIDENT,
        204L to RaizErrorCode.NOT_ELIGIBLE,
        205L to RaizErrorCode.PROPOSAL_NOT_FOUND,
        206L to RaizErrorCode.INVALID_DURATION,
        207L to RaizErrorCode.INVALID_AMOUNT,
        208L to RaizErrorCode.ALREADY_VOTED,
        209L to RaizErrorCode.PROPOSAL_CLOSED,
        210L to RaizErrorCode.PROPOSAL_CLOSED,
        301L to RaizErrorCode.PROPOSAL_NOT_PASSED,
        401L to RaizErrorCode.UNAUTHORIZED,
        402L to RaizErrorCode.REWARD_NOT_FOUND,
        403L to RaizErrorCode.INSUFFICIENT_POINTS,
        404L to RaizErrorCode.OUT_OF_STOCK,
        405L to RaizErrorCode.NOT_FOUND,
    )

    /** Los errores del contrato de activos de Stellar (ver la cabecera). */
    val TOKEN: Map<Long, String> = mapOf(
        1L to "Reserved1 (antes InternalError)",
        2L to "OperationNotSupportedError",
        3L to "AlreadyInitializedError",
        4L to "UnauthorizedError",
        5L to "AuthenticationError",
        6L to "AccountMissingError",
        7L to "AccountIsNotClassic",
        8L to "NegativeAmountError",
        9L to "AllowanceError",
        10L to "BalanceError",
        11L to "BalanceDeauthorizedError",
        12L to "OverflowError",
        13L to "TrustlineMissingError",
        14L to "InsufficientAccountReserve",
        15L to "TooManyAccountSubentries",
    )

    private val TOKEN_CODES: Map<Long, RaizErrorCode> = mapOf(
        4L to RaizErrorCode.UNAUTHORIZED,
        5L to RaizErrorCode.UNAUTHORIZED,
        6L to RaizErrorCode.NOT_FOUND,
        8L to RaizErrorCode.INVALID_AMOUNT,
        10L to RaizErrorCode.INSUFFICIENT_BALANCE,
        11L to RaizErrorCode.UNAUTHORIZED,
        13L to RaizErrorCode.NO_TRUSTLINE,
    )

    fun codeForRaiz(number: Long): RaizErrorCode = when {
        number !in RAIZ -> RaizErrorCode.UNKNOWN
        else -> RAIZ_CODES[number] ?: RaizErrorCode.SIMULATION_FAILED
    }

    fun codeForToken(number: Long): RaizErrorCode = when {
        number !in TOKEN || number == 1L -> RaizErrorCode.UNKNOWN
        else -> TOKEN_CODES[number] ?: RaizErrorCode.SIMULATION_FAILED
    }

    /** ¿Lo lanzó el token? Sin saber quién, sí si el número es suyo: no hay ninguno que también sea de RAÍZ. */
    private fun fromToken(failure: ChainFailure.Contract, assetContract: String?): Boolean =
        if (failure.contractId == null) failure.number in TOKEN else failure.contractId == assetContract

    /**
     * El código de un fallo. Un error de contrato se lee con la tabla del token si lo lanzó
     * [assetContract]; con la de RAÍZ si lo lanzó un contrato de [raizContracts]; si no se sabe quién,
     * con la que tenga el número; y es `UNKNOWN` si lo lanzó otro contrato (el pool de Blend, una
     * wallet) o el número no está.
     */
    fun code(failure: ChainFailure, assetContract: String?, raizContracts: Set<String>): RaizErrorCode = when (failure) {
        is ChainFailure.Contract -> when {
            fromToken(failure, assetContract) -> codeForToken(failure.number)
            failure.contractId == null || failure.contractId in raizContracts -> codeForRaiz(failure.number)
            else -> RaizErrorCode.UNKNOWN
        }
        is ChainFailure.Host -> if (failure.type == "Auth") RaizErrorCode.UNAUTHORIZED else RaizErrorCode.SIMULATION_FAILED
        is ChainFailure.Rejected -> RaizErrorCode.UNKNOWN
        is ChainFailure.Cancelled -> RaizErrorCode.PASSKEY_CANCELLED
        is ChainFailure.Expired -> RaizErrorCode.NETWORK_ERROR
        is ChainFailure.Network -> RaizErrorCode.NETWORK_ERROR
        is ChainFailure.Malformed -> RaizErrorCode.PARSE_ERROR
        is ChainFailure.Config -> failure.code
    }

    /** Diagnóstico para el registro, con el nombre del error si se conoce. Nunca va a la pantalla. */
    fun describe(failure: ChainFailure, assetContract: String?): String = when (failure) {
        is ChainFailure.Contract -> {
            val name = if (fromToken(failure, assetContract)) {
                TOKEN[failure.number]?.let { "token.$it" }
            } else {
                RAIZ[failure.number]?.let { "${it.contract}.${it.name}" }
            }
            "Error(Contract, #${failure.number}) ${name ?: "desconocido"} en ${failure.contractId ?: "contrato sin identificar"}: ${failure.diagnostic}"
        }
        else -> "${failure::class.simpleName}: ${failure.diagnostic}"
    }
}
