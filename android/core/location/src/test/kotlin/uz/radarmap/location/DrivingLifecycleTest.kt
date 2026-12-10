package uz.radarmap.location

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.VoiceMode
import uz.radarmap.domain.AlertContext
import uz.radarmap.domain.AlertPolicy
import uz.radarmap.domain.AutoStartPolicy
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraBeepPolicy
import uz.radarmap.domain.DeepLink
import uz.radarmap.domain.MaintenanceItem
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.SpeedDecelerationTracker
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.VoiceDirector
import java.time.ZoneOffset
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class DrivingLifecycleTest {

    @Before
    fun setUp() {
        DrivingServiceBridge.resetForTest()
    }

    @After
    fun tearDown() {
        DrivingServiceBridge.resetForTest()
    }

    // ==================== P0-1: DrivingServiceBridge cold-start buffering ====================

    @Test
    fun coldStartBufferedCommandsAreDrainedInOrderAndLiveCommandsFollowWithoutDuplication() = runTest {
        val btCmd = DrivingServiceBridge.Command.BluetoothAclChanged(
            connected = true,
            name = "Chevrolet MyLink",
            address = "AA:BB:CC:DD:EE:FF",
            isCarClass = true,
        )
        val motionCmd = DrivingServiceBridge.Command.MotionTransition(
            inVehicle = true,
            walking = false,
            still = false,
        )

        // Холодный старт: команды приходят ДО подключения LocationEngine.startObserving()
        DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.StartTrip)
        DrivingServiceBridge.emitCommand(btCmd)
        DrivingServiceBridge.emitCommand(motionCmd)

        val received = mutableListOf<DrivingServiceBridge.Command>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            DrivingServiceBridge.commands
                .onSubscription {
                    val pending = DrivingServiceBridge.attachConsumerAndDrain()
                    received.addAll(pending)
                }
                .collect { cmd ->
                    received.add(cmd)
                }
        }

        // Повторный drain не возвращает устаревшие команды
        assertTrue(DrivingServiceBridge.drainPendingCommands().isEmpty())

        // После подключения новые команды идут напрямую в поток без дублей и не копятся в pending
        DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.ReportRadar)
        DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.ToggleSound)

        assertEquals(
            listOf(
                DrivingServiceBridge.Command.StartTrip,
                btCmd,
                motionCmd,
                DrivingServiceBridge.Command.ReportRadar,
                DrivingServiceBridge.Command.ToggleSound,
            ),
            received,
        )
        assertTrue(DrivingServiceBridge.drainPendingCommands().isEmpty())
        collectJob.cancel()
    }

    @Test
    fun detachedConsumerResumesBufferingAndQueueIsBounded() {
        DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.StartTrip)
        DrivingServiceBridge.markConsumerAttached()
        assertEquals(listOf(DrivingServiceBridge.Command.StartTrip), DrivingServiceBridge.drainPendingCommands())
        assertTrue(DrivingServiceBridge.drainPendingCommands().isEmpty())

        // Пока потребитель подключён — команды не оседают в pending
        DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.ReportRadar)
        assertTrue(DrivingServiceBridge.drainPendingCommands().isEmpty())

        // После отключения — снова буферизуются, но размер очереди ограничен 32 командами
        DrivingServiceBridge.markConsumerDetached()
        for (i in 1..40) {
            DrivingServiceBridge.emitCommand(
                DrivingServiceBridge.Command.CngAnswer(kind = "gas_$i", lat = 41.3, lon = 69.2),
            )
        }
        val drained = DrivingServiceBridge.drainPendingCommands()
        assertEquals(32, drained.size)
        assertEquals("gas_9", (drained.first() as DrivingServiceBridge.Command.CngAnswer).kind)
        assertEquals("gas_40", (drained.last() as DrivingServiceBridge.Command.CngAnswer).kind)
    }

    // ==================== P0-3: Traffic jam & CNG queue protection ====================

    @Test
    fun stationaryGpsFixesKeepWatchdogFreshAcrossLongTrafficJam() {
        var elapsedMs = 1_000_000L
        DrivingServiceBridge.noteMovementOrFix(elapsedMs)

        // 10 минут пробки (0 км/ч), каждые 10 секунд приходит валидный GPS-фикс
        repeat(60) {
            elapsedMs += 10_000L
            assertTrue(DrivingServiceBridge.lastFixAgeMs(elapsedMs) < DrivingForegroundService.GPS_STALE_WATCHDOG_MS)
            DrivingServiceBridge.noteMovementOrFix(elapsedMs)
        }
        assertEquals(0L, DrivingServiceBridge.lastFixAgeMs(elapsedMs))
        assertEquals(5_000L, DrivingServiceBridge.lastFixAgeMs(elapsedMs + 5_000L))

        // Реальная потеря GPS на 5 минут + 1 секунда превышает порог сторожа
        val afterBlackoutMs = elapsedMs + DrivingForegroundService.GPS_STALE_WATCHDOG_MS + 1_000L
        assertTrue(DrivingServiceBridge.lastFixAgeMs(afterBlackoutMs) >= DrivingForegroundService.GPS_STALE_WATCHDOG_MS)
    }

    @Test
    fun autoStopPolicyProtectsManualAndCarLinkTripsInTrafficJams() {
        // Ручная поездка НИКОГДА не авто-останавливается в пробке или очереди на АГНКС
        assertFalse(
            LocationEngine.shouldAutoStopTrip(
                startedAutomatically = false,
                stationarySec = AutoStartPolicy.AUTO_STOP_STATIONARY_SECONDS,
                walkingSec = 0.0,
            ),
        )
        assertFalse(
            LocationEngine.shouldAutoStopTrip(
                startedAutomatically = false,
                stationarySec = 1800.0,
                walkingSec = 120.0,
            ),
        )

        // Поездка по CarLink не авто-останавливается по таймеру простоя (ждёт Bluetooth grace)
        assertFalse(
            LocationEngine.shouldAutoStopTrip(
                startedAutomatically = true,
                stationarySec = 600.0,
                walkingSec = 60.0,
                startedByCarLink = true,
            ),
        )

        // Автозапущенная поездка НЕ останавливается до 5 мин стояния и до 45 с ходьбы
        assertFalse(
            LocationEngine.shouldAutoStopTrip(
                startedAutomatically = true,
                stationarySec = AutoStartPolicy.AUTO_STOP_STATIONARY_SECONDS - 1.0,
                walkingSec = AutoStartPolicy.AUTO_STOP_WALKING_SECONDS - 1.0,
            ),
        )

        // Автозапущенная поездка останавливается ровно на 5 мин стояния или 45 с ходьбы
        assertTrue(
            LocationEngine.shouldAutoStopTrip(
                startedAutomatically = true,
                stationarySec = AutoStartPolicy.AUTO_STOP_STATIONARY_SECONDS,
                walkingSec = 0.0,
            ),
        )
        assertTrue(
            LocationEngine.shouldAutoStopTrip(
                startedAutomatically = true,
                stationarySec = 0.0,
                walkingSec = AutoStartPolicy.AUTO_STOP_WALKING_SECONDS,
            ),
        )
    }

    // ==================== P0-4: Voice night-mode, familiar cameras, tolerance ====================

    @Test
    fun nightVoiceFlagAndToleranceControlVoiceDirectorCorrectly() {
        // Ночной тихий голос включён -> ночью на трассе BRIEF, днём CALM
        assertTrue(LocationEngine.effectiveNightVoiceFlag(isNightTime = true, nightVoiceEnabled = true))
        assertFalse(LocationEngine.effectiveNightVoiceFlag(isNightTime = true, nightVoiceEnabled = false))
        assertFalse(LocationEngine.effectiveNightVoiceFlag(isNightTime = false, nightVoiceEnabled = true))

        val nightBrief = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.HIGHWAY,
                limitKmh = 100,
                overKmh = 0.0,
                isNight = LocationEngine.effectiveNightVoiceFlag(isNightTime = true, nightVoiceEnabled = true),
                toleranceKmh = 5.0,
            ),
        )
        assertEquals(VoiceDirector.Voice.BRIEF, nightBrief.voice)

        val nightDisabledFull = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.HIGHWAY,
                limitKmh = 100,
                overKmh = 0.0,
                isNight = LocationEngine.effectiveNightVoiceFlag(isNightTime = true, nightVoiceEnabled = false),
                toleranceKmh = 5.0,
            ),
        )
        assertEquals(VoiceDirector.Voice.CALM, nightDisabledFull.voice)

        // Пользовательский допуск +10 км/ч: +8 км/ч ещё не URGENT; при допуске +5 км/ч уже URGENT
        val withinUserTol = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.HIGHWAY,
                limitKmh = 70,
                overKmh = 8.0,
                isNight = false,
                toleranceKmh = 10.0,
            ),
        )
        assertEquals(VoiceDirector.Voice.CALM, withinUserTol.voice)

        val overDefaultTol = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.HIGHWAY,
                limitKmh = 70,
                overKmh = 8.0,
                isNight = false,
                toleranceKmh = 5.0,
            ),
        )
        assertEquals(VoiceDirector.Voice.URGENT, overDefaultTol.voice)
    }

    @Test
    fun familiarCameraIdsRequireSixCalmPassesWithinThirtyDaysWithoutViolations() {
        val nowSec = 1_750_000_000.0
        val recentSec = nowSec - 5 * 86_400.0
        val oldSec = nowSec - 35 * 86_400.0

        fun pass(id: String, camId: Int, speed: Double, limit: Int, ts: Double) = PassedCamera(
            id = id,
            cameraId = camId,
            typeRaw = "Стационар радар",
            location = "Ташкент",
            speedKmh = speed,
            dateEpochSec = ts,
            limitKmh = limit,
        )

        val history = listOf(
            TripRecord(
                id = recentSec,
                startedAtEpochSec = recentSec - 1200.0,
                endedAtEpochSec = recentSec,
                distanceMeters = 10_000.0,
                maxSpeedKmh = 75.0,
                passed = buildList {
                    // Камера 101: 6 спокойных проездов -> знакомая
                    repeat(6) { i -> add(pass("101-$i", 101, 58.0, 60, recentSec - i * 100.0)) }
                    // Камера 102: только 5 спокойных проездов -> НЕ знакомая
                    repeat(5) { i -> add(pass("102-$i", 102, 58.0, 60, recentSec - i * 100.0)) }
                    // Камера 103: 6 спокойных + 1 нарушение (70 при лимите 60) -> НЕ знакомая
                    repeat(6) { i -> add(pass("103-$i", 103, 58.0, 60, recentSec - i * 100.0)) }
                    add(pass("103-v", 103, 70.0, 60, recentSec - 10.0))
                },
            ),
            TripRecord(
                id = oldSec,
                startedAtEpochSec = oldSec - 1200.0,
                endedAtEpochSec = oldSec,
                distanceMeters = 5_000.0,
                maxSpeedKmh = 60.0,
                // Камера 104: 6 спокойных проездов, но > 30 дней назад -> НЕ знакомая
                passed = List(6) { i -> pass("104-$i", 104, 55.0, 60, oldSec - i * 60.0) },
            ),
        )

        val familiar = LocationEngine.computeFamiliarCameraIds(
            history = history,
            smartSilenceEnabled = true,
            nowEpochSec = nowSec,
        )
        assertEquals(setOf(101), familiar)
        assertTrue(LocationEngine.isCameraFamiliarForVoice(101, smartSilenceEnabled = true, familiarCameraIds = familiar))
        assertFalse(LocationEngine.isCameraFamiliarForVoice(101, smartSilenceEnabled = false, familiarCameraIds = familiar))
        assertFalse(LocationEngine.isCameraFamiliarForVoice(102, smartSilenceEnabled = true, familiarCameraIds = familiar))

        // При smartSilenceEnabled = false список всегда пуст
        assertTrue(
            LocationEngine.computeFamiliarCameraIds(
                history = history,
                smartSilenceEnabled = false,
                nowEpochSec = nowSec,
            ).isEmpty(),
        )

        // VoiceDirector молчит на знакомую камеру при спокойной езде, но предупреждает при превышении
        val calmFamiliarPlan = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.CITY,
                isFamiliar = true,
                limitKmh = 60,
                overKmh = 0.0,
                toleranceKmh = 5.0,
            ),
        )
        assertEquals(VoiceDirector.Voice.NONE, calmFamiliarPlan.voice)

        val overFamiliarPlan = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.CITY,
                isFamiliar = true,
                limitKmh = 60,
                overKmh = 12.0,
                toleranceKmh = 5.0,
            ),
        )
        assertEquals(VoiceDirector.Voice.URGENT, overFamiliarPlan.voice)
    }

    // ==================== P0-7: Sound toggle sync ====================

    @Test
    fun soundToggleActionSyncsGlobalOffAndTripMuteStates() {
        assertEquals(
            LocationEngine.SoundToggleAction.ENABLE_GLOBAL_AND_UNMUTE,
            LocationEngine.resolveSoundToggleAction(soundEnabled = false, isMutedThisTrip = false),
        )
        assertEquals(
            LocationEngine.SoundToggleAction.ENABLE_GLOBAL_AND_UNMUTE,
            LocationEngine.resolveSoundToggleAction(soundEnabled = false, isMutedThisTrip = true),
        )
        assertEquals(
            LocationEngine.SoundToggleAction.MUTE_THIS_TRIP,
            LocationEngine.resolveSoundToggleAction(soundEnabled = true, isMutedThisTrip = false),
        )
        assertEquals(
            LocationEngine.SoundToggleAction.UNMUTE_THIS_TRIP,
            LocationEngine.resolveSoundToggleAction(soundEnabled = true, isMutedThisTrip = true),
        )
    }

    // ==================== P1-6: Internal deep link signing ====================

    @Test
    fun notificationDeepLinkAppendsInternalSecretAndParsesAsTrusted() {
        val secret = "sec-abc-123"
        val signedStats = NotificationController.appendInternalLinkSecret(
            "radarmap://stats?trip=1700000000.0",
            secret,
        )
        assertEquals("radarmap://stats?trip=1700000000.0&t=sec-abc-123", signedStats)
        val parsedStats = DeepLink.parse(signedStats, secret)
        assertNotNull(parsedStats)
        assertTrue(parsedStats!!.isTrustedInternal)
        assertEquals(DeepLink.OpenStats, parsedStats.link)

        // Повторный вызов не дублирует параметр t=
        assertEquals(signedStats, NotificationController.appendInternalLinkSecret(signedStats, secret))

        val signedTrip = NotificationController.appendInternalLinkSecret("radarmap://trip", secret)
        assertEquals("radarmap://trip?t=sec-abc-123", signedTrip)
        val parsedTrip = DeepLink.parse(signedTrip, secret)
        assertNotNull(parsedTrip)
        assertTrue(parsedTrip!!.isTrustedInternal)
        assertEquals(DeepLink.StartTrip, parsedTrip.link)
    }

    // ==================== P1-2: ReminderWorker helper windows & maintenance ====================

    @Test
    fun reminderWorkerScheduleWindowsAndMaintenancePrioritization() {
        val beforeMorning = ZonedDateTime.of(2026, 10, 5, 6, 29, 0, 0, ZoneOffset.UTC)
        val startMorning = ZonedDateTime.of(2026, 10, 5, 6, 30, 0, 0, ZoneOffset.UTC)
        val endMorning = ZonedDateTime.of(2026, 10, 5, 9, 30, 0, 0, ZoneOffset.UTC)
        val afterMorning = ZonedDateTime.of(2026, 10, 5, 9, 31, 0, 0, ZoneOffset.UTC)
        assertFalse(ReminderWorker.isMorningWeatherWindow(beforeMorning))
        assertTrue(ReminderWorker.isMorningWeatherWindow(startMorning))
        assertTrue(ReminderWorker.isMorningWeatherWindow(endMorning))
        assertFalse(ReminderWorker.isMorningWeatherWindow(afterMorning))

        // Воскресенье 19:00 и Понедельник 08:00 дают один и тот же ключ недели (не шлём дважды)
        val sunEvening = ZonedDateTime.of(2026, 10, 4, 19, 0, 0, 0, ZoneOffset.UTC)
        val monMorning = ZonedDateTime.of(2026, 10, 5, 8, 0, 0, 0, ZoneOffset.UTC)
        val sunAfternoon = ZonedDateTime.of(2026, 10, 4, 14, 0, 0, 0, ZoneOffset.UTC)
        val monAfternoon = ZonedDateTime.of(2026, 10, 5, 13, 0, 0, 0, ZoneOffset.UTC)
        assertEquals("2026-10-05", ReminderWorker.weeklyDigestAnchorKey(sunEvening))
        assertEquals("2026-10-05", ReminderWorker.weeklyDigestAnchorKey(monMorning))
        assertNull(ReminderWorker.weeklyDigestAnchorKey(sunAfternoon))
        assertNull(ReminderWorker.weeklyDigestAnchorKey(monAfternoon))

        val nowSec = 1_750_000_000.0
        val items = listOf(
            MaintenanceItem(id = "ok", title = "Свечи", intervalKm = 30_000, lastDoneKm = 10_000.0),
            MaintenanceItem(id = "soon-days", title = "Страховка", intervalDays = 365, lastDoneEpochSec = nowSec - 355 * 86_400.0),
            MaintenanceItem(id = "overdue-km", title = "Замена масла", intervalKm = 8_000, lastDoneKm = 10_000.0),
        )
        val urgent = ReminderWorker.findUrgentMaintenanceItems(
            items = items,
            nowSec = nowSec,
            currentOdometerKm = 18_200.0,
        )
        assertEquals(2, urgent.size)
        assertEquals("overdue-km", urgent[0].item.id)
        assertTrue(urgent[0].overdue)
        assertEquals("soon-days", urgent[1].item.id)
        assertFalse(urgent[1].overdue)
    }

    // ==================== Quiet City & Braking-Aware Escalation ====================

    @Test
    fun quietCityDefaultLeavesMusicUninterruptedInLimitAndEscalatesWhenNotBraking() {
        val defaults = AppSettingsState()
        assertEquals(VoiceMode.SMART, defaults.voiceMode)
        val tol = defaults.overspeedToleranceKmh.toDouble()

        // Сценарий 1: город, 55 км/ч при лимите 60 км/ч -> ни голоса, ни бипов на L1/L2/L3 (музыка играет на 100%)
        val inLimitPlan = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.SMART,
                context = AlertContext.CITY,
                overKmh = -5.0,
                limitKmh = 60,
                toleranceKmh = tol,
            ),
        )
        assertEquals(VoiceDirector.Voice.NONE, inLimitPlan.voice)
        for (level in 1..3) {
            assertFalse(
                CameraBeepPolicy.shouldBeep(
                    mode = AlertPolicy.VoiceMode.SMART,
                    firedLevel = level,
                    voicePlan = inLimitPlan,
                    isSudden = false,
                    overKmh = -5.0,
                    toleranceKmh = tol,
                    decelerationKmhPerSec = 0.0,
                ),
            )
        }
        assertTrue(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 1, inLimitPlan, exceedsLimit = false, isSudden = false))
        assertFalse(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 2, inLimitPlan, exceedsLimit = false, isSudden = false))
        assertFalse(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 3, inLimitPlan, exceedsLimit = false, isSudden = false))

        // Сценарий 2: 72 км/ч перед камерой 60 км/ч -> L1 голос + бип; водитель тормозит к L2 -> L2 молчит
        val tracker = SpeedDecelerationTracker()
        tracker.record(72.0, 10.0)
        tracker.record(72.0, 11.0)
        val overL1 = 72.0 - 60.0
        val overPlan = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.SMART,
                context = AlertContext.CITY,
                overKmh = overL1,
                limitKmh = 60,
                toleranceKmh = tol,
            ),
        )
        assertEquals(VoiceDirector.Voice.URGENT, overPlan.voice)
        assertTrue(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 1,
                voicePlan = overPlan,
                isSudden = false,
                overKmh = overL1,
                toleranceKmh = tol,
                decelerationKmhPerSec = tracker.decelerationKmhPerSec(11.0),
            ),
        )

        // Водитель нажал на тормоз: 72 -> 67 -> 63 -> 60 за 3 с (сбросил до лимита) -> L2/L3 тихо
        tracker.record(67.0, 12.0)
        tracker.record(63.0, 13.0)
        tracker.record(60.0, 14.0)
        assertFalse(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 2,
                voicePlan = VoiceDirector.Plan.SILENT,
                isSudden = false,
                overKmh = 0.0,
                toleranceKmh = tol,
                decelerationKmhPerSec = tracker.decelerationKmhPerSec(14.0),
            ),
        )

        // Сценарий 3: водитель НЕ тормозит (держит 72 км/ч) -> L2 и L3 срочно бипают
        tracker.reset()
        tracker.record(72.0, 20.0)
        tracker.record(72.0, 21.0)
        tracker.record(72.0, 22.0)
        val noBrakeDecel = tracker.decelerationKmhPerSec(22.0)
        assertEquals(0.0, noBrakeDecel, 1e-6)
        assertTrue(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 2,
                voicePlan = overPlan,
                isSudden = false,
                overKmh = overL1,
                toleranceKmh = tol,
                decelerationKmhPerSec = noBrakeDecel,
            ),
        )
        assertTrue(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 3,
                voicePlan = overPlan,
                isSudden = false,
                overKmh = overL1,
                toleranceKmh = tol,
                decelerationKmhPerSec = noBrakeDecel,
            ),
        )
    }

    // ==================== P3: Post-pass tripod / mobile radar confirm policy ====================

    @Test
    fun shouldPromptTripodVoteAllowsOnlyOtherDriversLiveTripodOrMobileRadarInActiveTrip() {
        fun cam(id: Int, type: String) = Camera(
            id = id,
            lat = 41.3111,
            lon = 69.2797,
            type = type,
            mobileConfirmed = true,
        )

        val tripod = cam(2_000_001, "Тренога")
        val mobileRadar = cam(2_000_002, "Передвижной радар")
        val stationaryCam = cam(101, "Стационар камера")
        val stationaryRadar = cam(102, "Стационар радар")
        val intelligentRadar = cam(103, "Интеллектуал + радар")
        val dpsPost = cam(2_000_003, "Пост ДПС")
        val accident = cam(2_000_004, "ДТП")

        // Живая тренога и передвижной радар в активной поездке -> спрашиваем
        assertTrue(
            shouldPromptTripodVote(
                camera = tripod,
                isTripActive = true,
                isOwnReport = false,
                alreadyVoted = false,
                isPassengerMode = false,
            ),
        )
        assertTrue(
            shouldPromptTripodVote(
                camera = mobileRadar,
                isTripActive = true,
                isOwnReport = false,
                alreadyVoted = false,
                isPassengerMode = false,
            ),
        )

        // Стационарные камеры, посты и ДТП -> никогда не спрашиваем
        for (other in listOf(stationaryCam, stationaryRadar, intelligentRadar, dpsPost, accident)) {
            assertFalse(
                "Не должны спрашивать про ${other.type}",
                shouldPromptTripodVote(
                    camera = other,
                    isTripActive = true,
                    isOwnReport = false,
                    alreadyVoted = false,
                    isPassengerMode = false,
                ),
            )
        }

        // Своя отметка -> не спрашиваем
        assertFalse(
            shouldPromptTripodVote(
                camera = tripod,
                isTripActive = true,
                isOwnReport = true,
                alreadyVoted = false,
                isPassengerMode = false,
            ),
        )

        // Уже проголосовали/скрыли за эту поездку -> не спрашиваем
        assertFalse(
            shouldPromptTripodVote(
                camera = tripod,
                isTripActive = true,
                isOwnReport = false,
                alreadyVoted = true,
                isPassengerMode = false,
            ),
        )

        // Режим пассажира -> не спрашиваем
        assertFalse(
            shouldPromptTripodVote(
                camera = tripod,
                isTripActive = true,
                isOwnReport = false,
                alreadyVoted = false,
                isPassengerMode = true,
            ),
        )

        // Вне поездки (покой) -> не спрашиваем
        assertFalse(
            shouldPromptTripodVote(
                camera = tripod,
                isTripActive = false,
                isOwnReport = false,
                alreadyVoted = false,
                isPassengerMode = false,
            ),
        )
    }
}
