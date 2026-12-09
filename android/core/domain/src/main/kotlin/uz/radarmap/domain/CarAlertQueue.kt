package uz.radarmap.domain

/**
 * Чистая логика экрана автомобиля Android Auto / CarPlay:
 * - 9-уровневая очередь баннеров (`CarAlertQueue`, зеркало `CarPlayBanners.swift`)
 * - правила показа камеры в машине (`CarCameraCue`, зеркало `CarPlayCameraCue.swift`)
 * - выбор типа отметки и обратный отсчёт (`CarReportChoice`, зеркало `CarPlayReportChoice.swift`)
 */
object CarAlertQueue {

    /** Приоритет баннера в машине — по убыванию важности (0 = самый старший). */
    enum class Kind(val priority: Int) {
        CAMERA(0),          // Камера впереди (никогда не вытесняется ничем)
        REPORT(1),          // Ответ на «Радар!» (3 с отсчёт → 8 с Отменить)
        DETOUR(2),          // Объезд пробки быстрее
        JAM(3),             // Пробка впереди
        ROAD_WEATHER(4),    // Погода на перевале
        PASS_QUESTION(5),   // «Тренога ещё стоит?» после проезда
        OFFER(6),           // Предложение маршрута / оффлайн-карты
        INFO(7),            // Короткий тост («Поездка началась»)
        WEATHER_TODAY(8),   // Сводка погоды дня (гололёд/туман)
    }

    data class Entry(
        val id: String,
        val kind: Kind,
        val title: String,
        val subtitle: String? = null,
        val expiresAtSec: Double? = null,
    )

    /** Выбирает один старший живой баннер для показа в `NavigationTemplate`. */
    fun pick(entries: List<Entry>, nowSec: Double): Entry? =
        entries
            .filter { it.expiresAtSec == null || it.expiresAtSec > nowSec }
            .minByOrNull { it.kind.priority }

    /** Может ли новый баннер вытеснить текущий (старший или тот же вид). */
    fun canPreempt(incoming: Kind, current: Kind?): Boolean =
        current == null || incoming.priority <= current.priority
}

object CarCameraCue {
    data class Cue(
        val showBanner: Boolean,
        val mapAlertId: Int?,
        val showDistanceLabel: Boolean,
    ) {
        companion object {
            val NONE = Cue(false, null, false)
        }
    }

    fun decide(cameraId: Int?, approaching: Boolean, familiar: Boolean): Cue {
        if (!approaching || cameraId == null || familiar) return Cue.NONE
        return Cue(showBanner = true, mapAlertId = cameraId, showDistanceLabel = true)
    }

    enum class DockItem { ARRIVAL, GHOST, TRIP, SPEED }

    fun dock(
        ownArrival: Boolean,
        hasRoute: Boolean,
        hasGhost: Boolean,
        tripActive: Boolean,
        fitsSecond: Boolean,
    ): List<DockItem> {
        val items = ArrayList<DockItem>(2)
        if (fitsSecond) {
            when {
                ownArrival -> items.add(DockItem.ARRIVAL)
                !hasRoute && hasGhost -> items.add(DockItem.GHOST)
                !hasRoute && tripActive -> items.add(DockItem.TRIP)
            }
        }
        items.add(DockItem.SPEED)
        return items
    }
}

object CarReportChoice {
    const val AUTO_SUBMIT_SECONDS: Double = 3.0
    const val UNDO_WINDOW_SECONDS: Double = 8.0
    const val UNDO_MIN_RETURN_SECONDS: Double = 5.0
    const val QUESTION_MAX_KMH: Double = 10.0

    fun showsUndoBanner(remainingSec: Double): Boolean = remainingSec >= UNDO_MIN_RETURN_SECONDS

    fun canAskPassQuestion(speedKmh: Double, isApproachingCamera: Boolean): Boolean =
        !isApproachingCamera && speedKmh < QUESTION_MAX_KMH
}
