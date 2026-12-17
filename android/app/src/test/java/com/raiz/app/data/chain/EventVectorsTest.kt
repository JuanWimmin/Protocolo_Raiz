package com.raiz.app.data.chain

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.TREASURY
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.chain.V2Fixtures.scVal
import com.raiz.app.data.chain.V2Fixtures.str
import com.raiz.app.data.model.v2.ProposalStatus
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.ContractEventBodyXdr
import com.soneso.stellar.sdk.xdr.ContractEventTypeXdr
import com.soneso.stellar.sdk.xdr.ContractEventV0Xdr
import com.soneso.stellar.sdk.xdr.ContractEventXdr
import com.soneso.stellar.sdk.xdr.ContractIDXdr
import com.soneso.stellar.sdk.xdr.ExtensionPointXdr
import com.soneso.stellar.sdk.xdr.HashXdr
import com.soneso.stellar.sdk.xdr.SCMapEntryXdr
import com.soneso.stellar.sdk.xdr.SCMapXdr
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Test 2 del encargo: los decodificadores de `payment_v2`, `execution_v2` y `proposal_tallied` (C6) leen
 * el XDR de los vectores y dan los valores que el vector declara; y rechazan cada variación.
 */
class EventVectorsTest {
    private val payments = V2Fixtures.json("vectors/payment_v2.json")
    private val events = V2Fixtures.json("vectors/events.json")

    private fun eventOf(vector: JsonObject) = ContractEvent(
        contractId = vector.getValue("contract_id").str(),
        topics = vector.arr("topics").map { scVal(it.jsonObject.getValue("xdr").str()) },
        data = scVal(vector.obj("data").getValue("xdr").str()),
    )

    /** Los valores que el vector declara, por nombre: los temas (menos el nombre) y los datos. */
    private fun declared(vector: JsonObject): Map<String, String> =
        vector.arr("topics").map { it.jsonObject }.filter { it.getValue("name").str() != "event" }
            .associate { it.getValue("name").str() to it.getValue("value").str() } +
            vector.obj("data").arr("fields").map { it.jsonObject }.associate { it.getValue("name").str() to it.getValue("value").str() }

    private fun eventVector(name: String): JsonObject =
        events.arr("events").map { it.jsonObject.obj("event") }.single { it.getValue("name").str() == name }

    private fun paymentVector(case: String): JsonObject =
        payments.arr("cases").map { it.jsonObject }.single { it.getValue("name").str() == case }.obj("event")

    /** Los datos de un evento como mapa editable, para fabricar variaciones. */
    private fun dataFields(event: ContractEvent): LinkedHashMap<String, SCValXdr> {
        val entries = (event.data as SCValXdr.Map).value!!.value
        return LinkedHashMap(entries.associate { (it.key as SCValXdr.Sym).value.value to it.`val` })
    }

    private fun withData(event: ContractEvent, change: (LinkedHashMap<String, SCValXdr>) -> Unit): ContractEvent {
        val fields = dataFields(event).also(change)
        return event.copy(data = V2Fixtures.structValue(fields))
    }

    private fun i128(value: String): SCValXdr = Scv.toInt128(BigInteger.parseString(value))

    @Test
    fun everyPaymentVectorDecodesToItsDeclaredValues() {
        val vectors = payments.arr("cases").map { it.jsonObject.obj("event") } + eventVector("payment_v2")
        for (vector in vectors) {
            val payment = PoolClient.decodePaymentEvent(eventOf(vector), POOL)
            val values = declared(vector)
            assertEquals(values.getValue("territory"), payment.territoryId)
            assertEquals(values.getValue("merchant"), payment.merchant)
            assertEquals(values.getValue("asset"), payment.asset)
            assertEquals(values.getValue("price"), payment.price.toString())
            assertEquals(values.getValue("contribution"), payment.contribution.toString())
            assertEquals(values.getValue("contribute"), payment.contribute.toString())
        }
    }

    @Test
    fun theExecutionVectorDecodesToItsDeclaredValues() {
        val vector = eventVector("execution_v2")
        val execution = TreasuryClient.decodeExecutionEvent(eventOf(vector), TREASURY)
        val values = declared(vector)
        assertEquals(values.getValue("territory"), execution.territoryId)
        assertEquals(values.getValue("proposal_id"), execution.proposalId.toString())
        assertEquals(values.getValue("amount"), execution.amount.toString())
        assertEquals(values.getValue("recipient"), execution.recipient)
    }

    @Test
    fun theTalliedVectorDecodesToItsDeclaredValues() {
        val vector = eventVector("proposal_tallied")
        val tallied = GovernanceClient.decodeTalliedEvent(eventOf(vector), GOVERNANCE)
        val values = declared(vector)
        assertEquals(values.getValue("territory"), tallied.territoryId)
        assertEquals(values.getValue("proposal_id"), tallied.proposalId.toString())
        assertEquals("Passed", values.getValue("status"))
        assertEquals(ProposalStatus.PASSED, tallied.status)
    }

