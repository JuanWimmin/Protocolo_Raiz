package com.raiz.app.ui.wallet

import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.pocket.Envelopes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A dónde lleva lo que se escanea desde Inicio. */
class HomeScanTest {
    private val opened = mutableListOf<String>()

    private fun scan(text: String, paysOffline: Boolean = false): Boolean = openScanned(
        text = text,
        paysOffline = paysOffline,
        onEnvelope = { opened += it },
        onPayOffline = { merchant, amount -> opened += "sin señal, a $merchant: $amount" },
        onPay = { merchant, amount -> opened += "a $merchant: $amount" },
    )

    /** [TM-PKT-206] Quien lo escanea no tiene por qué ser el comercio: puede estar ayudándole a cobrar. */
    @Test
    fun `un pago sin señal va a su pantalla, haya señal o no`() {
        val payment = Envelopes.first.encode()
        assertTrue(scan(payment))
        assertTrue(scan(payment, paysOffline = true))
        assertEquals(listOf(payment, payment), opened)
    }

    @Test
    fun `al comercio de un QR se le paga, y sin señal con un pago sin señal`() {
        assertTrue(scan(MERCHANT))
        assertTrue(scan("raiz:pay?to=$MERCHANT&amount=5"))
        assertTrue(scan("raiz:pay?to=$MERCHANT&amount=5", paysOffline = true))
        assertEquals(listOf("a $MERCHANT: null", "a $MERCHANT: 5", "sin señal, a $MERCHANT: 5"), opened)
    }

    @Test
    fun `lo que no se reconoce no abre nada`() {
        assertFalse(scan("https://raizapp.xyz"))
        assertFalse(scan("raiz:sobre:2:", paysOffline = true))
        assertEquals(emptyList<String>(), opened)
    }
}
