package com.raiz.app.ui.cobros

import android.content.Context
import com.raiz.app.R
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.EnvelopeCheck
import com.raiz.app.data.pocket.Refusal
import com.raiz.app.ui.cobros.CollectSamples.waiting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Por qué no se acepta un pago, y qué hacer entonces. */
@RunWith(RobolectricTestRunner::class)
class CollectTextsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    /** [TM-PKT-194] Los once que se comprueban sin señal, y los que solo puede dar la red. */
    @Test
    fun `cada uno de los once motivos tiene su texto`() {
        assertEquals(11, EnvelopeCheck.Reason.entries.size)
        assertTrue(Refusal.entries.map { it.name }.containsAll(EnvelopeCheck.Reason.entries.map { it.name }))
        for (language in AppLanguage.entries) {
            RuntimeEnvironment.setQualifiers("+$language")
            val texts = Refusal.entries.associateWith { context.getString(it.text) }
            assertEquals("$language: ninguno se repite", texts.size, texts.values.toSet().size)
            assertTrue("$language: ninguno está vacío", texts.values.all { it.isNotBlank() })
        }
    }

    /** «Actívalo en Inicio» no sirve si esa pestaña se llama de otra forma. */
    @Test
    fun `las pantallas se nombran como se llaman`() {
        for (language in AppLanguage.entries) {
            RuntimeEnvironment.setQualifiers("+$language")
            val places = mapOf(
                R.string.components_nav_profile to listOf(R.string.collect_account_not_merchant, R.string.collect_problem_not_merchant),
                R.string.components_nav_home to listOf(R.string.collect_account_no_usdc, R.string.collect_problem_no_usdc, R.string.collect_checks_no_usdc),
            )
            for ((place, texts) in places) for (text in texts) {
                assertTrue("$language: «${context.getString(text)}»", " ${context.getString(place)}" in context.getString(text))
            }
        }
    }

    /** [TM-PKT-222] Quien ayuda cobra para la misma cuenta, y cuenta con el mismo servicio y la misma reserva. */
    @Test
    fun `se propone otro telefono solo cuando puede servir`() {
        val now = waiting.acceptedAtMillis
        val (stuck, alone) = RaizErrorCode.entries.partition { waiting.copy(problem = it).isStuck(now) }
        assertEquals(
            setOf(RaizErrorCode.NO_TRUSTLINE, RaizErrorCode.MERCHANT_NOT_FOUND, RaizErrorCode.OUTCOME_UNKNOWN, RaizErrorCode.OFFLINE_PAYMENTS_OFF),
            alone.toSet(),
        )
        assertTrue("puede ser el cupo de este teléfono", RaizErrorCode.RATE_LIMITED in stuck)
        assertTrue("con todos hay que mirar por qué", RaizErrorCode.entries.all { waiting.copy(problem = it).isTroubled(now) })
        assertFalse(waiting.isTroubled(now))
    }

    /** «No aceptes este pago» se dice solo cuando no vale. Si lo que falla es este teléfono o su cuenta, se dice qué hacer. */
    @Test
    fun `lo que hay que hacer depende del motivo`() {
        val advice = Refusal.entries.groupBy { it.advice }
        assertEquals(listOf(Refusal.FORMAT), advice[Advice.SCAN_AGAIN])
        assertEquals(listOf(Refusal.EXPIRED, Refusal.NO_ESTIMATE, Refusal.UNCONFIRMED), advice[Advice.CHECK_ONLINE])
        assertEquals(listOf(Refusal.MERCHANT), advice[Advice.ANOTHER_MERCHANT])
        assertEquals(listOf(Refusal.NOT_A_MERCHANT, Refusal.CANNOT_RECEIVE), advice[Advice.FIX_ACCOUNT])
        assertEquals(
            listOf("FIELD", "CONTRACT", "OPERATOR_KEY", "RECEIPT", "SIGNATURE", "CAP", "WINDOW", "SEEN", "KEY", "USED", "REFUNDED", "TOO_LATE"),
            advice[Advice.REFUSE]?.map { it.name },
        )
    }
}
