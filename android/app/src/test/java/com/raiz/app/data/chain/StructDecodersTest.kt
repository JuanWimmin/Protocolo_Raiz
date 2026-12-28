package com.raiz.app.data.chain

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.data.model.v2.ProposalStatus
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCMapEntryXdr
import com.soneso.stellar.sdk.xdr.SCMapXdr
import com.soneso.stellar.sdk.xdr.SCValXdr
import java.math.BigDecimal
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Decodificadores estrictos de los structs (punto 3 del encargo): solo la forma exacta, montos
 * `i128` a `Long` con comprobación de rango, y un nombre de comercio vacío es válido. También el
 * modelo de coordenadas (punto 4): ninguna forma de sacar más de tres decimales.
 */
class StructDecodersTest {
    private val hexOf2 = "02".repeat(32)

    private fun merchantFields(): LinkedHashMap<String, SCValXdr> = linkedMapOf(
        "address" to Address(MERCHANT).toSCVal(),
        "category" to Scv.toSymbol("cafe"),
        "consent" to Scv.toBytes(ByteArray(32) { 1 }),
        "lat_e3" to Scv.toInt32(4_598),
        "lng_e3" to Scv.toInt32(-74_071),
        "name" to Scv.toString(""),
        "registered_at" to Scv.toUint64(1_700_000_000uL),
        "territory_id" to Scv.toBytes(ByteArray(32) { 2 }),
    )

    private fun merchant(change: (LinkedHashMap<String, SCValXdr>) -> Unit = {}) =
        V2Fixtures.structValue(merchantFields().also(change))

    private fun i128(value: String): SCValXdr = Scv.toInt128(BigInteger.parseString(value))

    @Test
    fun aMerchantWithAnEmptyNameDecodes() {
        val merchant = PoolClient.decodeMerchant(merchant())
        assertEquals("", merchant.name)
        assertEquals(MERCHANT, merchant.address)
        assertEquals(hexOf2, merchant.territoryId)
        assertEquals("01".repeat(32), merchant.consentHash)
        assertEquals(GeoPointE3(4_598, -74_071), merchant.location)
        assertEquals("cafe", merchant.category)
        assertEquals(1_700_000_000L, merchant.registeredAt)
    }

    @Test
    fun aMerchantWithAnotherShapeIsRejected() {
        val variations = mapOf(
            "un campo de más" to merchant { it["verified"] = Scv.toBoolean(true) },
            "un campo de menos" to merchant { it.remove("consent") },
            "latitud u32" to merchant { it["lat_e3"] = Scv.toUint32(4_598u) },
            "latitud fuera de rango" to merchant { it["lat_e3"] = Scv.toInt32(90_001) },
            "longitud fuera de rango" to merchant { it["lng_e3"] = Scv.toInt32(-180_001) },
            "consentimiento de 31 bytes" to merchant { it["consent"] = Scv.toBytes(ByteArray(31)) },
            "dirección que es un símbolo" to merchant { it["address"] = Scv.toSymbol("GABC") },
            "nombre que es un símbolo" to merchant { it["name"] = Scv.toSymbol("Tienda") },
            "registro fuera de rango" to merchant { it["registered_at"] = Scv.toUint64(ULong.MAX_VALUE) },
            "un vector" to Scv.toVec(merchantFields().values.toList()),
            "clave que no es símbolo" to SCValXdr.Map(SCMapXdr(listOf(SCMapEntryXdr(Scv.toString("name"), Scv.toString("x"))))),
            "clave repetida" to SCValXdr.Map(
                SCMapXdr((merchant() as SCValXdr.Map).value!!.value + SCMapEntryXdr(Scv.toSymbol("name"), Scv.toString("x"))),
            ),
        )
        for ((label, value) in variations) {
            assertThrows(label, ScParseException::class.java) { PoolClient.decodeMerchant(value) }
        }
    }

    @Test
    fun amountsAreCheckedLongs() {
        val territory = { pool: SCValXdr ->
            V2Fixtures.structValue(
                mapOf(
                    "id" to Scv.toBytes(ByteArray(32) { 2 }),
                    "name" to Scv.toString("La Candelaria"),
                    "payment_count" to Scv.toUint64(3uL),
                    "pool_balance" to pool,
                    "total_collected" to i128("9223372036854775807"),
                ),
            )
        }
        assertEquals(Long.MAX_VALUE, PoolClient.decodeTerritory(territory(i128("9223372036854775807"))).totalCollected)
        assertEquals(0L, PoolClient.decodeTerritory(territory(i128("0"))).poolBalance)
        assertThrows(ScParseException::class.java) { PoolClient.decodeTerritory(territory(i128("9223372036854775808"))) }
        assertThrows(ScParseException::class.java) { PoolClient.decodeTerritory(territory(i128("-1"))) }
        assertThrows(ScParseException::class.java) { PoolClient.decodeTerritory(territory(Scv.toUint64(5uL))) }
    }

