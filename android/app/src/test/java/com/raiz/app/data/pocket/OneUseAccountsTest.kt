package com.raiz.app.data.pocket

import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.PayerWorld.Companion.codeOf
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Las cuentas con las que un teléfono cobra cuando el relayer no lo hace. */
class OneUseAccountsTest {
    private val funded = mutableListOf<String>()
    private var answer: RaizResult<Unit> = RaizResult.Success(Unit)
    private val accounts = FriendbotAccounts { account ->
        funded += account
        answer
    }

    /** [TM-PKT-249] Con una sola cuenta para todo, cualquiera vería qué cobros salieron del mismo teléfono. */
    @Test
    fun `cada cobro sale de una cuenta nueva, que firma la misma que recibio los XLM`() = runTest {
        val created = List(3) { ok(accounts.create()).accountId }
        assertEquals(funded, created)
        assertEquals(3, created.toSet().size)
    }

    @Test
    fun `sin Friendbot no hay cuenta`() = runTest {
        answer = RaizResult.Error(RaizErrorCode.NETWORK_ERROR, "Friendbot no contesta")
        assertEquals(RaizErrorCode.NETWORK_ERROR, codeOf(accounts.create()))
    }
}
