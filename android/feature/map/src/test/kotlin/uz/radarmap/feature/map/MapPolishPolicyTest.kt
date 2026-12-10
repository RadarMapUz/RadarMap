package uz.radarmap.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.MapTopQueue
import uz.radarmap.domain.ParkedCar

class MapPolishPolicyTest {

    @Test
    fun overspeedFillEngagesAboveToleranceAndReleasesWithTwoKmhHysteresis() {
        // Limit 60, tolerance 5 -> engages > 65, holds down to > 63, releases at <= 63
        assertFalse(
            computeOverspeedFill(
                speedKmh = 65.0,
                limitKmh = 60,
                toleranceKmh = 5.0,
                isOverspeeding = false,
                isGpsStale = false,
                wasOver = false,
            ),
        )
        assertTrue(
            computeOverspeedFill(
                speedKmh = 65.5,
                limitKmh = 60,
                toleranceKmh = 5.0,
                isOverspeeding = false,
                isGpsStale = false,
                wasOver = false,
            ),
        )
        // Inside hysteresis band (63..65]: stays red when previously red
        assertTrue(
            computeOverspeedFill(
                speedKmh = 64.0,
                limitKmh = 60,
                toleranceKmh = 5.0,
                isOverspeeding = false,
                isGpsStale = false,
                wasOver = true,
            ),
        )
        assertTrue(
            computeOverspeedFill(
                speedKmh = 63.1,
                limitKmh = 60,
                toleranceKmh = 5.0,
                isOverspeeding = false,
                isGpsStale = false,
                wasOver = true,
            ),
        )
        // At or below tol - 2.0 (63.0): releases cleanly
        assertFalse(
            computeOverspeedFill(
                speedKmh = 63.0,
                limitKmh = 60,
                toleranceKmh = 5.0,
                isOverspeeding = false,
                isGpsStale = false,
                wasOver = true,
            ),
        )
        // Does not re-engage inside dead-band when wasOver is false
        assertFalse(
            computeOverspeedFill(
                speedKmh = 64.5,
                limitKmh = 60,
                toleranceKmh = 5.0,
                isOverspeeding = false,
                isGpsStale = false,
                wasOver = false,
            ),
        )
        // Never red without shown limit or when GPS is stale
        assertFalse(
            computeOverspeedFill(
                speedKmh = 90.0,
                limitKmh = null,
                toleranceKmh = 5.0,
                isOverspeeding = true,
                isGpsStale = false,
                wasOver = true,
            ),
        )
        assertFalse(
            computeOverspeedFill(
                speedKmh = 90.0,
                limitKmh = 60,
                toleranceKmh = 5.0,
                isOverspeeding = true,
                isGpsStale = true,
                wasOver = true,
            ),
        )
    }

    @Test
    fun parkedCarBannerFiltersOutDistantOrStaleCars() {
        val now = 1_750_000_000.0
        val tashkent = GeoPoint(41.3111, 69.2797)
        val nearby = GeoPoint(41.3150, 69.2810) // ~450 m
        val samarkand = GeoPoint(39.6542, 66.9597) // ~270 km

        val freshCar = ParkedCar(lat = tashkent.lat, lon = tashkent.lon, parkedAtEpochSec = now - 3_600.0)
        assertTrue(isParkedCarVisible(freshCar, userCoord = nearby, nowEpochSec = now))
        assertTrue(isParkedCarVisible(freshCar, userCoord = null, nowEpochSec = now))
        assertFalse(isParkedCarVisible(freshCar, userCoord = samarkand, nowEpochSec = now))

        val expiredCar = ParkedCar(
            lat = tashkent.lat,
            lon = tashkent.lon,
            parkedAtEpochSec = now - (72 * 3_600.0 + 1.0),
        )
        assertFalse(isParkedCarVisible(expiredCar, userCoord = nearby, nowEpochSec = now))
        assertFalse(isParkedCarVisible(expiredCar, userCoord = null, nowEpochSec = now))
    }

