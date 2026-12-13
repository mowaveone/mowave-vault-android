package com.mowave.vault

import java.time.Instant
import java.time.ZoneOffset

enum class CardBrand(val wire: String) {
    VISA("visa"),
    MASTERCARD("mastercard"),
    AMEX("amex"),
    ELO("elo"),
    DISCOVER("discover"),
    JCB("jcb"),
    DINERS("diners"),
    UNIONPAY("unionpay"),
    HIPERCARD("hipercard"),
    UNKNOWN("unknown"),
}

/** Card typed by the end user. toString never shows the number. */
class CardInput @JvmOverloads constructor(
    val number: String,
    val expMonth: Int,
    val expYear: Int,
    val name: String? = null,
) {
    override fun toString(): String = "CardInput(number=redacted, expMonth=$expMonth, expYear=$expYear)"
}

// Bandeira, Luhn e validade, iguais às do servidor, que confere de novo.
object Cards {
    // Faixas da Elo conferidas antes da Visa, porque algumas começam com 4.
    private val ELO_RANGES = arrayOf(
        401178 to 401179, 431274 to 431274, 438935 to 438935, 451416 to 451416, 457393 to 457393, 457631 to 457632,
        504175 to 504175, 506699 to 506778, 509000 to 509999, 627780 to 627780, 636297 to 636297, 636368 to 636368,
        650031 to 650033, 650035 to 650051, 650405 to 650439, 650485 to 650538, 650541 to 650598, 650700 to 650718,
        650720 to 650727, 650901 to 650978, 651652 to 651679, 655000 to 655019, 655021 to 655058,
    )
    private val DIGITS = Regex("^[0-9]{12,19}$")
    private val CONTROL = Regex("[\\u0000-\\u001f\\u007f]")

    /** Digits only: spaces and dashes typed by the user are removed. */
    @JvmStatic
    fun normalizeNumber(input: String): String = input.filterNot { it.isWhitespace() || it == '-' }

    @JvmStatic
    fun isDigits(number: String): Boolean = DIGITS.matches(number)

    @JvmStatic
    fun luhn(number: String): Boolean {
        if (!isDigits(number)) return false
        var sum = 0
        var twice = false
        for (i in number.length - 1 downTo 0) {
            var d = number[i] - '0'
            if (twice) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            twice = !twice
        }
        return sum % 10 == 0
    }

    private fun prefix(n: String, size: Int): Int = n.take(size).toIntOrNull() ?: 0

    @JvmStatic
    fun brand(number: String): CardBrand {
        if (!isDigits(number)) return CardBrand.UNKNOWN
        val six = prefix(number, 6)
        if (ELO_RANGES.any { (a, b) -> six in a..b }) return CardBrand.ELO
        if (six == 606282 || six == 384100 || six == 384140 || six == 384160) return CardBrand.HIPERCARD
        val two = prefix(number, 2)
        val three = prefix(number, 3)
        val four = prefix(number, 4)
        return when {
            number[0] == '4' -> CardBrand.VISA
            two in 51..55 || four in 2221..2720 -> CardBrand.MASTERCARD
            two == 34 || two == 37 -> CardBrand.AMEX
            four == 6011 || two == 65 || three in 644..649 -> CardBrand.DISCOVER
            four in 3528..3589 -> CardBrand.JCB
            two == 36 || two == 38 || three in 300..305 -> CardBrand.DINERS
            two == 62 -> CardBrand.UNIONPAY
            else -> CardBrand.UNKNOWN
        }
    }

    /** 4 on Amex, 3 on every other brand. */
    @JvmStatic
    fun cvvLength(brand: CardBrand): Int = if (brand == CardBrand.AMEX) 4 else 3

    /** Groups for display: 4-6-5 on Amex and Diners with 14 digits, groups of 4 on the rest. */
    @JvmStatic
    fun formatNumber(input: String): String {
        val n = input.filter { it in '0'..'9' }.take(19)
        val b = brand(n.padEnd(12, '0'))
        if (b == CardBrand.AMEX || (b == CardBrand.DINERS && n.length <= 14)) {
            return listOf(n.take(4), n.drop(4).take(6), n.drop(10).take(5)).filter { it.isNotEmpty() }.joinToString(" ")
        }
        return n.chunked(4).joinToString(" ")
    }

    /** Error code of the first problem, or null. Codes match the API (invalid_card_number, card_expired). */
    @JvmStatic
    @JvmOverloads
    fun validate(card: CardInput, now: Instant = Instant.now()): String? {
        val number = normalizeNumber(card.number)
        if (!luhn(number)) return "invalid_card_number"
        if (brand(number) == CardBrand.UNKNOWN) return "card_not_supported"
        val m = card.expMonth
        val y = card.expYear
        if (m < 1 || m > 12 || y < 2000 || y > 2100) return "invalid_expiry"
        val today = now.atOffset(ZoneOffset.UTC)
        if (y < today.year || (y == today.year && m < today.monthValue)) return "card_expired"
        val name = card.name
        if (name != null && (name.isBlank() || name.length > 64 || CONTROL.containsMatchIn(name))) return "invalid_name"
        return null
    }

    /** Reads "MM/YY", "MM/YYYY" or "MMYY" into month and four-digit year, or null. */
    @JvmStatic
    fun parseExpiry(text: String): Pair<Int, Int>? {
        val m = Regex("^\\s*(\\d{1,2})\\s*/?\\s*(\\d{2}|\\d{4})\\s*$").find(text) ?: return null
        val month = m.groupValues[1].toInt()
        var year = m.groupValues[2].toInt()
        if (m.groupValues[2].length == 2) year += 2000
        if (month < 1 || month > 12) return null
        return month to year
    }

    /**
     * Card plaintext in the vault format: compact JSON, fields in this order, name only when given.
     * [dkh] (version 2) goes last: the hashes of the device keys allowed to approve purchases with it.
     */
    @JvmStatic
    @JvmOverloads
    fun plaintext(card: CardInput, dkh: List<String>? = null): String = Json.obj(
        "number" to normalizeNumber(card.number),
        "exp_month" to card.expMonth,
        "exp_year" to card.expYear,
        "name" to card.name?.takeIf { it.isNotEmpty() },
        "dkh" to dkh,
    )
}
