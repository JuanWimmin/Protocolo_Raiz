package com.raiz.app.ui.profile

import com.raiz.app.data.model.RoleContext
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.model.UserRole.MERCHANT
import com.raiz.app.data.model.UserRole.RESIDENT
import com.raiz.app.data.model.UserRole.TOURIST
import com.raiz.app.data.model.WalletAuthMethod
import com.raiz.app.data.model.WalletState
import org.junit.Assert.assertEquals
import org.junit.Test

/** El rol que enseña el perfil: manda la red y, mientras no conteste, un comercio sigue siendo comercio. */
class ProfileRoleTest {
    /** Lo que devuelve `RoleResolver` cuando no pudo leer la red. */
    private val noNetwork = RoleContext(TOURIST, confirmed = false)

    private val wallet = WalletState("G…", usdcBalanceStroops = null, xlmBalanceStroops = 0, points = null, WalletAuthMethod.SEED_PHRASE)

    private fun shown(detected: RoleContext?, saved: UserRole?) =
        ProfileUiState(wallet, detectedRole = detected, savedRole = saved).effectiveRole

    @Test
    fun `sin red, un comercio no sale como pagador`() {
        assertEquals("aún no se ha preguntado", MERCHANT, shown(null, saved = MERCHANT))
        assertEquals("la red no contestó", MERCHANT, shown(noNetwork, saved = MERCHANT))
    }

    @Test
    fun `lo que dice la red manda sobre lo guardado`() {
        for (saved in UserRole.entries + null) {
            for (role in UserRole.entries) assertEquals("guardado: $saved", role, shown(RoleContext(role), saved))
        }
    }

    @Test
    fun `residente se puede elegir antes de serlo, así que sin red no se enseña`() {
        assertEquals(TOURIST, shown(null, saved = RESIDENT))
        assertEquals(TOURIST, shown(noNetwork, saved = RESIDENT))
    }

    @Test
    fun `sin nada guardado se enseña pagador`() {
        for (saved in listOf(null, TOURIST)) {
            assertEquals(TOURIST, shown(null, saved))
            assertEquals(TOURIST, shown(noNetwork, saved))
        }
    }
}
