package com.raiz.app.data.chain

import com.raiz.app.data.chain.V2Fixtures.ASSET
import com.raiz.app.data.chain.V2Fixtures.BLEND_POOL
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.chain.V2Fixtures.str
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizErrorCode.ALREADY_VOTED
import com.raiz.app.data.model.RaizErrorCode.ENVELOPE_EXPIRED
import com.raiz.app.data.model.RaizErrorCode.ENVELOPE_INVALID
import com.raiz.app.data.model.RaizErrorCode.ENVELOPE_USED
import com.raiz.app.data.model.RaizErrorCode.INSUFFICIENT_BALANCE
import com.raiz.app.data.model.RaizErrorCode.INSUFFICIENT_POINTS
import com.raiz.app.data.model.RaizErrorCode.INVALID_AMOUNT
import com.raiz.app.data.model.RaizErrorCode.INVALID_DURATION
import com.raiz.app.data.model.RaizErrorCode.MERCHANT_NOT_FOUND
import com.raiz.app.data.model.RaizErrorCode.NETWORK_ERROR
import com.raiz.app.data.model.RaizErrorCode.NOT_A_RESIDENT
import com.raiz.app.data.model.RaizErrorCode.NOT_ELIGIBLE
import com.raiz.app.data.model.RaizErrorCode.NOT_FOUND
import com.raiz.app.data.model.RaizErrorCode.NO_TRUSTLINE
import com.raiz.app.data.model.RaizErrorCode.OUT_OF_STOCK
import com.raiz.app.data.model.RaizErrorCode.PARSE_ERROR
import com.raiz.app.data.model.RaizErrorCode.PASSKEY_CANCELLED
import com.raiz.app.data.model.RaizErrorCode.POCKET_ID_TAKEN
import com.raiz.app.data.model.RaizErrorCode.POCKET_NOT_FOUND
import com.raiz.app.data.model.RaizErrorCode.POCKET_REFUNDED
import com.raiz.app.data.model.RaizErrorCode.PROPOSAL_CLOSED
import com.raiz.app.data.model.RaizErrorCode.PROPOSAL_NOT_FOUND
import com.raiz.app.data.model.RaizErrorCode.PROPOSAL_NOT_PASSED
import com.raiz.app.data.model.RaizErrorCode.REFUND_TOO_EARLY
import com.raiz.app.data.model.RaizErrorCode.REWARD_NOT_FOUND
import com.raiz.app.data.model.RaizErrorCode.SIMULATION_FAILED
import com.raiz.app.data.model.RaizErrorCode.TERRITORY_NOT_FOUND
import com.raiz.app.data.model.RaizErrorCode.UNAUTHORIZED
import com.raiz.app.data.model.RaizErrorCode.UNKNOWN
import com.raiz.app.data.pocket.PocketFixtures
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.ContractEventBodyXdr
import com.soneso.stellar.sdk.xdr.ContractEventTypeXdr
import com.soneso.stellar.sdk.xdr.ContractEventV0Xdr
import com.soneso.stellar.sdk.xdr.ContractEventXdr
import com.soneso.stellar.sdk.xdr.ContractIDXdr
import com.soneso.stellar.sdk.xdr.DiagnosticEventXdr
import com.soneso.stellar.sdk.xdr.ExtensionPointXdr
import com.soneso.stellar.sdk.xdr.HashXdr
import com.soneso.stellar.sdk.xdr.SCErrorCodeXdr
import com.soneso.stellar.sdk.xdr.SCErrorTypeXdr
import com.soneso.stellar.sdk.xdr.SCErrorXdr
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.Uint32Xdr
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test 4 del encargo: cada número de `errors.json` y los del token dan su código; un número
 * desconocido da el genérico y no rompe. También: la tabla sale de `errors.json` (y coincide con
 * los enums de error que exporta cada Wasm), y el número y quién lo lanzó salen de los eventos de
 * diagnóstico del host.
 */
class ContractErrorsTest {
    private val ids = V2Fixtures.deployments.contractIds
    private val contractIdOf = mapOf(
        "pool" to V2Fixtures.POOL,
        "governance" to V2Fixtures.GOVERNANCE,
        "treasury" to V2Fixtures.TREASURY,
        "rewards" to V2Fixtures.REWARDS,
        "yield_adapter" to V2Fixtures.YIELD_ADAPTER,
    )

