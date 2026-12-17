package com.raiz.app.data.model

/**
 * Rol del usuario en RAÍZ. Se detecta automáticamente consultando los
 * contratos de v2 (`RoleResolver`):
 *   - RESIDENT: tiene su credencial en Governance (`get_credential`,
 *     intransferible) o la canjeó en este teléfono hace una hora o menos.
 *   - MERCHANT: el Pool la tiene registrada (`get_merchant`).
 *   - TOURIST: cualquier otro caso (por defecto): un pagador. Puede pagar
 *     con aporte, acumular puntos, canjear premios.
 *
 * Un mismo address podría ser MERCHANT y RESIDENT a la vez en teoría
 * (un comerciante residente del territorio). Si tuviera ambos, priorizamos
 * RESIDENT porque la sección de gobernanza es más activa.
 */
enum class UserRole {
    TOURIST,
    RESIDENT,
    MERCHANT,
}

/**
 * Contexto que acompaña al rol detectado — útil para la UI condicional.
 *   - barrioId: el territorio al que pertenece (residente o comerciante).
 *   - barrioName: el nombre del territorio en la cadena o, si no se pudo
 *     leer, el principio de su identificador.
 *   - confirmed: `false` si alguna lectura falló. El rol es TOURIST, pero
 *     puede ser un comercio o un residente.
 */
data class RoleContext(
    val role: UserRole,
    val barrioId: String? = null,
    val barrioName: String? = null,
    val confirmed: Boolean = true,
)
