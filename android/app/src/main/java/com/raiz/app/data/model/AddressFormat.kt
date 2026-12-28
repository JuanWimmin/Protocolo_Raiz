package com.raiz.app.data.model

/**
 * Una dirección (`G…` o `C…`) como `GABC…WXYZ`, para el registro del teléfono: basta para reconocer la
 * wallet con la que se prueba y no deja la dirección entera en un registro que alguien publique como
 * evidencia. `LogAddressesTest` comprueba que ninguna línea del registro la escriba completa.
 */
fun String.abbreviated(): String = if (length <= 12) this else "${take(4)}…${takeLast(4)}"

/** Una dirección, un bolsillo o un hash dentro de un texto. */
private val IDENTIFIER = Regex("""\b(?:[A-Z2-7]{56,}|[0-9a-fA-F]{32,})\b""")

/**
 * El texto de un fallo ajeno, para el registro: su primera línea, con las direcciones y los identificadores abreviados.
 * El de una simulación trae en las siguientes la llamada entera, con la cuenta de quien paga y su bolsillo.
 */
fun String.forLog(): String = lineSequence().first().replace(IDENTIFIER) { it.value.abbreviated() }.take(300)