    /**
     * La puerta real saca el recibo de los eventos de la transacción (`getTransaction` o sus
     * metadatos) en XDR: convertidos a [ContractEvent], son el mismo evento del vector.
     */
    @Test
    fun anEventOfTheTransactionMetaIsTheVectorEvent() {
        val expected = eventOf(paymentVector("contribution-on"))
        fun xdr(contractId: ContractIDXdr?) = ContractEventXdr(
            ext = ExtensionPointXdr.Void,
            contractId = contractId,
            type = ContractEventTypeXdr.CONTRACT,
            body = ContractEventBodyXdr.V0(ContractEventV0Xdr(expected.topics, expected.data)),
        )
        val event = xdr(ContractIDXdr(HashXdr(StrKey.decodeContract(POOL)))).toContractEvent()
        assertEquals(POOL, event.contractId)
        assertEquals(expected.topics.map { it.toXdrBase64() }, event.topics.map { it.toXdrBase64() })
        assertEquals(expected.data.toXdrBase64(), event.data.toXdrBase64())
        assertEquals(840_000L, PoolClient.decodePaymentEvent(event, POOL).contribution)
        assertThrows(ScParseException::class.java) { xdr(null).toContractEvent() }
    }

    @Test
    fun theReturnedContributionOfEveryCaseDecodes() {
        for (case in payments.arr("cases").map { it.jsonObject }) {
            val returns = case.obj("returns")
            assertEquals(returns.getValue("value").str().toLong(), ScRead.amount(scVal(returns.getValue("xdr").str()), "returns"))
        }
    }

    @Test
    fun aPaymentEventWithAnotherShapeIsRejected() {
        val good = eventOf(paymentVector("contribution-on"))
        PoolClient.decodePaymentEvent(good, POOL)
        val variations = mapOf(
            "otro nombre" to good.copy(topics = listOf(Scv.toSymbol("payment_v1")) + good.topics.drop(1)),
            "territorio de 31 bytes" to good.copy(topics = listOf(good.topics[0], Scv.toBytes(ByteArray(31)), good.topics[2])),
            "comercio que no es dirección" to good.copy(topics = listOf(good.topics[0], good.topics[1], Scv.toSymbol("comercio"))),
            "un tema de más" to good.copy(topics = good.topics + Scv.toSymbol("payer")),
            "un tema de menos" to good.copy(topics = good.topics.dropLast(1)),
            "un campo de más" to withData(good) { it["payer"] = it.getValue("asset") },
            "un campo de menos" to withData(good) { it.remove("contribute") },
            "precio u64" to withData(good) { it["price"] = Scv.toUint64(42_000_000uL) },
            "interruptor u32" to withData(good) { it["contribute"] = Scv.toUint32(1u) },
            "activo símbolo" to withData(good) { it["asset"] = Scv.toSymbol("USDC") },
            "precio fuera de rango" to withData(good) { it["price"] = i128("9223372036854775808") },
            "aporte negativo" to withData(good) { it["contribution"] = i128("-1") },
            "datos en vector" to good.copy(data = Scv.toVec(dataFields(good).values.toList())),
            "clave repetida" to good.copy(
                data = SCValXdr.Map(SCMapXdr((good.data as SCValXdr.Map).value!!.value + SCMapEntryXdr(Scv.toSymbol("price"), i128("1")))),
            ),
            "otro contrato" to good.copy(contractId = GOVERNANCE),
        )
        for ((label, event) in variations) {
            assertThrows(label, ScParseException::class.java) { PoolClient.decodePaymentEvent(event, POOL) }
        }
    }

    @Test
    fun anExecutionEventWithAnotherShapeIsRejected() {
        val good = eventOf(eventVector("execution_v2"))
        TreasuryClient.decodeExecutionEvent(good, TREASURY)
        val variations = mapOf(
            "otro nombre" to good.copy(topics = listOf(Scv.toSymbol("execution")) + good.topics.drop(1)),
            "un tema de más" to good.copy(topics = good.topics + Scv.toSymbol("x")),
            "un campo de más" to withData(good) { it["ref_hash"] = Scv.toBytes(ByteArray(32)) },
            "un campo de menos" to withData(good) { it.remove("recipient") },
            "id u32" to withData(good) { it["proposal_id"] = Scv.toUint32(0u) },
            "monto fuera de rango" to withData(good) { it["amount"] = i128("170141183460469231731687303715884105727") },
            "otro contrato" to good.copy(contractId = POOL),
        )
        for ((label, event) in variations) {
            assertThrows(label, ScParseException::class.java) { TreasuryClient.decodeExecutionEvent(event, TREASURY) }
        }
    }

    @Test
    fun aTalliedEventWithAnotherShapeIsRejected() {
        val good = eventOf(eventVector("proposal_tallied"))
        GovernanceClient.decodeTalliedEvent(good, GOVERNANCE)
        val variations = mapOf(
            "otro nombre" to good.copy(topics = listOf(Scv.toSymbol("proposal_created")) + good.topics.drop(1)),
            "un tema de más" to good.copy(topics = good.topics + Scv.toSymbol("x")),
            "un tema de menos" to good.copy(topics = good.topics.dropLast(1)),
            "territorio de 31 bytes" to good.copy(topics = listOf(good.topics[0], Scv.toBytes(ByteArray(31)))),
            "un campo de más" to withData(good) { it["votes_for"] = Scv.toUint32(1u) },
            "un campo de menos" to withData(good) { it.remove("status") },
            "id u32" to withData(good) { it["proposal_id"] = Scv.toUint32(0u) },
            "estado desconocido" to withData(good) { it["status"] = Scv.toVec(listOf(Scv.toSymbol("Approved"))) },
            "estado símbolo suelto" to withData(good) { it["status"] = Scv.toSymbol("Passed") },
            "otro contrato" to good.copy(contractId = TREASURY),
        )
        for ((label, event) in variations) {
            assertThrows(label, ScParseException::class.java) { GovernanceClient.decodeTalliedEvent(event, GOVERNANCE) }
        }
    }
}
