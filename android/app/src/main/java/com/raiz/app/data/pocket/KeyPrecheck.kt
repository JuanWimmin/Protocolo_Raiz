package com.raiz.app.data.pocket

import android.os.Build
import android.security.keystore.KeyProperties

/**
 * Lo que dice el teléfono de sí mismo, mirado antes de separar dinero: así no se bloquea en uno que no sirve. No prueba
 * nada. Quien comprueba las llaves es el operador, con su atestación, y es también el único que mira el arranque del
 * teléfono, las raíces, la revocación, las fechas y la firma de la app (especificación, sección 6).
 */
internal object KeyPrecheck {
    /** Las llaves con los usos contados llegaron con Android 12, y el hardware las conoce desde KeyMint 1. */
    fun phone(sdk: Int, keystoreVersion: Int): Boolean = sdk >= Build.VERSION_CODES.S && keystoreVersion >= KEYMINT_1

    /** ¿Quedó la llave en el hardware y con un solo uso? */
    fun key(securityLevel: Int, remainingUses: Int): Boolean =
        remainingUses == 1 && securityLevel in
            setOf(KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, KeyProperties.SECURITY_LEVEL_STRONGBOX)

    private const val KEYMINT_1 = 100
}
