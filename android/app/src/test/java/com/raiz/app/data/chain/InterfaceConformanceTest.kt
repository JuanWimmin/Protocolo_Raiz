package com.raiz.app.data.chain

import com.raiz.app.data.chain.V2Fixtures.ExportedFunction
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.V2Fixtures.contractName
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.soneso.stellar.sdk.scval.Scv
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test 1 del encargo: todo lo que sale por la puerta (falsa) se compara con la interfaz que exporta
 * cada Wasm (`interface/<contrato>.json`): nombre de la función, número, orden y nombre de los
 * argumentos, tipo `SCVal` de cada uno contra el declarado, y que el decodificador del retorno
 * acepta el tipo declarado y rechaza otro.
 */
class InterfaceConformanceTest {
    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)
    private val governance = GovernanceClient(fake, V2Fixtures.source)
    private val treasury = TreasuryClient(fake, V2Fixtures.source)
    private val rewards = RewardsClient(fake, V2Fixtures.source)
    private val yieldSource = YieldSourceClient(fake, V2Fixtures.source)
    private val signer = FakeSigner(V2Fixtures.SIGNER)

    private val specs: Map<String, List<FunctionSpec>> = mapOf(
        "pool" to PoolClient.FUNCTIONS,
        "governance" to GovernanceClient.FUNCTIONS,
        "treasury" to TreasuryClient.FUNCTIONS,
        "rewards" to RewardsClient.FUNCTIONS,
        "yield_adapter" to YieldSourceClient.FUNCTIONS,
    )

    /** Cada operación de los clientes que llama a un contrato, con argumentos de ejemplo. */
    private val reads: List<Pair<String, suspend () -> RaizResult<*>>> = listOf(
        "pool.config" to { pool.config() },
        "pool.get_territory" to { pool.getTerritory(TERRITORY) },
        "pool.list_territories" to { pool.listTerritories() },
        "pool.get_merchant" to { pool.getMerchant(MERCHANT) },
        "pool.list_merchants" to { pool.listMerchants(TERRITORY) },
        "pool.get_pool_balance" to { pool.getPoolBalance(TERRITORY) },
        "pool.get_vault_shares" to { pool.getVaultShares(TERRITORY) },
        "pool.get_vault_value" to { pool.getVaultValue(TERRITORY) },
        "pool.pay_merchant (cotización)" to { pool.quotePayMerchant(PAYER, MERCHANT, 42_000_000L, true) },
        "governance.get_credential" to { governance.getCredential(MERCHANT) },
        "governance.get_census" to { governance.getCensus(TERRITORY) },
        "governance.get_proposal" to { governance.getProposal(3L) },
        "governance.list_active_proposals" to { governance.listActiveProposals(TERRITORY) },
        "treasury.get_execution_log" to { treasury.getExecutionLog(TERRITORY) },
        "treasury.get_execution" to { treasury.getExecution(0L) },
        "treasury.get_execution_count" to { treasury.getExecutionCount(TERRITORY) },
        "rewards.get_points" to { rewards.getPoints(PAYER) },
        "rewards.list_rewards" to { rewards.listRewards(TERRITORY) },
        "yield_adapter.apy_hint" to { yieldSource.apyHintBps() },
    )

    private val writes: List<Pair<String, suspend () -> RaizResult<*>>> = listOf(
        "pool.pay_merchant" to { pool.payMerchant(signer, MERCHANT, 42_000_000L, true) },
        "governance.create_proposal" to {
            governance.createProposal(signer, TERRITORY, "Arreglar el parque", 3_000_000L, MERCHANT, 7L)
        },
        "governance.vote" to { governance.vote(signer, 3L, true) },
        "governance.tally" to { governance.tally(signer, 3L) },
        "treasury.execute_proposal" to { treasury.executeProposal(signer, 3L) },
        "rewards.redeem" to { rewards.redeem(signer, 1L) },
    )

    private fun declared(call: ContractCall): ExportedFunction {
        val contract = contractName(call.contractId)
        return V2Fixtures.exported(contract).functions[call.function]
            ?: throw AssertionError("$contract no exporta ${call.function}")
    }

    /** La puerta falsa contesta con un valor del tipo que declara el contrato para esa función. */
    private fun answerWithDeclaredOutput() {
        fake.anySimulation = { call -> ChainResult.Ok(V2Fixtures.sample(declared(call).output, contractName(call.contractId))) }
        fake.anySubmission = { call, _ ->
            val value = V2Fixtures.sample(declared(call).output, contractName(call.contractId))
            ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(value, emptyList()), FakeContractInvoker.TX_HASH, FakeContractInvoker.LEDGER))
        }
    }

    /** Lo que no cuadra entre una llamada y la función que exporta su contrato. */
    private fun problems(call: ContractCall, exported: Map<String, ExportedFunction>): List<String> {
        val function = exported[call.function] ?: return listOf("${call.function}: el contrato no la exporta")
        val problems = mutableListOf<String>()
        val sent = call.args.map { it.name }
        val wanted = function.inputs.map { it.name }
        if (sent != wanted) problems += "${call.function}: argumentos $sent y el contrato declara $wanted"
        call.args.zip(function.inputs).forEach { (arg, param) ->
            if (!param.type.accepts(arg.value)) problems += "${call.function}.${param.name}: ${arg.value.discriminant} no es ${param.type}"
        }
        return problems
    }

    private fun problems(call: ContractCall) = problems(call, V2Fixtures.exported(contractName(call.contractId)).functions)

    @Test
    fun everyCallMatchesTheExportedInterfaceAndItsReturnDecodes() = runTest {
        answerWithDeclaredOutput()
        for ((label, operation) in reads + writes) {
            val before = fake.calls.size
            val result = operation()
            assertTrue("$label: $result", result is RaizResult.Success)
            if (label in writes.map { it.first }) {
                assertTrue("$label: $result", (result as RaizResult.Success).data is TxOutcome.Confirmed<*>)
            }
            val made = fake.calls.drop(before)
            assertTrue("$label no llamó al contrato", made.isNotEmpty())
            made.forEach { call -> assertEquals(label, emptyList<String>(), problems(call)) }
        }
        val invoked = fake.calls.map { "${contractName(it.contractId)}.${it.function}" }.toSet()
        val inClients = specs.flatMap { (contract, list) -> list.map { "$contract.${it.name}" } }.toSet()
        assertEquals("cada función de los clientes se invoca", inClients, invoked)
    }

    @Test
    fun functionSpecsAreTheExportedOnes() {
        for ((contract, list) in specs) {
            val exported = V2Fixtures.exported(contract).functions
            for (spec in list) {
                val function = exported[spec.name]
                assertNotNull("$contract no exporta ${spec.name}", function)
                assertEquals("$contract.${spec.name}: argumentos", function!!.inputs, spec.inputs)
                assertEquals("$contract.${spec.name}: retorno", function.output, spec.output)
                assertEquals("$contract.${spec.name}: Result", function.fallible, spec.fallible)
            }
        }
    }

    @Test
    fun structsUnionsAndEventsAreTheExportedOnes() {
        val structs = mapOf(
            "pool" to PoolClient.STRUCTS,
            "governance" to GovernanceClient.STRUCTS,
            "treasury" to TreasuryClient.STRUCTS,
            "rewards" to RewardsClient.STRUCTS,
        )
        for ((contract, list) in structs) {
            val exported = V2Fixtures.exported(contract).structs
            for (spec in list) {
                assertEquals("$contract.${spec.name}", exported[spec.name]?.toSet(), spec.fields.toSet())
            }
        }
        assertEquals(V2Fixtures.exported("governance").unions["ProposalStatus"], GovernanceClient.PROPOSAL_STATUS.cases)
        val events = mapOf("pool" to PoolClient.EVENTS, "governance" to GovernanceClient.EVENTS, "treasury" to TreasuryClient.EVENTS)
        for ((contract, list) in events) {
            for (spec in list) {
                val event = V2Fixtures.exported(contract).events[spec.name]
                assertNotNull("$contract no exporta ${spec.name}", event)
                assertEquals(listOf(spec.prefix), event!!.prefix)
                assertEquals("${spec.name}: temas", event.topics, spec.topics)
                assertEquals("${spec.name}: datos", event.data.toSet(), spec.data.toSet())
                assertEquals("map", event.dataFormat)
            }
        }
    }

    /**
     * C6 dio a los cinco contratos `upgrade(new_wasm_hash)`, `version()` y el evento `upgraded`.
     * Ningún cliente los envuelve, a propósito: `upgrade` es del admin, que firma en frío (D-23 y
     * D-26), y ni la app ni el relayer lo llaman; `version()` (devuelve 2, D-49) no lo usa ninguna
     * función de la app en 9.4. Si un cliente llegara a declarar alguno de los dos, este test falla
     * y obliga a revisar la decisión.
     */
    @Test
    fun upgradeAndVersionAreExportedButNoClientWrapsThem() {
        for (contract in V2Fixtures.CONTRACTS) {
            val exported = V2Fixtures.exported(contract)
            assertEquals(
                "$contract.upgrade",
                ExportedFunction("upgrade", listOf(Param("new_wasm_hash", ScType.BytesN(32))), ScType.Void, fallible = true),
                exported.functions["upgrade"],
            )
            assertEquals("$contract.version", ExportedFunction("version", emptyList(), ScType.U32, fallible = false), exported.functions["version"])
            val upgraded = exported.events["Upgraded"]
            assertNotNull("$contract no exporta Upgraded", upgraded)
            assertEquals(listOf("upgraded"), upgraded!!.prefix)
            assertEquals(listOf(Param("wasm_hash", ScType.BytesN(32))), upgraded.data)
        }
        val wrapped = specs.values.flatten().map { it.name }.toSet()
        assertEquals(emptySet<String>(), wrapped intersect setOf("upgrade", "version"))
    }

    @Test
    fun aRenamedArgumentIsCaught() = runTest {
        fake.simulateReturns("pay_merchant", Scv.toInt128(com.ionspin.kotlin.bignum.integer.BigInteger.fromLong(840_000L)))
        pool.quotePayMerchant(PAYER, MERCHANT, 42_000_000L, true)
        val call = fake.calls.single()
        val exported = V2Fixtures.exported("pool").functions
        assertEquals(emptyList<String>(), problems(call, exported))
        // Si mañana el contrato llama `from` a `payer`, la comparación lo dice.
        val original = exported.getValue("pay_merchant")
        val renamed = original.copy(inputs = listOf(Param("from", ScType.Address)) + original.inputs.drop(1))
        assertTrue(problems(call, exported + ("pay_merchant" to renamed)).isNotEmpty())
        assertTrue(renamed.inputs != PoolClient.PAY_MERCHANT.inputs)
    }

    @Test
    fun aDecoderRejectsAnotherReturnType() = runTest {
        fake.anySimulation = { call ->
            ChainResult.Ok(if (declared(call).output == ScType.Void) Scv.toUint32(1u) else Scv.toSymbol("otra_forma"))
        }
        fake.anySubmission = { call, _ ->
            val value = if (declared(call).output == ScType.Void) Scv.toUint32(1u) else Scv.toSymbol("otra_forma")
            ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(value, emptyList()), FakeContractInvoker.TX_HASH, FakeContractInvoker.LEDGER))
        }
        for ((label, operation) in reads) {
            val result = operation()
            assertTrue("$label: $result", result is RaizResult.Error && result.code == RaizErrorCode.PARSE_ERROR)
        }
        for ((label, operation) in writes) {
            val result = operation()
            // La transacción entró: el valor ilegible no la convierte en un error que invite a repetirla.
            assertEquals(label, RaizResult.Success(TxOutcome.ConfirmedUnreadable(FakeContractInvoker.TX_HASH, FakeContractInvoker.LEDGER)), result)
        }
    }

    @Test
    fun aCallWithAnArgumentOfAnotherTypeIsAProgrammingError() {
        assertThrows(IllegalArgumentException::class.java) {
            PoolClient.PAY_MERCHANT.call(POOL, ScWrite.address(PAYER), ScWrite.address(MERCHANT), ScWrite.u64(1L), ScWrite.bool(true))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GovernanceClient.VOTE.call(GOVERNANCE, ScWrite.address(PAYER), ScWrite.u64(1L))
        }
    }
}