    @Test
    fun tripAnnouncementSlotPrioritizesJamAndWhereToAboveOffline() {
        assertEquals(
            TripAnnouncementSlot.JAM_AHEAD,
            resolveTripAnnouncementSlot(
                hasDriverCheck = false,
                showZeroVolumeHint = false,
                systemBannerItem = MapTopQueue.Item.OFFLINE,
                isPassengerMode = false,
                isFamilyWatching = false,
                hasJamAhead = true,
                hasDestinationGuess = true,
            ),
        )
        assertEquals(
            TripAnnouncementSlot.DESTINATION_GUESS,
            resolveTripAnnouncementSlot(
                hasDriverCheck = false,
                showZeroVolumeHint = false,
                systemBannerItem = MapTopQueue.Item.OFFLINE,
                isPassengerMode = false,
                isFamilyWatching = false,
                hasJamAhead = false,
                hasDestinationGuess = true,
            ),
        )
        assertEquals(
            TripAnnouncementSlot.DESTINATION_GUESS,
            resolveTripAnnouncementSlot(
                hasDriverCheck = false,
                showZeroVolumeHint = false,
                systemBannerItem = MapTopQueue.Item.SERVER_DOWN,
                isPassengerMode = false,
                isFamilyWatching = false,
                hasJamAhead = false,
                hasDestinationGuess = true,
            ),
        )
        assertEquals(
            TripAnnouncementSlot.CRITICAL_SYSTEM_BANNER,
            resolveTripAnnouncementSlot(
                hasDriverCheck = false,
                showZeroVolumeHint = false,
                systemBannerItem = MapTopQueue.Item.ACCESS,
                isPassengerMode = true,
                isFamilyWatching = true,
                hasJamAhead = true,
                hasDestinationGuess = true,
            ),
        )
        assertEquals(
            TripAnnouncementSlot.PASSENGER,
            resolveTripAnnouncementSlot(
                hasDriverCheck = false,
                showZeroVolumeHint = false,
                systemBannerItem = MapTopQueue.Item.OFFLINE,
                isPassengerMode = true,
                isFamilyWatching = true,
                hasJamAhead = true,
                hasDestinationGuess = true,
            ),
        )
        assertEquals(
            TripAnnouncementSlot.SYSTEM_BANNER,
            resolveTripAnnouncementSlot(
                hasDriverCheck = false,
                showZeroVolumeHint = false,
                systemBannerItem = MapTopQueue.Item.OFFLINE,
                isPassengerMode = false,
                isFamilyWatching = false,
                hasJamAhead = false,
                hasDestinationGuess = false,
            ),
        )
    }

    @Test
    fun tripAnnouncementSlotRanksTripodVoteAboveJamAndOfflineButBelowDriverCheckAndFamily() {
        // TRIPOD_VOTE выше пробки, «Куда едем?» и офлайн-баннера
        assertEquals(
            TripAnnouncementSlot.TRIPOD_VOTE,
            resolveTripAnnouncementSlot(
                hasDriverCheck = false,
                showZeroVolumeHint = false,
                systemBannerItem = MapTopQueue.Item.OFFLINE,
                isPassengerMode = false,
                isFamilyWatching = false,
                hasTripodVote = true,
                hasJamAhead = true,
                hasDestinationGuess = true,
            ),
        )

        // Но ниже DRIVER_CHECK
        assertEquals(
            TripAnnouncementSlot.DRIVER_CHECK,
            resolveTripAnnouncementSlot(
                hasDriverCheck = true,
                showZeroVolumeHint = false,
                systemBannerItem = null,
                isPassengerMode = false,
                isFamilyWatching = false,
                hasTripodVote = true,
                hasJamAhead = true,
                hasDestinationGuess = true,
            ),
        )

        // Ниже критических баннеров (UPDATE / ACCESS / CAMERAS_FAILED)
        for (critical in listOf(MapTopQueue.Item.UPDATE, MapTopQueue.Item.ACCESS, MapTopQueue.Item.CAMERAS_FAILED)) {
            assertEquals(
                TripAnnouncementSlot.CRITICAL_SYSTEM_BANNER,
                resolveTripAnnouncementSlot(
                    hasDriverCheck = false,
                    showZeroVolumeHint = false,
                    systemBannerItem = critical,
                    isPassengerMode = false,
                    isFamilyWatching = false,
                    hasTripodVote = true,
                    hasJamAhead = true,
                    hasDestinationGuess = true,
                ),
            )
        }

        // Ниже PASSENGER
        assertEquals(
            TripAnnouncementSlot.PASSENGER,
            resolveTripAnnouncementSlot(
                hasDriverCheck = false,
                showZeroVolumeHint = false,
                systemBannerItem = MapTopQueue.Item.OFFLINE,
                isPassengerMode = true,
                isFamilyWatching = false,
                hasTripodVote = true,
                hasJamAhead = true,
                hasDestinationGuess = true,
            ),
        )

        // Ниже FAMILY
        assertEquals(
            TripAnnouncementSlot.FAMILY,
            resolveTripAnnouncementSlot(
                hasDriverCheck = false,
                showZeroVolumeHint = false,
                systemBannerItem = MapTopQueue.Item.OFFLINE,
                isPassengerMode = false,
                isFamilyWatching = true,
                hasTripodVote = true,
                hasJamAhead = true,
                hasDestinationGuess = true,
            ),
        )
    }
}
