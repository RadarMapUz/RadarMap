package uz.radarmap.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 1:1 порт `ReportDraftTests.swift` (включая правки 10.12: выбор поверх окна камеры
 * `PHONE_ALERT` и `CAR_ALERT`, пауза/возобновление часов выбора и «Отменить», `waitsForPause`).
 */
class ReportDraftTest {

    private val t0 = 1_800_000_000.0

    private fun touch(
        source: ReportDraft.Source = ReportDraft.Source.PHONE,
        atSec: Double = t0,
        lat: Double = 41.3,
        speed: Double = 60.0,
    ): ReportDraft.Touch = ReportDraft.Touch(
        latitude = lat,
        longitude = 69.2,
        speedKmh = speed,
        course = 90.0,
        isTripActive = true,
        fix = null,
        atSec = atSec,
        source = source,
    )

    @Test
    fun tapOpensChoiceAndSendsNothing() {
        val draft = ReportDraft()
        assertEquals(
            ReportDraft.Effect.Choose(t0 + AppConfig.REPORT_CHOOSE_SECONDS),
            draft.tap(touch(), refusal = null, showsChoice = true),
        )
        assertFalse(draft.isInFlight)
        assertNotNull(draft.choosing)
    }

    @Test
    fun choiceWindowStartsWhenShown() {
        val draft = ReportDraft()
        val shown = t0 + 2.5
        assertEquals(
            ReportDraft.Effect.Choose(shown + 3.0),
            draft.tap(touch(), refusal = null, showsChoice = true, shownAtSec = shown),
        )
        assertEquals(ReportDraft.Effect.None, draft.expire(nowSec = t0 + 3.0))
        assertEquals(ReportDraft.Effect.Cancelled, draft.cancel())
        draft.tap(touch(), refusal = null, showsChoice = true, shownAtSec = shown)
        assertEquals(ReportDraft.Effect.Send(touch(), ReportKind.TRIPOD), draft.expire(nowSec = shown + 3.0))
    }

