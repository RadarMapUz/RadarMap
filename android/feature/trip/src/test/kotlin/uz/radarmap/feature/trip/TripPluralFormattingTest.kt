package uz.radarmap.feature.trip

import org.junit.Assert.assertEquals
import org.junit.Test

class TripPluralFormattingTest {

    @Test
    fun pluralTrips_ruAndUz() {
        assertEquals("1\u00A0поездка", pluralTrips(1, uz = false))
        assertEquals("2\u00A0поездки", pluralTrips(2, uz = false))
        assertEquals("4\u00A0поездки", pluralTrips(4, uz = false))
        assertEquals("5\u00A0поездок", pluralTrips(5, uz = false))
        assertEquals("11\u00A0поездок", pluralTrips(11, uz = false))
        assertEquals("14\u00A0поездок", pluralTrips(14, uz = false))
        assertEquals("21\u00A0поездка", pluralTrips(21, uz = false))
        assertEquals("22\u00A0поездки", pluralTrips(22, uz = false))
        assertEquals("1\u00A0safar", pluralTrips(1, uz = true))
        assertEquals("5\u00A0safar", pluralTrips(5, uz = true))
    }

    @Test
    fun pluralTripsAll_accusativeRuAndUz() {
        assertEquals("Все 1\u00A0поездку", pluralTripsAll(1, uz = false))
        assertEquals("Все 2\u00A0поездки", pluralTripsAll(2, uz = false))
        assertEquals("Все 4\u00A0поездки", pluralTripsAll(4, uz = false))
        assertEquals("Все 5\u00A0поездок", pluralTripsAll(5, uz = false))
        assertEquals("Все 11\u00A0поездок", pluralTripsAll(11, uz = false))
        assertEquals("Все 21\u00A0поездку", pluralTripsAll(21, uz = false))
        assertEquals("Все 23\u00A0поездки", pluralTripsAll(23, uz = false))
        assertEquals("Barcha 1 ta safar", pluralTripsAll(1, uz = true))
        assertEquals("Barcha 7 ta safar", pluralTripsAll(7, uz = true))
    }

    @Test
    fun pluralTripsDativeAndDays_ru() {
        assertEquals("1\u00A0поездке", pluralTripsDativeRu(1))
        assertEquals("2\u00A0поездкам", pluralTripsDativeRu(2))
        assertEquals("11\u00A0поездкам", pluralTripsDativeRu(11))
        assertEquals("21\u00A0поездке", pluralTripsDativeRu(21))

        assertEquals("1\u00A0день", pluralDaysRu(1))
        assertEquals("3\u00A0дня", pluralDaysRu(3))
        assertEquals("14\u00A0дней", pluralDaysRu(14))
        assertEquals("30\u00A0дней", pluralDaysRu(30))
    }
}
