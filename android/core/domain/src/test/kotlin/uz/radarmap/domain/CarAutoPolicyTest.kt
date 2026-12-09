package uz.radarmap.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CarAutoPolicyTest {

    @Test
    fun ninePriorityQueueRespectsHierarchyAndExpiration() {
        val now = 1000.0
        val entries = listOf(
            CarAlertQueue.Entry("info", CarAlertQueue.Kind.INFO, "Поездка началась", expiresAtSec = 1005.0),
            CarAlertQueue.Entry("jam", CarAlertQueue.Kind.JAM, "Пробка 1 км", expiresAtSec = 1030.0),
            CarAlertQueue.Entry("expiredCam", CarAlertQueue.Kind.CAMERA, "Камера", expiresAtSec = 999.0),
            CarAlertQueue.Entry("report", CarAlertQueue.Kind.REPORT, "Тренога · 3 с", expiresAtSec = 1003.0),
        )
        val top = CarAlertQueue.pick(entries, now)
        assertEquals("report", top?.id)

        val withLiveCam = entries + CarAlertQueue.Entry("cam", CarAlertQueue.Kind.CAMERA, "Радар 300 м")
        assertEquals("cam", CarAlertQueue.pick(withLiveCam, now)?.id)

        assertTrue(CarAlertQueue.canPreempt(CarAlertQueue.Kind.CAMERA, CarAlertQueue.Kind.REPORT))
        assertFalse(CarAlertQueue.canPreempt(CarAlertQueue.Kind.INFO, CarAlertQueue.Kind.CAMERA))
        assertNull(CarAlertQueue.pick(entries, nowSec = 2000.0))
    }

    @Test
    fun carCameraCueSuppressesFamiliarAndBuildsDockCorrectly() {
        assertEquals(CarCameraCue.Cue.NONE, CarCameraCue.decide(10, approaching = true, familiar = true))
        assertEquals(CarCameraCue.Cue.NONE, CarCameraCue.decide(10, approaching = false, familiar = false))
        val active = CarCameraCue.decide(10, approaching = true, familiar = false)
        assertTrue(active.showBanner)
        assertEquals(10, active.mapAlertId)

        assertEquals(
            listOf(CarCameraCue.DockItem.ARRIVAL, CarCameraCue.DockItem.SPEED),
            CarCameraCue.dock(ownArrival = true, hasRoute = true, hasGhost = false, tripActive = true, fitsSecond = true),
        )
        assertEquals(
            listOf(CarCameraCue.DockItem.TRIP, CarCameraCue.DockItem.SPEED),
            CarCameraCue.dock(ownArrival = false, hasRoute = false, hasGhost = false, tripActive = true, fitsSecond = true),
        )
        assertEquals(
            listOf(CarCameraCue.DockItem.SPEED),
            CarCameraCue.dock(ownArrival = true, hasRoute = true, hasGhost = true, tripActive = true, fitsSecond = false),
        )
    }

    @Test
    fun carReportChoiceHonorsUndoFloorAndPassQuestionSpeedGate() {
        assertTrue(CarReportChoice.showsUndoBanner(6.0))
        assertFalse(CarReportChoice.showsUndoBanner(3.0))
        assertTrue(CarReportChoice.canAskPassQuestion(speedKmh = 4.0, isApproachingCamera = false))
        assertFalse(CarReportChoice.canAskPassQuestion(speedKmh = 45.0, isApproachingCamera = false))
        assertFalse(CarReportChoice.canAskPassQuestion(speedKmh = 0.0, isApproachingCamera = true))
    }
}
