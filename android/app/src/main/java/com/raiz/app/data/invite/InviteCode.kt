package com.raiz.app.data.invite

/**
 * El código de invitación, formato `raiz-invite-v1` (plan, 6.3.5 y Anexo A), tal como lo comprueba
 * el teléfono antes de enviarlo al relayer.
 *
 * Un código son 19 símbolos de datos y uno de control (Luhn mod 32) del alfabeto Crockford base32, y
 * se muestra en cuatro grupos de cinco unidos por guiones. Lo tecleado se normaliza con la regla de
 * `normalizeInviteCode` del relayer (`src/invites/code.ts`): como mucho [TYPED_MAX_CHARS]
 * caracteres; solo cifras y letras ASCII, espacios, tabuladores, saltos de línea y guiones; a
 * mayúsculas y sin separadores; la I y la L se leen como 1 y la O como 0. Lo que queda tiene que ser
 * 20 símbolos del alfabeto con el de control correcto. Así, lo que el teléfono deja pasar, el relayer
 * lo acepta, y al revés.
 *
 * El teléfono no calcula el hash del código (`SHA-256("raiz-invite-v1\0" || normalizado)`): lo usa
 * solo el relayer, que es quien guarda las invitaciones.
 */
object InviteCode {
    const val FORMAT = "raiz-invite-v1"

    /** Crockford base32: sin I, L, O ni U, que se confunden al leer o al dictar. */
    const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    /** Símbolos de datos (5 bits cada uno: 95 bits de azar). */
    const val DATA_SYMBOLS = 19

    /** Largo del código normalizado: los datos y el símbolo de control. */
    const val LENGTH = DATA_SYMBOLS + 1

    /** Se muestra en cuatro grupos de cinco. */
    const val GROUP_SIZE = 5

    /** Largo máximo de lo tecleado, como en el relayer: el código con sus guiones y margen de espacios. */
    const val TYPED_MAX_CHARS = 64

    /** Símbolos del alfabeto: la base del Luhn. */
    private const val BASE = 32

    /** Lo que se sabe de un texto tecleado: es un código, o por qué no lo es. */
    sealed interface Check {
        /** Es un código: [normalized] son sus 20 símbolos, sin guiones. */
        class Valid(val normalized: String) : Check {
            override fun equals(other: Any?): Boolean = other is Valid && other.normalized == normalized
            override fun hashCode(): Int = normalized.hashCode()

            /** Sin el código: es un secreto al portador, y un `toString` acaba en el registro con facilidad. */
            override fun toString(): String = "Valid"
        }

        /** No se escribió nada (o solo espacios y guiones). */
        data object Empty : Check

        /** Más de [TYPED_MAX_CHARS] caracteres tecleados. */
        data object TooLong : Check

        /** Un carácter que no puede ir en un código: fuera de ASCII, un signo o la U. */
        data object BadCharacters : Check

        /** Los símbolos no son 20; [symbols] son los que hay. */
        data class WrongLength(val symbols: Int) : Check

        /** El símbolo de control no cuadra: un error de tecleo. */
        data object BadCheckSymbol : Check
    }

    /**
     * Qué es [typed]: un código ([Check.Valid], con sus 20 símbolos) o por qué no lo es. Se mira en
     * este orden: el largo de lo tecleado, los caracteres, si queda algo, la U, cuántos símbolos hay y
     * el símbolo de control.
     */
    fun check(typed: String): Check {
        if (typed.length > TYPED_MAX_CHARS) return Check.TooLong
        val symbols = canonical(typed) ?: return Check.BadCharacters
        if (symbols.isEmpty()) return Check.Empty
        if (symbols.any { it !in ALPHABET }) return Check.BadCharacters
        if (symbols.length != LENGTH) return Check.WrongLength(symbols.length)
        if (checkSymbol(symbols.substring(0, DATA_SYMBOLS)) != symbols[DATA_SYMBOLS]) return Check.BadCheckSymbol
        return Check.Valid(symbols)
    }

    /** Los 20 símbolos del código que es [typed], o null si no es un código. */
    fun normalize(typed: String): String? = (check(typed) as? Check.Valid)?.normalized

    /**
     * El símbolo de control de [data], los símbolos de datos: Luhn mod 32. De derecha a izquierda, el
     * valor de cada símbolo se multiplica por 2 y por 1 alternados, empezando por 2; cada producto
     * suma sus dos cifras en base 32; el control es lo que le falta a la suma para ser múltiplo de 32.
     */
    fun checkSymbol(data: String): Char {
        var factor = 2
        var sum = 0
        for (i in data.indices.reversed()) {
            val value = ALPHABET.indexOf(data[i])
            require(value >= 0) { "símbolo fuera del alfabeto en la posición $i" }
            val addend = factor * value
            factor = if (factor == 2) 1 else 2
            sum += addend / BASE + addend % BASE
        }
        return ALPHABET[(BASE - sum % BASE) % BASE]
    }

    /** [normalized] en grupos de [GROUP_SIZE] unidos por guiones, como se muestra un código. */
    fun format(normalized: String): String = normalized.chunked(GROUP_SIZE).joinToString("-")

    /**
     * Lo tecleado hasta ahora, normalizado y en grupos, para verlo mientras se escribe; null si tiene
     * un carácter que no puede ir en un código. No mira el largo ni el símbolo de control (eso lo dice
     * [check] al canjear) y deja ver la U, para que la persona vea qué escribió.
     */
    fun preview(typed: String): String? = canonical(typed)?.let(::format)

    /**
     * Lo tecleado en mayúsculas, sin separadores y con la I y la L como 1 y la O como 0; null si tiene
     * algo que no sea una cifra o una letra ASCII, un espacio, un tabulador, un salto de línea o un
     * guion. Se mira carácter a carácter y antes de pasar a mayúsculas: `uppercase()` convierte la
     * "ß" en "SS" y la "ſ" en "S", y el relayer las rechaza.
     */
    private fun canonical(typed: String): String? {
        val symbols = StringBuilder(typed.length)
        for (c in typed) {
            when (c) {
                ' ', '\t', '\n', '\r', '-' -> Unit
                in '0'..'9' -> symbols.append(c)
                in 'A'..'Z' -> symbols.append(readAs(c))
                in 'a'..'z' -> symbols.append(readAs(c.uppercaseChar()))
                else -> return null
            }
        }
        return symbols.toString()
    }

    /** La I y la L se leen como 1 y la O como 0: el alfabeto no las tiene, para que no se confundan. */
    private fun readAs(upper: Char): Char = when (upper) {
        'I', 'L' -> '1'
        'O' -> '0'
        else -> upper
    }
}
