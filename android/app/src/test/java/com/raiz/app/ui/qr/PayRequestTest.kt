package com.raiz.app.ui.qr

import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Lo que sale del QR de un comercio. Lo leen Inicio y Pagar sin señal. */
class PayRequestTest {

    @Test
    fun `una orden de cobro trae el comercio y el monto`() {
        assertEquals(PayRequest(MERCHANT, 125_000_000), PayRequest.read("raiz:pay?to=$MERCHANT&amount=125000000"))
        assertEquals("también una wallet passkey", PayRequest(PAYER, 1), PayRequest.read(" raiz:pay?amount=1&to=$PAYER\n"))
    }

    @Test
    fun `una direccion sola es un cobro sin monto`() {
        assertEquals(PayRequest(MERCHANT), PayRequest.read(MERCHANT))
        assertEquals(PayRequest(PAYER), PayRequest.read("$PAYER "))
    }

    /** Sin señal no hay nadie más que diga que la dirección está mal, y el sobre se firmaría para ella. */
    @Test
    fun `una direccion con una letra cambiada no vale`() {
        val wrong = MERCHANT.dropLast(1) + if (MERCHANT.last() == 'A') 'B' else 'A'
        assertNull(PayRequest.read(wrong))
        assertNull(PayRequest.read("raiz:pay?to=$wrong&amount=1"))
    }

    @Test
    fun `lo demas no es una orden de cobro`() {
        listOf(
            "", "hola", "https://raizapp.xyz", "raiz:pay?", "raiz:pay?to=$MERCHANT", "raiz:pay?to=$MERCHANT&amount=0",
            "raiz:pay?to=$MERCHANT&amount=-5", "raiz:pay?to=$MERCHANT&amount=1.5", "raiz:pay?amount=1", "raiz:env/1/AAAA",
        ).forEach { assertNull(it, PayRequest.read(it)) }
    }
}
