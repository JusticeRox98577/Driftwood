package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import org.oceanlive.nova.car.TripLog
import java.util.Currency
import java.util.Locale

/** One unit for the existing numeric prices and costs. No currency conversion or repricing. */
internal class EnergyMoney(code: String?, private val locale: Locale = Locale.getDefault()) {
    private val currency = code?.let { runCatching { Currency.getInstance(it) }.getOrNull() }
        ?.takeIf { it.defaultFractionDigits >= 0 }
        ?: runCatching { Currency.getInstance(locale) }.getOrNull()?.takeIf { it.defaultFractionDigits >= 0 }
        ?: Currency.getInstance("USD")
    val code: String = currency.currencyCode
    private val prefix = when (this.code) {
        "USD" -> "$"
        "EUR" -> "€"
        "GBP" -> "£"
        "JPY" -> "¥"
        else -> this.code + " "
    }

    fun money(value: Double?, digits: Int = currency.defaultFractionDigits): String =
        value?.takeIf { it.isFinite() }?.let { prefix + "%.${digits}f".format(locale, it) } ?: "–"

    fun rate(value: Double?): String =
        if (value == null || !value.isFinite()) "–" else money(value, 3) + "/kWh"

    companion object {
        // Put the most common Ocean markets first. Keep other currencies available by ISO code.
        val choices by lazy {
            val first = listOf("USD", "CAD", "EUR", "GBP", "DKK", "NOK", "SEK", "CHF")
            val rest = Currency.getAvailableCurrencies().filter { it.defaultFractionDigits >= 0 }
                .map { it.currencyCode }.sorted()
            (first + rest).distinct()
        }
    }
}

internal val energyMoney: EnergyMoney
    @Composable get() {
        val code = TripLog.currencyCode.collectAsState().value
        val locale = Locale.getDefault()
        return remember(code, locale) { EnergyMoney(code, locale) }
    }
