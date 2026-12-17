package com.raiz.app.data.chain

import com.raiz.app.data.chain.FakeContractInvoker.Companion.LEDGER
import com.raiz.app.data.chain.FakeContractInvoker.Companion.TX_HASH
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.REWARDS
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.V2Fixtures.TREASURY
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.ProposalStatus
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C5: las escrituras de gobernanza y premios desde una wallet passkey. Cada una tiene su variante por
 * el kit de smart accounts (como `PoolClient.payMerchant` de C2), con los mismos argumentos que la de
 * la cuenta `G…`; el resultado sale de la transacción leída por su hash. Y `hasVoted`, que sabe si
 * una dirección ya votó simulando su voto, sin firmar ni enviar nada.
 */
class SmartAccountGovernanceTest {
    private val fake = FakeContractInvoker()
    private val governance = GovernanceClient(fake, V2Fixtures.source)
    private val treasury = TreasuryClient(fake, V2Fixtures.source)
    private val rewards = RewardsClient(fake, V2Fixtures.source)

    private fun status(name: String) = Scv.toVec(listOf(Scv.toSymbol(name)))

    @Test
    fun `cada variante passkey lleva los mismos argumentos que la de la cuenta`() = runTest {
        // La misma dirección por los dos caminos: la puerta solo firma con cuentas G…, y el kit no mira.
        val account = FakeSigner(SIGNER)
        val kit = FakeSmartAccountCaller(SIGNER)
        fake.anySubmission = { _, _ -> ChainResult.Ok(TxOutcome.Pending(TX_HASH)) }
        fake.onTransaction = { ChainResult.Ok(TxOutcome.Pending(it)) }

        governance.vote(account, 7L, true)
        governance.vote(kit, 7L, true)
        governance.createProposal(account, TERRITORY, "Pintar el mural", 5_700_000L, RECIPIENT, 7L)
        governance.createProposal(kit, TERRITORY, "Pintar el mural", 5_700_000L, RECIPIENT, 7L)
        governance.tally(account, 7L)
        governance.tally(kit, 7L)
        treasury.executeProposal(account, 7L)
        treasury.executeProposal(kit, 7L)
        rewards.redeem(account, 3L)
        rewards.redeem(kit, 3L)

        val signed = fake.records.filterIsInstance<FakeContractInvoker.Submitted>().map { it.call.asXdr() }
        assertEquals(signed, kit.calls.map { it.asXdr() })
        assertEquals(listOf("vote", "create_proposal", "tally", "execute_proposal", "redeem"), kit.calls.map { it.function })
    }

    @Test
    fun `el voto passkey va por el kit y su resultado se lee por hash`() = runTest {
        val kit = FakeSmartAccountCaller(PAYER)
        fake.transactionConfirms(Scv.toVoid())

        assertEquals(RaizResult.Success(TxOutcome.Confirmed(Unit, TX_HASH, LEDGER)), governance.vote(kit, 7L, false))
        assertEquals(
            GovernanceClient.VOTE.call(GOVERNANCE, ScWrite.address(PAYER), ScWrite.u64(7L), ScWrite.bool(false)).asXdr(),
            kit.calls.single().asXdr(),
        )
        // La puerta solo lee la transacción por su hash: no simula, no firma, no envía.
        assertEquals(listOf<FakeContractInvoker.Record>(FakeContractInvoker.TransactionRead(TX_HASH)), fake.records)
    }

    @Test
    fun `crear contar ejecutar y canjear con passkey devuelven lo que dice la transaccion`() = runTest {
        val kit = FakeSmartAccountCaller(PAYER)

        fake.transactionConfirms(Scv.toUint64(12uL))
        assertEquals(
            RaizResult.Success(TxOutcome.Confirmed(12L, TX_HASH, LEDGER)),
            governance.createProposal(kit, TERRITORY, "Pintar el mural", 5_700_000L, RECIPIENT, 14L),
        )
        assertEquals(
            GovernanceClient.CREATE_PROPOSAL.call(
                GOVERNANCE,
                ScWrite.address(PAYER),
                ScWrite.bytes32(TERRITORY),
                ScWrite.string("Pintar el mural"),
                ScWrite.i128(5_700_000L),
                ScWrite.address(RECIPIENT),
                ScWrite.u32(14L),
            ).asXdr(),
            kit.calls.last().asXdr(),
        )

        fake.transactionConfirms(status("Passed"))
        assertEquals(RaizResult.Success(TxOutcome.Confirmed(ProposalStatus.PASSED, TX_HASH, LEDGER)), governance.tally(kit, 7L))
        assertEquals(GovernanceClient.TALLY.call(GOVERNANCE, ScWrite.u64(7L)).asXdr(), kit.calls.last().asXdr())

        fake.transactionConfirms(Scv.toVoid())
        assertEquals(RaizResult.Success(TxOutcome.Confirmed(Unit, TX_HASH, LEDGER)), treasury.executeProposal(kit, 7L))
        assertEquals(TreasuryClient.EXECUTE_PROPOSAL.call(TREASURY, ScWrite.u64(7L)).asXdr(), kit.calls.last().asXdr())

        fake.transactionConfirms(Scv.toUint64(77uL))
        assertEquals(RaizResult.Success(TxOutcome.Confirmed(77L, TX_HASH, LEDGER)), rewards.redeem(kit, 3L))
        assertEquals(RewardsClient.REDEEM.call(REWARDS, ScWrite.address(PAYER), ScWrite.u64(3L)).asXdr(), kit.calls.last().asXdr())
    }

    @Test
    fun `un monto de 0 no llega al kit`() = runTest {
        val kit = FakeSmartAccountCaller(PAYER)

        val result = governance.createProposal(kit, TERRITORY, "Pintar el mural", 0L, RECIPIENT, 7L)

        assertEquals(RaizErrorCode.INVALID_AMOUNT, (result as RaizResult.Error).code)
        assertTrue(kit.calls.isEmpty())
        assertTrue(fake.records.isEmpty())
    }

    @Test
    fun `si ya voto se sabe simulando su voto sin firmar nada`() = runTest {
        fake.simulateReturns("vote", Scv.toVoid())
        assertEquals(RaizResult.Success(false), governance.hasVoted(PAYER, 7L))

        fake.simulateFails("vote", 208L, GOVERNANCE)
        assertEquals(RaizResult.Success(true), governance.hasVoted(PAYER, 7L))

        // Otro error del contrato no es un sí ni un no: vuelve con su código.
        fake.simulateFails("vote", 209L, GOVERNANCE)
        assertEquals(RaizErrorCode.PROPOSAL_CLOSED, (governance.hasVoted(PAYER, 7L) as RaizResult.Error).code)

        assertTrue("solo simula", fake.records.all { it is FakeContractInvoker.Simulated })
        val simulated = fake.records.filterIsInstance<FakeContractInvoker.Simulated>().first().call
        assertEquals(ScWrite.address(PAYER).toXdrBase64(), simulated.argXdr("resident"))
        assertEquals(ScWrite.u64(7L).toXdrBase64(), simulated.argXdr("proposal_id"))
    }
}
