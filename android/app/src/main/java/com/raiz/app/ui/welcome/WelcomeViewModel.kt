package com.raiz.app.ui.welcome

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.abbreviated
import com.raiz.app.data.stellar.WalletManager
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Estado compartido por las 3 pantallas del flujo Welcome.
 *
 * - `generatedWords`: las 12 palabras nuevas mostradas en CreateWalletScreen.
 *   Solo se llenan cuando el usuario elige "Crear wallet".
 * - `creating` / `importing`: spinner mientras se deriva el KeyPair y se
 *   persiste en SecureWalletStore.
 * - `error`: el texto cuando algo falla (seed inválida, derivación, etc.): el de su código de
 *   error o el de la validación; el mensaje técnico queda en el registro.
 * - `walletReady`: cuando es true, MainActivity navega a `wallet/` con popUpTo.
 */
data class WelcomeUiState(
    val generatedWords: List<String> = emptyList(),
    val generating: Boolean = false,
    val saving: Boolean = false,
    val error: UiText? = null,
    val walletReady: Boolean = false,
)

@HiltViewModel
class WelcomeViewModel @Inject constructor(
    private val walletManager: WalletManager,
) : ViewModel() {

    private val _state = MutableStateFlow(WelcomeUiState())
    val state: StateFlow<WelcomeUiState> = _state.asStateFlow()

    /** Llamado al entrar a CreateWalletScreen — genera 12 palabras BIP-39, si aún no las hay. */
    fun generateNewSeed() {
        if (_state.value.generatedWords.isEmpty()) regenerateSeed()
    }

    /** El botón "Regenerar": otras 12 palabras en lugar de las que hay. */
    fun regenerateSeed() {
        if (_state.value.generating || _state.value.saving) return
        _state.update { it.copy(generating = true, error = null) }
        viewModelScope.launch {
            when (val r = walletManager.generateSeedPhrase()) {
                is RaizResult.Success -> _state.update {
                    it.copy(generating = false, generatedWords = r.data)
                }
                // En pantalla, el texto de su código (strings_errors.xml); el mensaje técnico,
                // al registro.
                is RaizResult.Error -> {
                    Log.e(TAG, "generateSeedPhrase falló: ${r.code} — ${r.message}")
                    _state.update { it.copy(generating = false, error = r.code.toUiText()) }
                }
            }
        }
    }

    /**
     * Persiste las 12 palabras generadas y deriva la cuenta.
     * Se llama tras "Ya las guardé" en CreateWalletScreen.
     */
    fun confirmCreate() {
        val words = _state.value.generatedWords
        if (words.size != 12) {
            _state.update { it.copy(error = UiText.Resource(R.string.welcome_seed_error_missing_words)) }
            return
        }
        persist(words)
    }

    /**
     * Importa una wallet existente desde 12 palabras tipeadas por el usuario.
     * Hace trim + lowercase + split en blancos.
     */
    fun importWallet(rawPhrase: String) {
        val words = rawPhrase
            .lowercase()
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        if (words.size !in setOf(12, 24)) {
            _state.update {
                it.copy(error = UiText.Resource(R.string.welcome_import_error_word_count))
            }
            return
        }
        persist(words)
    }

    private fun persist(words: List<String>) {
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            when (val r = walletManager.saveWallet(words)) {
                is RaizResult.Success -> {
                    Log.i(TAG, "Wallet creada/importada: ${r.data.publicKey.abbreviated()}")
                    _state.update { it.copy(saving = false, walletReady = true) }
                }
                // En pantalla, el texto de su código (strings_errors.xml). El mensaje técnico, al registro.
                is RaizResult.Error -> {
                    Log.e(TAG, "saveWallet falló: ${r.code} — ${r.message}")
                    _state.update {
                        it.copy(saving = false, error = r.code.toUiText())
                    }
                }
            }
        }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    private companion object { const val TAG = "RAIZ" }
}
