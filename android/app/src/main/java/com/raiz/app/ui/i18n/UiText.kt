package com.raiz.app.ui.i18n

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * Un texto de la interfaz sin idioma todavía: lo que un ViewModel pone en su estado en lugar de
 * un `String`. La pantalla lo resuelve con [resolve], en el idioma que tenga la app en ese
 * momento (y lo vuelve a resolver si cambia).
 *
 * Los argumentos llenan los marcadores posicionales del recurso (`%1$s`, `%2$d`): un número, un
 * nombre propio tal cual u otro `UiText`, que se resuelve antes. Un monto va como [Usdc], en
 * stroops: el ViewModel no conoce el idioma, así que lo formatea la pantalla.
 */
sealed interface UiText {
    /** Un recurso de `strings_<módulo>.xml`, con sus argumentos si los tiene. */
    data class Resource(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText

    /**
     * Un `<plurals>`: [quantity] elige la forma (`one`, `many`, `other`) y los argumentos llenan
     * los marcadores, como en `pluralStringResource`. Sin [args], el marcador lleva la cantidad
     * ([formatArgs]). Con puntos `Long`, la forma completa es
     * `Plural(id, n.toQuantity(), listOf(n))`: [toQuantity] elige la forma y el número se muestra
     * entero. Un plural siempre se formatea, así que un `%` literal se escribe `%%`.
     */
    data class Plural(@PluralsRes val id: Int, val quantity: Int, val args: List<Any> = emptyList()) : UiText {
        /** Los argumentos del formato: [args] o, si llega vacía, la cantidad. */
        val formatArgs: List<Any> get() = args.ifEmpty { listOf(quantity) }
    }

    /** Un monto en USDC con su unidad, como [usdcText]. */
    data class Usdc(val stroops: Long, val minDecimals: Int = 0) : UiText

    /** Un monto con todos sus decimales, como [exactUsdcText]. */
    data class ExactUsdc(val stroops: Long) : UiText
}

/** El texto en el idioma de la pantalla. */
@Composable
fun UiText.resolve(): String = when (this) {
    // Un recurso sin argumentos no se formatea: el `%` de su texto (el "2%" del aporte) sale tal cual.
    is UiText.Resource -> if (args.isEmpty()) stringResource(id) else stringResource(id, *resolveArgs(args))
    is UiText.Plural -> pluralStringResource(id, quantity, *resolveArgs(formatArgs))
    is UiText.Usdc -> usdcText(stroops, minDecimals)
    is UiText.ExactUsdc -> exactUsdcText(stroops)
}

/** Los argumentos listos para el formato: un `UiText` anidado pasa a su texto. */
@Composable
private fun resolveArgs(args: List<Any>): Array<Any> = args.map { if (it is UiText) it.resolve() else it }.toTypedArray()

/** La cantidad que elige el plural: los puntos son `Long` y `pluralStringResource` pide `Int`. */
fun Long.toQuantity(): Int = coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