    private val fromFile: Map<Long, ContractErrorName> =
        V2Fixtures.json("vectors/errors.json").obj("contracts").entries.flatMap { (contract, list) ->
            list.jsonArray.map { it.jsonObject }.map { it.getValue("code").str().toLong() to ContractErrorName(contract, it.getValue("name").str()) }
        }.toMap()

    private fun code(failure: ChainFailure): RaizErrorCode = ContractErrors.code(failure, ASSET, ids)

    @Test
    fun theTableIsErrorsJson() {
        assertEquals(fromFile, ContractErrors.RAIZ)
    }

    @Test
    fun theTableIsTheErrorEnumOfEveryWasm() {
        for (contract in V2Fixtures.CONTRACTS) {
            val exported = V2Fixtures.exported(contract).errors
            val inTable = ContractErrors.RAIZ.filterValues { it.contract == contract }.mapValues { it.value.name }
            assertEquals(contract, exported, inTable)
        }
    }

    @Test
    fun everyContractNumbersItsErrorsInItsOwnRange() {
        val ranges = mapOf("pool" to 100L, "governance" to 200L, "treasury" to 300L, "rewards" to 400L, "yield_adapter" to 500L)
        fromFile.forEach { (number, name) ->
            val base = ranges.getValue(name.contract)
            assertTrue("$number ${name.contract}.${name.name}", number in base + 1..base + 99)
        }
    }

    @Test
    fun everyRaizNumberGivesItsCode() {
        val expected = mapOf(
            101L to UNAUTHORIZED, 102L to TERRITORY_NOT_FOUND, 103L to SIMULATION_FAILED, 104L to MERCHANT_NOT_FOUND,
            105L to SIMULATION_FAILED, 106L to INVALID_AMOUNT, 107L to SIMULATION_FAILED, 108L to SIMULATION_FAILED,
            109L to SIMULATION_FAILED, 110L to SIMULATION_FAILED, 111L to SIMULATION_FAILED, 112L to SIMULATION_FAILED,
            113L to SIMULATION_FAILED, 114L to SIMULATION_FAILED,
            201L to UNAUTHORIZED, 202L to SIMULATION_FAILED, 203L to NOT_A_RESIDENT, 204L to NOT_ELIGIBLE,
            205L to PROPOSAL_NOT_FOUND, 206L to INVALID_DURATION, 207L to INVALID_AMOUNT, 208L to ALREADY_VOTED,
            209L to PROPOSAL_CLOSED, 210L to PROPOSAL_CLOSED, 211L to SIMULATION_FAILED, 212L to SIMULATION_FAILED,
            301L to PROPOSAL_NOT_PASSED, 302L to SIMULATION_FAILED,
            401L to UNAUTHORIZED, 402L to REWARD_NOT_FOUND, 403L to INSUFFICIENT_POINTS, 404L to OUT_OF_STOCK,
            405L to NOT_FOUND, 406L to SIMULATION_FAILED, 407L to SIMULATION_FAILED, 408L to SIMULATION_FAILED,
            409L to SIMULATION_FAILED,
            501L to SIMULATION_FAILED, 502L to SIMULATION_FAILED, 503L to SIMULATION_FAILED,
        )
        assertEquals("un código por cada número de errors.json", fromFile.keys, expected.keys)
        for ((number, wanted) in expected) {
            val contractId = contractIdOf.getValue(fromFile.getValue(number).contract)
            assertEquals("#$number lanzado por su contrato", wanted, code(ChainFailure.Contract(contractId, number, "d")))
            assertEquals("#$number sin saber quién", wanted, code(ChainFailure.Contract(null, number, "d")))
            assertEquals(wanted, ContractErrors.codeForRaiz(number))
        }
    }

