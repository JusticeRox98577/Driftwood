package org.oceanlive.nova.ui

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class EnergyMoneyTest {
    @Test fun ratesUseTheSelectedCurrencyAndLocalDecimals() {
        assertEquals("$0.125/kWh", EnergyMoney("USD", Locale.US).rate(.125))
        assertEquals("€0,125/kWh", EnergyMoney("EUR", Locale.GERMANY).rate(.125))
        assertEquals("CAD 0.125/kWh", EnergyMoney("CAD", Locale.US).rate(.125))
        assertEquals("£0.000/kWh", EnergyMoney("GBP", Locale.US).rate(0.0))
        assertEquals("–", EnergyMoney("GBP", Locale.US).rate(null))
    }

    @Test fun currencyOnlyLabelsTheAmountsAndTotalsFollowCurrencyPrecision() {
        assertEquals("£12.35", EnergyMoney("GBP", Locale.US).money(12.35))
        assertEquals("¥12", EnergyMoney("JPY", Locale.US).money(12.35))
        assertEquals("¥12.350/kWh", EnergyMoney("JPY", Locale.US).rate(12.35))
        assertEquals("GBP", EnergyMoney(null, Locale.UK).code)
        assertEquals("USD", EnergyMoney("unknown", Locale.ROOT).code)
        assertTrue(EnergyMoney.choices.containsAll(listOf("USD","CAD","GBP","EUR","NOK","DKK","JPY")))
        assertEquals(EnergyMoney.choices.distinct(), EnergyMoney.choices)
    }
}
