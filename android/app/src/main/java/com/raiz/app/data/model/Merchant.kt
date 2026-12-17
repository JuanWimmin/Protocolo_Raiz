package com.raiz.app.data.model

/**
 * Categorías de comercio — los mismos `Symbol` que usa el contrato Pool.
 * El `symbol` se usa para serializar a/de SCVal; el nombre que se muestra está en `ui/i18n/CategoryTexts.kt`.
 */
enum class MerchantCategory(val symbol: String) {
    CAFE("cafe"),
    RESTAURANTE("restaurante"),
    ARTESANIA("artesania"),
    TIENDA("tienda"),
    CULTURA("cultura"),
    HOSPEDAJE("hospedaje"),
    OTRO("otro");

    companion object {
        fun fromSymbol(s: String) = entries.firstOrNull { it.symbol == s } ?: OTRO
    }
}
