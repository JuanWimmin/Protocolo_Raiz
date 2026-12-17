package com.raiz.app.data.model

/**
 * Una dirección (`G…` o `C…`) como `GABC…WXYZ`, para el registro del teléfono: basta para reconocer la
 * wallet con la que se prueba y no deja la dirección entera en un registro que alguien publique como
 * evidencia. `LogAddressesTest` comprueba que ninguna línea del registro la escriba completa.
 */
fun String.abbreviated(): String = if (length <= 12) this else "${take(4)}…${takeLast(4)}"
