package com.raiz.app.ui.governance

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr

/**
 * Lo que leen las pantallas de gobernanza (C5) en Governance y en el Pool v2, con la forma exacta de
 * la interfaz: propuestas, credenciales y el territorio de los vectores con un nombre de prueba.
 */
object GovernanceFixtures {
    const val TERRITORY_NAME = "Territorio de prueba"

    /** Hora de creación de las propuestas de prueba (segundos Unix). */
    const val CREATED_AT = 1_000L

    /** Una propuesta que cierra en 2096: sigue abierta mientras corran estos tests. */
    const val OPEN_UNTIL = 4_000_000_000L

    /** Una propuesta que cerró en 1970. */
    const val CLOSED_AT = 2_000L

    fun amount(value: Long): SCValXdr = Scv.toInt128(BigInteger.fromLong(value))

    /** Un `Proposal` del territorio de los vectores, activo salvo que se diga otra cosa. */
    fun proposalValue(
        id: Long,
        census: Long = 10L,
        votesFor: Long = 0L,
        votesAgainst: Long = 0L,
        createdAt: Long = CREATED_AT,
        closesAt: Long = OPEN_UNTIL,
        amount: Long = 5_000_000L,
        status: String = "Active",
    ): SCValXdr = V2Fixtures.structValue(
        mapOf(
            "amount" to amount(amount),
            "census" to Scv.toUint32(census.toUInt()),
            "closes_at" to Scv.toUint64(closesAt.toULong()),
            "created_at" to Scv.toUint64(createdAt.toULong()),
            "description" to Scv.toString("Propuesta $id"),
            "id" to Scv.toUint64(id.toULong()),
            "proposer" to ScWrite.address(V2Fixtures.SIGNER),
            "recipient" to ScWrite.address(V2Fixtures.SIGNER),
            "status" to status(status),
            "territory_id" to ScWrite.bytes32(V2Fixtures.TERRITORY),
            "votes_against" to Scv.toUint32(votesAgainst.toUInt()),
            "votes_for" to Scv.toUint32(votesFor.toUInt()),
        ),
    )

    fun status(name: String): SCValXdr = Scv.toVec(listOf(Scv.toSymbol(name)))

    /** La `Credential` de [resident] en [territory], emitida en [issuedAt]. */
    fun credentialValue(resident: String, issuedAt: Long, territory: String = V2Fixtures.TERRITORY): SCValXdr =
        V2Fixtures.structValue(
            mapOf(
                "issued_at" to Scv.toUint64(issuedAt.toULong()),
                "resident" to ScWrite.address(resident),
                "territory_id" to ScWrite.bytes32(territory),
            ),
        )

    /** `TerritoryData` del territorio de los vectores, con [TERRITORY_NAME]. */
    fun territoryValue(poolBalance: Long = 840_000L): SCValXdr = V2Fixtures.structValue(
        mapOf(
            "id" to ScWrite.bytes32(V2Fixtures.TERRITORY),
            "name" to Scv.toString(TERRITORY_NAME),
            "payment_count" to Scv.toUint64(3uL),
            "pool_balance" to amount(poolBalance),
            "total_collected" to amount(poolBalance),
        ),
    )

    /**
     * La red de una wallet residente: su credencial (anterior a las propuestas salvo que se diga otra
     * cosa), el nombre del territorio, [proposals] como propuestas activas y ningún voto suyo todavía
     * (la simulación de su voto sale limpia).
     */
    fun seed(fake: FakeContractInvoker, resident: String, proposals: List<SCValXdr>, issuedAt: Long = 500L) {
        fake.simulateReturns("get_credential", credentialValue(resident, issuedAt))
        fake.simulateReturns("get_territory", territoryValue())
        fake.simulateReturns("list_active_proposals", Scv.toVec(proposals))
        fake.simulateReturns("vote", Scv.toVoid())
    }
}