    /** [TM-PKT-46] Los de `pocket` no están en `errors.json`: se comparan con la interfaz que exporta. */
    @Test
    fun everyPocketNumberGivesItsCode() {
        val pocket = PocketFixtures.POCKET
        assertEquals(V2Fixtures.exported("pocket").errors, ContractErrors.POCKET.mapValues { it.value.name })
        val expected = mapOf(
            601L to POCKET_NOT_FOUND, 602L to POCKET_ID_TAKEN, 603L to SIMULATION_FAILED, 604L to INVALID_AMOUNT,
            605L to SIMULATION_FAILED, 606L to SIMULATION_FAILED, 607L to ENVELOPE_INVALID, 608L to ENVELOPE_USED,
            609L to ENVELOPE_INVALID, 610L to ENVELOPE_EXPIRED, 611L to REFUND_TOO_EARLY, 612L to POCKET_REFUNDED,
            613L to SIMULATION_FAILED,
        )
        assertEquals(ContractErrors.POCKET.keys, expected.keys)
        for ((number, wanted) in expected) {
            assertEquals("#$number lanzado por pocket", wanted, ContractErrors.code(ChainFailure.Contract(pocket, number, "d"), ASSET, ids, pocket))
            assertEquals("#$number sin saber quién", wanted, code(ChainFailure.Contract(null, number, "d")))
        }
        assertEquals("un 6xx de otro contrato", UNKNOWN, ContractErrors.code(ChainFailure.Contract(BLEND_POOL, 608L, "d"), ASSET, ids, pocket))
        assertEquals("un número que pocket no tiene", UNKNOWN, ContractErrors.code(ChainFailure.Contract(pocket, 104L, "d"), ASSET, ids, pocket))
        assertEquals(emptySet<Long>(), ContractErrors.POCKET.keys intersect (ContractErrors.RAIZ.keys + ContractErrors.TOKEN.keys))
        assertTrue("PocketExists" in ContractErrors.describe(ChainFailure.Contract(pocket, 602L, "d"), ASSET))
    }

    @Test
    fun everyTokenNumberGivesItsCode() {
        val expected = mapOf(
            1L to UNKNOWN, 2L to SIMULATION_FAILED, 3L to SIMULATION_FAILED, 4L to UNAUTHORIZED, 5L to UNAUTHORIZED,
            6L to NOT_FOUND, 7L to SIMULATION_FAILED, 8L to INVALID_AMOUNT, 9L to SIMULATION_FAILED,
            10L to INSUFFICIENT_BALANCE, 11L to UNAUTHORIZED, 12L to SIMULATION_FAILED, 13L to NO_TRUSTLINE,
            14L to SIMULATION_FAILED, 15L to SIMULATION_FAILED,
        )
        assertEquals(expected.keys, ContractErrors.TOKEN.keys)
        for ((number, wanted) in expected) {
            assertEquals("token #$number", wanted, code(ChainFailure.Contract(ASSET, number, "d")))
            assertEquals(wanted, ContractErrors.codeForToken(number))
        }
    }

    @Test
    fun tokenNumbersAreNotConfusedWithRaizOnes() {
        // El 10 del token no es un error del Pool, y el 104 del Pool no es del token.
        assertEquals(UNKNOWN, code(ChainFailure.Contract(POOL, 10L, "d")))
        assertEquals(UNKNOWN, code(ChainFailure.Contract(ASSET, 104L, "d")))
    }

    @Test
    fun withoutAContractANumberOfTheTokenIsTheTokens() {
        // El texto entero que da el RPC de testnet al simular un pago sin línea de confianza (17-dic-2026). El kit de las
        // wallets passkey no pasa nada más, y no dice quién lanzó el error.
        val failure = HostErrors.fromText("HostError: Error(Contract, #13)") as ChainFailure.Contract
        assertNull(failure.contractId)
        assertEquals(NO_TRUSTLINE, code(failure))
        assertTrue("TrustlineMissingError" in ContractErrors.describe(failure, ASSET))
        assertEquals("ningún número es de los dos", emptySet<Long>(), ContractErrors.TOKEN.keys intersect ContractErrors.RAIZ.keys)
    }

    @Test
    fun anUnknownNumberGivesTheGenericCode() {
        for (number in listOf(0L, 16L, 100L, 115L, 213L, 999L, Long.MAX_VALUE, -1L)) {
            assertEquals("#$number", UNKNOWN, code(ChainFailure.Contract(null, number, "d")))
            assertEquals("#$number del Pool", UNKNOWN, code(ChainFailure.Contract(POOL, number, "d")))
        }
        // Un contrato ajeno (el pool de Blend, una wallet) con un número que también usa RAÍZ.
        assertEquals(UNKNOWN, code(ChainFailure.Contract(BLEND_POOL, 104L, "d")))
        assertTrue(ContractErrors.describe(ChainFailure.Contract(null, 999L, "d"), ASSET).isNotBlank())
    }