    @Test
    fun silenceSendsTripod() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = true)
        assertEquals(ReportDraft.Effect.None, draft.expire(nowSec = t0 + 2.9))
        assertEquals(ReportDraft.Effect.Send(touch(), ReportKind.TRIPOD), draft.expire(nowSec = t0 + 3.0))
        assertTrue(draft.isInFlight)
    }

    @Test
    fun choiceSendsThatKind() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = true)
        assertEquals(ReportDraft.Effect.Send(touch(), ReportKind.POST), draft.choose(ReportKind.POST))
        assertEquals(ReportDraft.Effect.None, draft.expire(nowSec = t0 + 10.0))
    }

    @Test
    fun cancelSendsNothing() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = true)
        assertEquals(ReportDraft.Effect.Cancelled, draft.cancel())
        assertEquals(ReportDraft.Phase.Idle, draft.phase)
        assertEquals(ReportDraft.Effect.None, draft.expire(nowSec = t0 + 5.0))
        assertEquals(ReportDraft.Effect.None, draft.choose(ReportKind.TRIPOD))
    }

    @Test
    fun doubleTapSendsTripodAtFirstPoint() {
        val draft = ReportDraft()
        val first = touch(atSec = t0, lat = 41.300)
        draft.tap(first, refusal = null, showsChoice = true)
        val second = touch(atSec = t0 + 0.6, lat = 41.301)
        assertEquals(
            ReportDraft.Effect.Send(first, ReportKind.TRIPOD),
            draft.tap(second, refusal = null, showsChoice = true),
        )
    }

    @Test
    fun tapWhileSendingIsBusy() {
        val draft = ReportDraft()
        draft.tap(touch(ReportDraft.Source.WATCH), refusal = null, showsChoice = false)
        assertTrue(draft.isInFlight)
        assertEquals(ReportDraft.Effect.Busy, draft.tap(touch(ReportDraft.Source.CAR_MAP), refusal = null, showsChoice = true))
        assertEquals(ReportDraft.Effect.Busy, draft.explicit(ReportKind.POST, touch(ReportDraft.Source.SIRI), refusal = null))
    }

    @Test
    fun explicitKindClosesOpenChoice() {
        val draft = ReportDraft()
        val first = touch(ReportDraft.Source.PHONE, lat = 41.300)
        draft.tap(first, refusal = null, showsChoice = true)
        assertEquals(
            ReportDraft.Effect.Send(first, ReportKind.POST),
            draft.explicit(ReportKind.POST, touch(ReportDraft.Source.SIRI, lat = 41.305), refusal = null),
        )
    }

    @Test
    fun touchSnapshotTravelsUnchanged() {
        val draft = ReportDraft()
        val first = touch(atSec = t0, lat = 41.3123, speed = 72.0)
        draft.tap(first, refusal = null, showsChoice = true)
        val effect = draft.expire(nowSec = t0 + 4.0)
        assertTrue(effect is ReportDraft.Effect.Send)
        val sent = (effect as ReportDraft.Effect.Send).touch
        assertEquals(first, sent)
        assertEquals(72.0, sent.speedKmh, 1e-9)
    }

    @Test
    fun refusalAtTapCreatesNoDraft() {
        val draft = ReportDraft()
        assertEquals(
            ReportDraft.Effect.Refused(ReportGuard.Refusal.NOT_DRIVING),
            draft.tap(touch(), refusal = ReportGuard.Refusal.NOT_DRIVING, showsChoice = true),
        )
        assertEquals(ReportDraft.Phase.Idle, draft.phase)
        assertEquals(0, draft.serial)
    }

    @Test
    fun offersChoiceBySourceIncludesPhoneAlertAndCarAlert() {
        val draft = ReportDraft()
        assertEquals(
            ReportDraft.Effect.Send(touch(ReportDraft.Source.WATCH), ReportKind.TRIPOD),
            draft.tap(touch(ReportDraft.Source.WATCH), refusal = null, showsChoice = false),
        )
        assertFalse(ReportDraft.Source.WATCH.offersChoice)
        assertFalse(ReportDraft.Source.LIVE_ACTIVITY.offersChoice)
        assertFalse(ReportDraft.Source.SIRI.offersChoice)
        assertTrue(ReportDraft.Source.PHONE.offersChoice)
        assertTrue(ReportDraft.Source.PHONE_ALERT.offersChoice)
        assertTrue(ReportDraft.Source.CAR_MAP.offersChoice)
        assertTrue(ReportDraft.Source.CAR_ALERT.offersChoice)
    }

    @Test
    fun alertTapOpensChoiceOnPhoneAndCar() {
        val phoneDraft = ReportDraft()
        val phoneEffect = phoneDraft.tap(
            touch(ReportDraft.Source.PHONE_ALERT),
            refusal = null,
            showsChoice = ReportDraft.Source.PHONE_ALERT.offersChoice,
        )
        assertEquals(ReportDraft.Effect.Choose(t0 + AppConfig.REPORT_CHOOSE_SECONDS), phoneEffect)
        assertFalse(phoneDraft.isInFlight)

        val carDraft = ReportDraft()
        val carEffect = carDraft.tap(
            touch(ReportDraft.Source.CAR_ALERT),
            refusal = null,
            showsChoice = ReportDraft.Source.CAR_ALERT.offersChoice,
        )
        assertEquals(ReportDraft.Effect.Choose(t0 + AppConfig.REPORT_CHOOSE_SECONDS), carEffect)
        assertFalse(carDraft.isInFlight)
    }

    @Test
    fun undoWindowIsEightSeconds() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = false)
        val answered = t0 + 1.0
        draft.finished(delivered = true, serverId = 42, queued = false, nowSec = answered)
        assertEquals(answered + 8.0, draft.sent!!.undoUntilSec, 1e-9)
        assertTrue(draft.sent!!.canUndo)
        assertFalse(draft.closeUndo(nowSec = answered + 7.9))
        assertTrue(draft.closeUndo(nowSec = answered + 8.0))
        assertEquals(ReportDraft.Phase.Idle, draft.phase)
    }

    @Test
    fun queuedReportCanBeUndone() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = false)
        draft.finished(delivered = true, serverId = null, queued = true, nowSec = t0)
        assertTrue(draft.sent!!.canUndo)
        assertEquals(t0, draft.sent!!.touchedAtSec, 1e-9)
        draft.undone()
        assertEquals(ReportDraft.Phase.Idle, draft.phase)
    }

    @Test
    fun mergedReportCannotBeUndone() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = false)
        draft.finished(delivered = true, serverId = null, queued = false, nowSec = t0)
        assertFalse(draft.sent!!.canUndo)
    }

    @Test
    fun failureClosesDraft() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = false)
        draft.finished(delivered = false, serverId = null, queued = false, nowSec = t0)
        assertEquals(ReportDraft.Phase.Idle, draft.phase)
    }

    @Test
    fun holdTurnsSilenceIntoNothing() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = true)
        draft.hold(untilSec = t0 + 10.0)
        assertEquals(ReportDraft.Effect.None, draft.expire(nowSec = t0 + 5.0))
        assertEquals(ReportDraft.Effect.Cancelled, draft.expire(nowSec = t0 + 10.0))
    }

    @Test
    fun refusedTapKeepsPreviousUndo() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = false)
        draft.finished(delivered = true, serverId = 7, queued = false, nowSec = t0)
        assertEquals(
            ReportDraft.Effect.Refused(ReportGuard.Refusal.DUPLICATE),
            draft.tap(touch(), refusal = ReportGuard.Refusal.DUPLICATE, showsChoice = true),
        )
        assertNotNull(draft.sent)
    }

    @Test
    fun reactionBySource() {
        assertEquals(AppConfig.REPORT_REACTION_SECONDS, ReportDraft.Source.PHONE.reactionSeconds, 1e-9)
        assertTrue(ReportDraft.Source.SIRI.reactionSeconds > ReportDraft.Source.CAR_MAP.reactionSeconds)
    }

    @Test
    fun spokenTypeAgreesInGender() {
        assertEquals("Тренога отмечена", ReportWords.marked(ReportKind.TRIPOD, VoiceLanguage.RU))
        assertEquals("Пост ДПС отмечен", ReportWords.marked(ReportKind.POST, VoiceLanguage.RU))
        assertEquals("ДТП отмечено", ReportWords.marked(ReportKind.ACCIDENT, VoiceLanguage.RU))
        assertEquals("Радар отмечен", ReportWords.marked(ReportKind.RADAR, VoiceLanguage.RU))
        assertEquals(ReportDraft.DEFAULT_KIND, ReportKind.CHOSEN_ON_THE_GO.first())
        assertEquals(ReportKind.TRIPOD, ReportDraft.DEFAULT_KIND)
        assertEquals(
            listOf("Тренога", "Пост ДПС", "ДТП"),
            ReportKind.CHOSEN_ON_THE_GO.map { ReportWords.title(it, VoiceLanguage.RU) },
        )
        assertEquals(
            listOf("Uch oyoq", "YPX posti", "YTH"),
            ReportKind.CHOSEN_ON_THE_GO.map { ReportWords.title(it, VoiceLanguage.UZ) },
        )
    }

    @Test
    fun cameraAlertHoldsChoice() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = true)
        assertTrue(draft.pause(nowSec = t0 + 1.0))
        assertEquals(ReportDraft.Effect.None, draft.expire(nowSec = t0 + 11.0))
        assertNotNull(draft.choosing)
        val back = draft.resume(nowSec = t0 + 11.0, minimumSec = 1.5)
        assertEquals(t0 + 13.0, back!!, 1e-9)
        assertEquals(ReportDraft.Effect.None, draft.expire(nowSec = t0 + 12.9))
        assertEquals(ReportDraft.Effect.Cancelled, draft.cancel())
    }

    @Test
    fun flickeringAlertKeepsChoice() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = true)
        var now = t0 + 1.0
        repeat(3) {
            assertTrue(draft.pause(nowSec = now))
            now += 0.4
            val deadline = draft.resume(nowSec = now, minimumSec = 1.5)
            assertNotNull(deadline)
            assertTrue(deadline!! - now >= 1.5 - 1e-9)
            now += 1.2
            assertEquals(ReportDraft.Effect.None, draft.expire(nowSec = now))
        }
        assertNotNull(draft.choosing)
        assertTrue(draft.pause(nowSec = now))
        assertFalse(draft.pause(nowSec = now))
    }

    @Test
    fun pauseOnlyWhileChoosingOrSent() {
        val draft = ReportDraft()
        assertFalse(draft.pause(nowSec = t0))
        assertNull(draft.resume(nowSec = t0, minimumSec = 1.5))
        draft.tap(touch(), refusal = null, showsChoice = true)
        assertTrue(draft.pause(nowSec = t0))
        assertEquals(ReportDraft.Effect.Send(touch(), ReportKind.POST), draft.choose(ReportKind.POST))
        assertNull(draft.resume(nowSec = t0 + 1.0, minimumSec = 1.5))
    }

    @Test
    fun cameraAlertHoldsUndo() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = false)
        draft.finished(delivered = true, serverId = 7, queued = false, nowSec = t0)
        assertTrue(draft.pause(nowSec = t0 + 2.0))
        assertTrue(draft.isPaused)
        assertFalse(draft.closeUndo(nowSec = t0 + 30.0))
        val back = draft.resume(nowSec = t0 + 30.0, minimumSec = 1.5, undoMinimumSec = 5.0)
        assertEquals(t0 + 36.0, back!!, 1e-9)
        assertEquals(t0 + 36.0, draft.sent!!.undoUntilSec, 1e-9)
        assertFalse(draft.closeUndo(nowSec = t0 + 35.0))
        assertTrue(draft.closeUndo(nowSec = t0 + 36.0))
    }

    @Test
    fun undoComesBackWithMinimum() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = false)
        draft.finished(delivered = true, serverId = 7, queued = false, nowSec = t0)
        assertTrue(draft.pause(nowSec = t0 + 7.5))
        val back = draft.resume(nowSec = t0 + 20.0, minimumSec = 1.5, undoMinimumSec = 5.0)
        assertEquals(t0 + 25.0, back!!, 1e-9)
    }

    @Test
    fun undoPauseEdges() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = false)
        draft.finished(delivered = true, serverId = 7, queued = false, nowSec = t0)
        assertFalse(draft.pause(nowSec = t0 + 8.0))
        assertTrue(draft.pause(nowSec = t0 + 1.0))
        draft.undone()
        assertFalse(draft.isPaused)
        assertNull(draft.resume(nowSec = t0 + 2.0, minimumSec = 1.5))
    }

    @Test
    fun waitingForServerPauseIsSaidSo() {
        val draft = ReportDraft()
        draft.tap(touch(), refusal = null, showsChoice = false)
        draft.finished(delivered = true, serverId = null, queued = true, waitsForPause = true, nowSec = t0)
        val sent = draft.sent
        assertNotNull(sent)
        assertTrue(sent!!.waitsForPause)
        assertTrue(sent.canUndo)
        assertEquals("Уйдёт через пару минут", ReportWords.sentDetail(sent, VoiceLanguage.RU))
        assertEquals("Bir-ikki daqiqadan soʻng yuboriladi", ReportWords.sentDetail(sent, VoiceLanguage.UZ))
    }

    @Test
    fun carDraftIsNotPausedByPhone() {
        for (carSource in listOf(ReportDraft.Source.CAR_MAP, ReportDraft.Source.CAR_ALERT)) {
            val draft = ReportDraft()
            draft.tap(touch(carSource), refusal = null, showsChoice = true)
            assertEquals(carSource, draft.origin)
            assertFalse(draft.pause(nowSec = t0 + 1.0))
            assertEquals(ReportDraft.Effect.Send(touch(carSource), ReportKind.TRIPOD), draft.choose(ReportKind.TRIPOD))
            draft.finished(delivered = true, serverId = 3, queued = false, nowSec = t0 + 2.0)
            assertFalse(draft.pause(nowSec = t0 + 3.0))
        }
    }
}