    @Test
    fun aProposalCarriesItsCensusAndAKnownStatus() {
        fun proposal(status: SCValXdr) = V2Fixtures.structValue(
            mapOf(
                "amount" to i128("3000000"),
                "census" to Scv.toUint32(3u),
                "closes_at" to Scv.toUint64(1_700_600_000uL),
                "created_at" to Scv.toUint64(1_700_000_000uL),
                "description" to Scv.toString("Arreglar el parque"),
                "id" to Scv.toUint64(0uL),
                "proposer" to Address(MERCHANT).toSCVal(),
                "recipient" to Address(MERCHANT).toSCVal(),
                "status" to status,
                "territory_id" to Scv.toBytes(ByteArray(32) { 2 }),
                "votes_against" to Scv.toUint32(0u),
                "votes_for" to Scv.toUint32(2u),
            ),
        )
        val decoded = GovernanceClient.decodeProposal(proposal(Scv.toVec(listOf(Scv.toSymbol("Passed")))))
        assertEquals(3L, decoded.census)
        assertEquals(ProposalStatus.PASSED, decoded.status)
        assertEquals(2L, decoded.votesFor)
        for (status in listOf(
            Scv.toVec(listOf(Scv.toSymbol("Paused"))),
            Scv.toVec(listOf(Scv.toSymbol("Active"), Scv.toSymbol("Passed"))),
            Scv.toSymbol("Active"),
        )) {
            assertThrows(ScParseException::class.java) { GovernanceClient.decodeProposal(proposal(status)) }
        }
    }

    @Test
    fun anExecutionCarriesItsRefHashAndNoneIsNull() = runTest {
        val execution = V2Fixtures.structValue(
            mapOf(
                "amount" to i128("3000000"),
                "executed_at" to Scv.toUint64(1_700_000_000uL),
                "proposal_id" to Scv.toUint64(0uL),
                "recipient" to Address(MERCHANT).toSCVal(),
                "ref_hash" to Scv.toBytes(ByteArray(32) { 9 }),
                "territory_id" to Scv.toBytes(ByteArray(32) { 2 }),
            ),
        )
        assertEquals("09".repeat(32), TreasuryClient.decodeExecution(execution).refHash)
        val fake = FakeContractInvoker()
        val treasury = TreasuryClient(fake, V2Fixtures.source)
        fake.simulateReturns("get_execution", Scv.toVoid())
        assertEquals(RaizResult.Success(null), treasury.getExecution(7L))
        fake.simulateReturns("get_execution", execution)
        assertEquals(3_000_000L, (treasury.getExecution(0L) as RaizResult.Success).data!!.amount)
    }

    @Test
    fun aCredentialAndARewardDecode() {
        val credential = GovernanceClient.decodeCredential(
            V2Fixtures.structValue(
                mapOf(
                    "issued_at" to Scv.toUint64(1_700_000_000uL),
                    "resident" to Address(MERCHANT).toSCVal(),
                    "territory_id" to Scv.toBytes(ByteArray(32) { 2 }),
                ),
            ),
        )
        assertEquals(MERCHANT, credential.resident)
        val reward = RewardsClient.decodeReward(
            V2Fixtures.structValue(
                mapOf(
                    "artisan" to Address(MERCHANT).toSCVal(),
                    "id" to Scv.toUint64(4uL),
                    "image_ref" to Scv.toString("https://example.org/r.png"),
                    "name" to Scv.toString("Mochila"),
                    "points_cost" to Scv.toUint64(150uL),
                    "stock" to Scv.toUint32(12u),
                    "territory_id" to Scv.toBytes(ByteArray(32) { 2 }),
                ),
            ),
        )
        assertEquals(150L, reward.pointsCost)
        assertEquals(12L, reward.stock)
    }

    @Test
    fun coordinatesNeverGiveMoreThanThreeDecimals() {
        assertEquals(BigDecimal("4.598"), GeoPointE3(4_598, -74_071).latitude)
        assertEquals(BigDecimal("-74.071"), GeoPointE3(4_598, -74_071).longitude)
        assertEquals(BigDecimal("0.000"), GeoPointE3(0, 0).latitude)
        for (point in listOf(GeoPointE3(90_000, 180_000), GeoPointE3(-90_000, -180_000), GeoPointE3(1, -1))) {
            assertEquals(3, point.latitude.scale())
            assertEquals(3, point.longitude.scale())
        }
        assertThrows(IllegalArgumentException::class.java) { GeoPointE3(90_001, 0) }
        assertThrows(IllegalArgumentException::class.java) { GeoPointE3(0, -180_001) }
    }

    @Test
    fun argumentsThatCannotBeRepresentedAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { ScWrite.address(MERCHANT.dropLast(1) + "A") }
        assertThrows(IllegalArgumentException::class.java) { ScWrite.address("GABC") }
        assertThrows(IllegalArgumentException::class.java) { ScWrite.bytes32(TERRITORY.drop(1)) }
        assertThrows(IllegalArgumentException::class.java) { ScWrite.u32(ScWrite.U32_MAX + 1) }
        assertThrows(IllegalArgumentException::class.java) { ScWrite.u64(-1L) }
        assertNull(ScRead.option(Scv.toVoid()))
    }

    /** El mensaje acaba en el registro del teléfono: una dirección mal escrita se parece demasiado a la buena. */
    @Test
    fun theErrorDoesNotRepeatTheRejectedValue() {
        val wrong = MERCHANT.dropLast(1) + "A"
        val address = assertThrows(IllegalArgumentException::class.java) { ScWrite.address(wrong) }
        val bytes = assertThrows(IllegalArgumentException::class.java) { ScWrite.bytes32(TERRITORY.drop(1)) }
        assertFalse(address.message.orEmpty(), wrong in address.message.orEmpty())
        assertFalse(bytes.message.orEmpty(), TERRITORY.drop(1) in bytes.message.orEmpty())
    }
}