    @Test
    fun otherFailuresGiveTheirCodes() {
        assertEquals(UNAUTHORIZED, code(ChainFailure.Host("Auth", "d")))
        assertEquals(SIMULATION_FAILED, code(ChainFailure.Host("Budget", "d")))
        assertEquals(NETWORK_ERROR, code(ChainFailure.Network("d")))
        assertEquals(NETWORK_ERROR, code(ChainFailure.Expired("aa", "d")))
        assertEquals(UNKNOWN, code(ChainFailure.Rejected("d")))
        assertEquals(PASSKEY_CANCELLED, code(ChainFailure.Cancelled("d")))
        assertEquals(PARSE_ERROR, code(ChainFailure.Malformed("d")))
        assertEquals(NOT_FOUND, code(ChainFailure.Config(NOT_FOUND, "d")))
    }

    @Test
    fun theDiagnosticNamesTheError() {
        assertTrue(ContractErrors.describe(ChainFailure.Contract(POOL, 104L, "d"), ASSET).contains("MerchantNotFound"))
        assertTrue(ContractErrors.describe(ChainFailure.Contract(ASSET, 10L, "d"), ASSET).contains("BalanceError"))
    }

    // ── Eventos de diagnóstico del host ─────────────────────────────────────────────────────────

    private fun diagnostic(contractId: String?, topics: List<SCValXdr>, data: SCValXdr = Scv.toVoid()) = DiagnosticEventXdr(
        inSuccessfulContractCall = false,
        event = ContractEventXdr(
            ext = ExtensionPointXdr.Void,
            contractId = contractId?.let { ContractIDXdr(HashXdr(StrKey.decodeContract(it))) },
            type = ContractEventTypeXdr.DIAGNOSTIC,
            body = ContractEventBodyXdr.V0(ContractEventV0Xdr(topics, data)),
        ),
    )

    private fun contractError(number: UInt) = SCValXdr.Error(SCErrorXdr.ContractCode(Uint32Xdr(number)))

    private val fnCall = diagnostic(null, listOf(Scv.toSymbol("fn_call"), Scv.toBytes(ByteArray(32)), Scv.toSymbol("pay_merchant")))

    @Test
    fun theFirstErrorEventGivesTheNumberAndWhoRaisedIt() {
        val events = listOf(
            fnCall,
            diagnostic(ASSET, listOf(Scv.toSymbol("error"), contractError(10u)), Scv.toString("balance is not sufficient to spend")),
            diagnostic(POOL, listOf(Scv.toSymbol("error"), contractError(10u)), Scv.toString("escalating error to VM trap")),
        )
        val failure = HostErrors.fromDiagnostics(events) as ChainFailure.Contract
        assertEquals(ASSET, failure.contractId)
        assertEquals(10L, failure.number)
        assertEquals(INSUFFICIENT_BALANCE, code(failure))
    }

    @Test
    fun aHostErrorKeepsItsType() {
        val auth = SCValXdr.Error(SCErrorXdr.Code(SCErrorTypeXdr.SCE_AUTH, SCErrorCodeXdr.SCEC_INVALID_ACTION))
        val failure = HostErrors.fromDiagnostics(listOf(fnCall, diagnostic(null, listOf(Scv.toSymbol("error"), auth))))
        assertEquals("Auth", (failure as ChainFailure.Host).type)
        assertNull(HostErrors.fromDiagnostics(listOf(fnCall)))
    }

    @Test
    fun withoutDiagnosticsTheTextIsRead() {
        val contract = HostErrors.fromText("HostError: Error(Contract, #104)\n\nEvent log (newest first): …") as ChainFailure.Contract
        assertNull(contract.contractId)
        assertEquals(104L, contract.number)
        assertEquals("Auth", (HostErrors.fromText("HostError: Error(Auth, InvalidAction)") as ChainFailure.Host).type)
        assertNull(HostErrors.fromText("transaction simulation failed"))
        assertTrue(HostErrors.classify(null, "algo raro") is ChainFailure.Rejected)
    }
}
