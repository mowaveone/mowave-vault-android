package com.mowave.vault

import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

// Casas decimais por moeda (ISO 4217), para mostrar o valor da unidade mínima.
object Currencies {
    private val ZERO = setOf("BIF", "CLP", "DJF", "GNF", "ISK", "JPY", "KMF", "KRW", "PYG", "RWF", "UGX", "UYI", "VND", "VUV", "XAF", "XOF", "XPF")
    private val THREE = setOf("BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND")
    private val FOUR = setOf("CLF", "UYW")

    @JvmStatic
    fun currencyDigits(currency: String): Int {
        val c = currency.uppercase(Locale.ROOT)
        return when (c) {
            in ZERO -> 0
            in THREE -> 3
            in FOUR -> 4
            else -> 2
        }
    }

    /** Formats an amount in minor units for the end user, for example 2599 USD as "$25.99". */
    @JvmStatic
    @JvmOverloads
    fun formatAmount(amountMinor: Long, currency: String, locale: String? = null): String {
        val digits = currencyDigits(currency)
        val value = BigDecimal.valueOf(amountMinor, digits)
        return try {
            val loc = if (locale.isNullOrBlank()) Locale.getDefault() else Locale.forLanguageTag(locale)
            val f = NumberFormat.getCurrencyInstance(loc)
            f.currency = Currency.getInstance(currency.uppercase(Locale.ROOT))
            f.minimumFractionDigits = digits
            f.maximumFractionDigits = digits
            f.format(value)
        } catch (e: IllegalArgumentException) {
            "${value.toPlainString()} $currency"
        }
    }
}
