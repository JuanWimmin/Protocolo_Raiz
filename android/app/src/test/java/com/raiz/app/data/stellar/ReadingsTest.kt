package com.raiz.app.data.stellar

import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** El saldo de Inicio y de Perfil: perder la red no lo pone a cero. */
class ReadingsTest {

    private val noNetwork = RaizResult.Error(RaizErrorCode.NETWORK_ERROR, "sin red")

    @Test
    fun `lo que no se pudo leer no se emite`() = runTest {
        val answers = ArrayDeque(
            listOf(noNetwork, RaizResult.Success(200_000_000L), noNetwork, noNetwork, RaizResult.Success(0L)),
        )
        val shown = readings(intervalMs = 5_000L) { answers.removeFirst() }.take(2).toList()
        assertEquals(listOf(200_000_000L, 0L), shown)
        assertEquals("pregunta otra vez a los cinco segundos, también tras un fallo", 20_000L, currentTime)
    }

    @Test
    fun `que la cuenta no exista si es un dato`() = runTest {
        val shown = readings<ClassicAccountSnapshot?>(intervalMs = 5_000L) { RaizResult.Success(null) }.take(1).toList()
        assertEquals(listOf<ClassicAccountSnapshot?>(null), shown)
    }
}
