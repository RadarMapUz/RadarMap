// Сгенерировано tools/icons/build.py из tools/icons/masters — руками не править.
// Контуры на сетке 24 (носители — в своих единицах): только M/L/C/Z, абсолютные.
package uz.radarmap.designsystem

import android.graphics.Path
import android.graphics.RectF

object IconPaths {
    enum class Role { STROKE, FILL }

    data class Part(
        val role: Role,
        /** Толщина линии в единицах сетки (у заливки — 0.0). */
        val width: Double,
        val evenOdd: Boolean,
        /** Только в стиле без плашки (контур носителя становится глифом). */
        val bareOnly: Boolean,
        val d: String,
    )

    data class Carrier(
        val width: Double,
        val height: Double,
        /** Квадрат глифа: x, y, сторона. */
        val glyphX: Double,
        val glyphY: Double,
        val glyphSize: Double,
        val anchorBottom: Boolean,
        val d: String,
    )

    val glyphs: Map<String, List<Part>> = mapOf(
        "accident" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 3.5 L 21 19.5 L 3 19.5 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 9.6 L 12 13.8"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 10.7 16.7 C 10.7 15.982 11.282 15.4 12 15.4 C 12.718 15.4 13.3 15.982 13.3 16.7 C 13.3 17.418 12.718 18 12 18 C 11.282 18 10.7 17.418 10.7 16.7 Z"),
        ),
        "anchor" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 9.8 4.8 C 9.8 4.014 10.219 3.288 10.9 2.895 C 11.581 2.502 12.419 2.502 13.1 2.895 C 13.781 3.288 14.2 4.014 14.2 4.8 C 14.2 5.586 13.781 6.312 13.1 6.705 C 12.419 7.098 11.581 7.098 10.9 6.705 C 10.219 6.312 9.8 5.586 9.8 4.8 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 7 L 12 20.5 M 8 10.5 L 16 10.5"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 4.5 13.5 C 4.5 17.6 7.9 20.5 12 20.5 C 16.1 20.5 19.5 17.6 19.5 13.5"),
        ),
        "atm" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 4.5 6 L 19.5 6 C 20.605 6 21.5 6.895 21.5 8 L 21.5 16 C 21.5 17.105 20.605 18 19.5 18 L 4.5 18 C 3.395 18 2.5 17.105 2.5 16 L 2.5 8 C 2.5 6.895 3.395 6 4.5 6 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 9.3 12 C 9.3 11.035 9.815 10.144 10.65 9.662 C 11.485 9.179 12.515 9.179 13.35 9.662 C 14.185 10.144 14.7 11.035 14.7 12 C 14.7 12.965 14.185 13.856 13.35 14.338 C 12.515 14.821 11.485 14.821 10.65 14.338 C 9.815 13.856 9.3 12.965 9.3 12 Z"),
        ),
        "ball" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3.2 12 C 3.2 7.14 7.14 3.2 12 3.2 C 16.86 3.2 20.8 7.14 20.8 12 C 20.8 16.86 16.86 20.8 12 20.8 C 7.14 20.8 3.2 16.86 3.2 12 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3.4 12 L 20.6 12"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6.3 5.4 C 8.9 8.6 8.9 15.4 6.3 18.6 M 17.7 5.4 C 15.1 8.6 15.1 15.4 17.7 18.6"),
        ),
        "bank" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12.699 2.89 L 20.801 7.41 C 21.267 7.67 21.233 7.8 20.7 7.8 L 3.3 7.8 C 2.767 7.8 2.733 7.67 3.199 7.41 L 11.301 2.89 C 11.767 2.63 12.233 2.63 12.699 2.89 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 5.5 10.5 L 5.5 17 M 10 10.5 L 10 17 M 14 10.5 L 14 17 M 18.5 10.5 L 18.5 17"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 3.3 19 L 20.7 19 C 20.912 19 21.116 19.084 21.266 19.234 C 21.416 19.384 21.5 19.588 21.5 19.8 L 21.5 20.8 C 21.5 21.012 21.416 21.216 21.266 21.366 C 21.116 21.516 20.912 21.6 20.7 21.6 L 3.3 21.6 C 3.088 21.6 2.884 21.516 2.734 21.366 C 2.584 21.216 2.5 21.012 2.5 20.8 L 2.5 19.8 C 2.5 19.588 2.584 19.384 2.734 19.234 C 2.884 19.084 3.088 19 3.3 19 Z"),
        ),
        "bazaar" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 5 3.5 L 19 3.5 L 21.5 9.5 C 21.5 10.8 20.4 11.8 19.1 11.8 C 17.8 11.8 16.75 10.8 16.75 9.5 C 16.75 10.8 15.7 11.8 14.4 11.8 C 13.1 11.8 12 10.8 12 9.5 C 12 10.8 10.9 11.8 9.6 11.8 C 8.3 11.8 7.25 10.8 7.25 9.5 C 7.25 10.8 6.2 11.8 4.9 11.8 C 3.6 11.8 2.5 10.8 2.5 9.5 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 4.6 14.2 L 4.6 20.6 L 19.4 20.6 L 19.4 14.2"),
        ),
        "bicycle" to listOf(
            Part(role = Role.STROKE, width = 1.8, evenOdd = false, bareOnly = false, d = "M 2 15.5 C 2 13.291 3.791 11.5 6 11.5 C 8.209 11.5 10 13.291 10 15.5 C 10 17.709 8.209 19.5 6 19.5 C 3.791 19.5 2 17.709 2 15.5 Z M 14 15.5 C 14 13.291 15.791 11.5 18 11.5 C 20.209 11.5 22 13.291 22 15.5 C 22 17.709 20.209 19.5 18 19.5 C 15.791 19.5 14 17.709 14 15.5 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6 15.5 L 9.5 9 L 16 9 L 18 15.5 M 9.5 9 L 12.5 15.5 L 16 9 M 8 6.5 L 11 6.5 M 14.8 6.5 L 17.2 6.5"),
        ),
        "book" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 6.6 C 10 5 7 4.4 3 4.9 L 3 18.4 C 7 17.9 10 18.5 12 20 C 14 18.5 17 17.9 21 18.4 L 21 4.9 C 17 4.4 14 5 12 6.6 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 6.6 L 12 19.6"),
        ),
        "busStop" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 7 2.5 L 17 2.5 C 18.105 2.5 19 3.395 19 4.5 L 19 16.5 C 19 17.605 18.105 18.5 17 18.5 L 7 18.5 C 5.895 18.5 5 17.605 5 16.5 L 5 4.5 C 5 3.395 5.895 2.5 7 2.5 Z M 9.3 5 L 14.7 5 C 15.805 5 16.7 5.895 16.7 7 L 16.7 9 C 16.7 10.105 15.805 11 14.7 11 L 9.3 11 C 8.77 11 8.261 10.789 7.886 10.414 C 7.511 10.039 7.3 9.53 7.3 9 L 7.3 7 C 7.3 6.47 7.511 5.961 7.886 5.586 C 8.261 5.211 8.77 5 9.3 5 Z M 7.3 15 C 7.3 14.282 7.882 13.7 8.6 13.7 C 9.318 13.7 9.9 14.282 9.9 15 C 9.9 15.718 9.318 16.3 8.6 16.3 C 7.882 16.3 7.3 15.718 7.3 15 Z M 14.1 15 C 14.1 14.536 14.348 14.106 14.75 13.874 C 15.152 13.642 15.648 13.642 16.05 13.874 C 16.452 14.106 16.7 14.536 16.7 15 C 16.7 15.464 16.452 15.894 16.05 16.126 C 15.648 16.358 15.152 16.358 14.75 16.126 C 14.348 15.894 14.1 15.464 14.1 15 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 7.7 17.5 L 8.3 17.5 C 8.963 17.5 9.5 18.037 9.5 18.7 L 9.5 19.9 C 9.5 20.563 8.963 21.1 8.3 21.1 L 7.7 21.1 C 7.037 21.1 6.5 20.563 6.5 19.9 L 6.5 18.7 C 6.5 18.037 7.037 17.5 7.7 17.5 Z M 15.7 17.5 L 16.3 17.5 C 16.963 17.5 17.5 18.037 17.5 18.7 L 17.5 19.9 C 17.5 20.563 16.963 21.1 16.3 21.1 L 15.7 21.1 C 15.037 21.1 14.5 20.563 14.5 19.9 L 14.5 18.7 C 14.5 18.037 15.037 17.5 15.7 17.5 Z"),
        ),
        "cafe" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 4.5 8.5 L 15.5 8.5 L 15.5 13.5 C 15.5 16.5 13 19 10 19 C 7 19 4.5 16.5 4.5 13.5 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 15.5 10.3 L 17.3 10.3 C 19 10.3 20.3 11.6 20.3 13.2 C 20.3 14.9 19 16.1 17.3 16.1 L 15 16.1"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 8 3.2 L 8 5.6 M 12 3.2 L 12 5.6"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3.5 21.2 L 16.5 21.2"),
        ),
        "camera" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 5.71 5.589 L 14.346 7.742 C 14.809 7.858 15.207 8.153 15.453 8.562 C 15.699 8.971 15.772 9.461 15.657 9.924 L 14.955 12.738 C 14.84 13.201 14.545 13.6 14.136 13.846 C 13.726 14.091 13.236 14.165 12.773 14.049 L 4.137 11.896 C 3.674 11.781 3.276 11.486 3.03 11.077 C 2.784 10.667 2.711 10.177 2.826 9.714 L 3.528 6.9 C 3.643 6.437 3.938 6.039 4.347 5.793 C 4.757 5.547 5.247 5.474 5.71 5.589 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 16.99 9.535 L 19.125 10.068 C 19.768 10.228 20.159 10.879 19.999 11.522 L 19.539 13.366 C 19.379 14.009 18.728 14.4 18.085 14.24 L 15.95 13.708 C 15.307 13.547 14.916 12.896 15.076 12.253 L 15.536 10.409 C 15.696 9.766 16.347 9.375 16.99 9.535 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 4.156 2.728 L 20.651 6.841"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 7.5 14.2 L 7.5 19 M 4 19.6 L 11 19.6"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 5.312 8.839 C 5.472 8.196 6.123 7.805 6.766 7.965 C 7.41 8.126 7.801 8.777 7.641 9.42 C 7.48 10.063 6.829 10.454 6.186 10.294 C 5.543 10.134 5.151 9.482 5.312 8.839 Z"),
        ),
        "car" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6.5 11 L 8 7.6 C 8.2 7.1 8.7 6.8 9.2 6.8 L 14.8 6.8 C 15.3 6.8 15.8 7.1 16 7.6 L 17.5 11"),
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 6 11 L 18 11 C 19.105 11 20 11.895 20 13 L 20 15.5 C 20 16.605 19.105 17.5 18 17.5 L 6 17.5 C 4.895 17.5 4 16.605 4 15.5 L 4 13 C 4 11.895 4.895 11 6 11 Z M 6.3 14.2 C 6.3 13.482 6.882 12.9 7.6 12.9 C 8.318 12.9 8.9 13.482 8.9 14.2 C 8.9 14.918 8.318 15.5 7.6 15.5 C 6.882 15.5 6.3 14.918 6.3 14.2 Z M 15.1 14.2 C 15.1 13.482 15.682 12.9 16.4 12.9 C 17.118 12.9 17.7 13.482 17.7 14.2 C 17.7 14.918 17.118 15.5 16.4 15.5 C 15.682 15.5 15.1 14.918 15.1 14.2 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 6.7 16.5 L 7.5 16.5 C 8.163 16.5 8.7 17.037 8.7 17.7 L 8.7 18.8 C 8.7 19.463 8.163 20 7.5 20 L 6.7 20 C 6.037 20 5.5 19.463 5.5 18.8 L 5.5 17.7 C 5.5 17.037 6.037 16.5 6.7 16.5 Z M 16.5 16.5 L 17.3 16.5 C 17.963 16.5 18.5 17.037 18.5 17.7 L 18.5 18.8 C 18.5 19.463 17.963 20 17.3 20 L 16.5 20 C 15.837 20 15.3 19.463 15.3 18.8 L 15.3 17.7 C 15.3 17.037 15.837 16.5 16.5 16.5 Z"),
        ),
        "carRepair" to listOf(
            Part(role = Role.STROKE, width = 2.4, evenOdd = false, bareOnly = false, d = "M 19.44 9.19 C 19.161 10.784 17.949 12.052 16.37 12.404 C 14.791 12.756 13.156 12.122 12.226 10.798 C 11.297 9.474 11.256 7.72 12.124 6.355 C 12.992 4.989 14.596 4.281 16.19 4.56"),
            Part(role = Role.STROKE, width = 3.0, evenOdd = false, bareOnly = false, d = "M 12.9 11.1 L 5 19"),
        ),
        "carWash" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6.5 14.2 L 8 10.8 C 8.2 10.3 8.7 10 9.2 10 L 14.8 10 C 15.3 10 15.8 10.3 16 10.8 L 17.5 14.2"),
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 6 14.2 L 18 14.2 C 19.105 14.2 20 15.095 20 16.2 L 20 18.7 C 20 19.805 19.105 20.7 18 20.7 L 6 20.7 C 4.895 20.7 4 19.805 4 18.7 L 4 16.2 C 4 15.095 4.895 14.2 6 14.2 Z M 6.3 17.4 C 6.3 16.682 6.882 16.1 7.6 16.1 C 8.318 16.1 8.9 16.682 8.9 17.4 C 8.9 18.118 8.318 18.7 7.6 18.7 C 6.882 18.7 6.3 18.118 6.3 17.4 Z M 15.1 17.4 C 15.1 16.682 15.682 16.1 16.4 16.1 C 17.118 16.1 17.7 16.682 17.7 17.4 C 17.7 18.118 17.118 18.7 16.4 18.7 C 15.682 18.7 15.1 18.118 15.1 17.4 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 6.7 19.7 L 7.5 19.7 C 8.163 19.7 8.7 20.237 8.7 20.9 L 8.7 22 C 8.7 22.663 8.163 23.2 7.5 23.2 L 6.7 23.2 C 6.037 23.2 5.5 22.663 5.5 22 L 5.5 20.9 C 5.5 20.237 6.037 19.7 6.7 19.7 Z M 16.5 19.7 L 17.3 19.7 C 17.963 19.7 18.5 20.237 18.5 20.9 L 18.5 22 C 18.5 22.663 17.963 23.2 17.3 23.2 L 16.5 23.2 C 15.837 23.2 15.3 22.663 15.3 22 L 15.3 20.9 C 15.3 20.237 15.837 19.7 16.5 19.7 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12 1 C 12 1 9.9 3.5 9.9 4.9 C 9.9 6.1 10.8 7 12 7 C 13.2 7 14.1 6.1 14.1 4.9 C 14.1 3.5 12 1 12 1 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 5.8 1.8 C 5.8 1.8 3.7 4.3 3.7 5.7 C 3.7 6.9 4.6 7.8 5.8 7.8 C 7 7.8 7.9 6.9 7.9 5.7 C 7.9 4.3 5.8 1.8 5.8 1.8 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 18.2 1.8 C 18.2 1.8 16.1 4.3 16.1 5.7 C 16.1 6.9 17 7.8 18.2 7.8 C 19.4 7.8 20.3 6.9 20.3 5.7 C 20.3 4.3 18.2 1.8 18.2 1.8 Z"),
        ),
        "cemetery" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 7 20 L 7 10 C 7 6.7 9.2 4 12 4 C 14.8 4 17 6.7 17 10 L 17 20 Z M 11 7 L 13 7 L 13 9.5 L 15.2 9.5 L 15.2 11.5 L 13 11.5 L 13 16 L 11 16 L 11 11.5 L 8.8 11.5 L 8.8 9.5 L 11 9.5 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 4 21 L 20 21"),
        ),
        "charging" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 13.125 3.143 L 5.875 12.957 C 5.558 13.386 5.667 13.6 6.2 13.6 L 10.4 13.6 C 10.933 13.6 11.167 13.865 11.1 14.394 L 10.3 20.706 C 10.233 21.235 10.359 21.286 10.677 20.858 L 18.123 10.842 C 18.441 10.414 18.333 10.2 17.8 10.2 L 13.6 10.2 C 13.067 10.2 12.828 9.935 12.883 9.404 L 13.517 3.296 C 13.572 2.765 13.442 2.714 13.125 3.143 Z"),
        ),
        "church" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 5 21 L 5 12.2 L 12 7.4 L 19 12.2 L 19 21 Z M 11.8 15.6 L 12.2 15.6 C 12.598 15.6 12.979 15.758 13.261 16.039 C 13.542 16.321 13.7 16.702 13.7 17.1 L 13.7 19.5 C 13.7 20.328 13.028 21 12.2 21 L 11.8 21 C 10.972 21 10.3 20.328 10.3 19.5 L 10.3 17.1 C 10.3 16.702 10.458 16.321 10.739 16.039 C 11.021 15.758 11.402 15.6 11.8 15.6 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 1.8 L 12 6.4 M 9.9 3.8 L 14.1 3.8"),
        ),
        "closure" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 6.2 9.8 L 17.8 9.8 C 18.463 9.8 19 10.337 19 11 L 19 13 C 19 13.663 18.463 14.2 17.8 14.2 L 6.2 14.2 C 5.537 14.2 5 13.663 5 13 L 5 11 C 5 10.337 5.537 9.8 6.2 9.8 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = true, d = "M 2 12 C 2 6.477 6.477 2 12 2 C 17.523 2 22 6.477 22 12 C 22 17.523 17.523 22 12 22 C 6.477 22 2 17.523 2 12 Z"),
        ),
        "cloud" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 7.2 14 C 5 14 3.2 12.3 3.2 10.1 C 3.2 8.1 4.8 6.4 6.8 6.3 C 7.6 3.9 9.8 2.2 12.5 2.2 C 15.7 2.2 18.3 4.7 18.4 7.8 C 19.9 8.3 20.9 9.6 20.9 11.2 C 20.9 12.8 19.6 14 18 14 Z"),
        ),
        "cng" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 12.4 1.8 C 13.2 6 18.8 8.6 18.8 14.6 C 18.8 18.5 15.8 21.6 12 21.6 C 8.2 21.6 5.2 18.5 5.2 14.6 C 5.2 11.6 6.9 9.5 8.5 8.2 C 8.4 10.4 9.3 11.9 10.6 12.5 C 10 8.4 11 4.8 12.4 1.8 Z M 12.2 12.4 C 13.4 14.4 15.3 15.3 15.3 17.4 C 15.3 19.1 13.9 20.2 12 20.2 C 10.1 20.2 8.7 19.1 8.7 17.4 C 8.7 15.6 10.4 14.8 12.2 12.4 Z"),
        ),
        "drop" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12 2.8 C 12 2.8 5.5 10.5 5.5 14.6 C 5.5 18.3 8.4 21.2 12 21.2 C 15.6 21.2 18.5 18.3 18.5 14.6 C 18.5 10.5 12 2.8 12 2.8 Z"),
        ),
        "dust" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3 9 L 14.5 9 C 16.2 9 17.5 7.7 17.5 6 C 17.5 4.3 16.2 3 14.5 3 C 13 3 11.9 4 11.6 5.3"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3 14 L 12.5 14"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 15.25 14 C 15.25 13.254 15.854 12.65 16.6 12.65 C 17.346 12.65 17.95 13.254 17.95 14 C 17.95 14.746 17.346 15.35 16.6 15.35 C 15.854 15.35 15.25 14.746 15.25 14 Z M 19.25 14 C 19.25 13.254 19.854 12.65 20.6 12.65 C 21.346 12.65 21.95 13.254 21.95 14 C 21.95 14.746 21.346 15.35 20.6 15.35 C 19.854 15.35 19.25 14.746 19.25 14 Z M 3.15 19.6 C 3.15 19.118 3.407 18.672 3.825 18.431 C 4.243 18.19 4.757 18.19 5.175 18.431 C 5.593 18.672 5.85 19.118 5.85 19.6 C 5.85 20.082 5.593 20.528 5.175 20.769 C 4.757 21.01 4.243 21.01 3.825 20.769 C 3.407 20.528 3.15 20.082 3.15 19.6 Z M 7.85 19.6 C 7.85 19.118 8.107 18.672 8.525 18.431 C 8.943 18.19 9.457 18.19 9.875 18.431 C 10.293 18.672 10.55 19.118 10.55 19.6 C 10.55 20.082 10.293 20.528 9.875 20.769 C 9.457 21.01 8.943 21.01 8.525 20.769 C 8.107 20.528 7.85 20.082 7.85 19.6 Z M 12.55 19.6 C 12.55 19.118 12.807 18.672 13.225 18.431 C 13.643 18.19 14.157 18.19 14.575 18.431 C 14.993 18.672 15.25 19.118 15.25 19.6 C 15.25 20.082 14.993 20.528 14.575 20.769 C 14.157 21.01 13.643 21.01 13.225 20.769 C 12.807 20.528 12.55 20.082 12.55 19.6 Z M 17.25 19.6 C 17.25 18.854 17.854 18.25 18.6 18.25 C 19.346 18.25 19.95 18.854 19.95 19.6 C 19.95 20.346 19.346 20.95 18.6 20.95 C 17.854 20.95 17.25 20.346 17.25 19.6 Z"),
        ),
        "entrance" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 11 3.5 L 18.5 3.5 C 19.3 3.5 20 4.2 20 5 L 20 19 C 20 19.8 19.3 20.5 18.5 20.5 L 11 20.5"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 2.5 12 L 13 12 M 9.5 8.5 L 13 12 L 9.5 15.5"),
        ),
        "envelope" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 5 5.5 L 19 5.5 C 20.105 5.5 21 6.395 21 7.5 L 21 16.5 C 21 17.605 20.105 18.5 19 18.5 L 5 18.5 C 3.895 18.5 3 17.605 3 16.5 L 3 7.5 C 3 6.395 3.895 5.5 5 5.5 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 4 7 L 12 13 L 20 7"),
        ),
        "faith" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 4 21 L 4 11 L 12 4.5 L 20 11 L 20 21 Z M 10 12.2 C 10 11.095 10.895 10.2 12 10.2 C 13.105 10.2 14 11.095 14 12.2 C 14 13.305 13.105 14.2 12 14.2 C 10.895 14.2 10 13.305 10 12.2 Z M 11.8 16 L 12.2 16 C 13.028 16 13.7 16.672 13.7 17.5 L 13.7 19.5 C 13.7 20.328 13.028 21 12.2 21 L 11.8 21 C 10.972 21 10.3 20.328 10.3 19.5 L 10.3 17.5 C 10.3 16.672 10.972 16 11.8 16 Z"),
        ),
        "fire" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12 2.5 C 13 6.5 18.5 9 18.5 14.8 C 18.5 18.4 15.6 21.3 12 21.3 C 8.4 21.3 5.5 18.4 5.5 14.8 C 5.5 11 8.3 8.6 9.6 6.2 C 10 9 11 10.4 12.4 10.9 C 11.7 8.2 11.6 5.2 12 2.5 Z"),
        ),
        "flag" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6.5 21 L 6.5 3.5"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6.5 4 L 19 4 L 19 13 L 6.5 13"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 6.5 4 L 10.67 4 L 10.67 8.5 L 6.5 8.5 Z M 14.83 4 L 19 4 L 19 8.5 L 14.83 8.5 Z M 10.67 8.5 L 14.84 8.5 L 14.84 13 L 10.67 13 Z"),
        ),
        "fog" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3.5 6.5 L 16.5 6.5 M 7.5 11 L 20.5 11 M 3.5 15.5 L 15 15.5 M 8.5 20 L 20.5 20"),
        ),
        "food" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6.3 3 L 6.3 8.5 C 6.3 10 7.6 11.3 9.15 11.3 C 10.7 11.3 12 10 12 8.5 L 12 3"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 9.15 11.3 L 9.15 21"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 18 2.8 C 15.7 3.8 14.6 7.3 14.6 12.4 L 18 12.4 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 17.6 12 L 17.6 21"),
        ),
        "frost" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 10.1 14.3 L 10.1 5.2 C 10.1 3.709 11.309 2.5 12.8 2.5 C 14.291 2.5 15.5 3.709 15.5 5.2 L 15.5 14.3 C 16.984 15.454 17.572 17.423 16.962 19.201 C 16.352 20.98 14.68 22.174 12.8 22.174 C 10.92 22.174 9.248 20.98 8.638 19.201 C 8.028 17.423 8.616 15.454 10.1 14.3 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 10.7 17.8 C 10.7 17.05 11.1 16.356 11.75 15.981 C 12.4 15.606 13.2 15.606 13.85 15.981 C 14.5 16.356 14.9 17.05 14.9 17.8 C 14.9 18.55 14.5 19.244 13.85 19.619 C 13.2 19.994 12.4 19.994 11.75 19.619 C 11.1 19.244 10.7 18.55 10.7 17.8 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 2.8 7 L 7.2 7"),
        ),
        "fuel" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 6 3 L 12.5 3 C 13.605 3 14.5 3.895 14.5 5 L 14.5 19 C 14.5 20.105 13.605 21 12.5 21 L 6 21 C 4.895 21 4 20.105 4 19 L 4 5 C 4 3.895 4.895 3 6 3 Z M 8 5.5 L 10.5 5.5 C 11.328 5.5 12 6.172 12 7 L 12 8.5 C 12 9.328 11.328 10 10.5 10 L 8 10 C 7.172 10 6.5 9.328 6.5 8.5 L 6.5 7 C 6.5 6.172 7.172 5.5 8 5.5 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 14.5 10 L 16.5 10 C 17.3 10 18 10.7 18 11.5 L 18 17 C 18 17.8 18.7 18.5 19.5 18.5 C 20.3 18.5 21 17.8 21 17 L 21 8.5 L 18.5 6"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 2.5 21 L 16 21"),
        ),
        "heat" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 7.4 12 C 7.4 9.459 9.459 7.4 12 7.4 C 14.541 7.4 16.6 9.459 16.6 12 C 16.6 14.541 14.541 16.6 12 16.6 C 9.459 16.6 7.4 14.541 7.4 12 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 1.5 L 12 4.5 M 12 19.5 L 12 22.5 M 1.5 12 L 4.5 12 M 19.5 12 L 22.5 12 M 4.6 4.6 L 6.7 6.7 M 17.3 17.3 L 19.4 19.4 M 4.6 19.4 L 6.7 17.3 M 17.3 6.7 L 19.4 4.6"),
        ),
        "hospital" to listOf(
            Part(role = Role.STROKE, width = 3.0, evenOdd = false, bareOnly = false, d = "M 7 4.5 L 7 19.5 M 17 4.5 L 17 19.5 M 7 12 L 17 12"),
        ),
        "hotel" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3 5.5 L 3 19.5 M 3 15.5 L 21 15.5 L 21 19.5 M 10.5 15.5 L 10.5 10.5 L 18.5 10.5 C 19.9 10.5 21 11.6 21 13 L 21 15.5"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 4.6 12.4 C 4.6 11.24 5.54 10.3 6.7 10.3 C 7.86 10.3 8.8 11.24 8.8 12.4 C 8.8 13.56 7.86 14.5 6.7 14.5 C 5.54 14.5 4.6 13.56 4.6 12.4 Z"),
        ),
        "ice" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 2.5 L 12 13.5 M 7.24 5.25 L 16.76 10.75 M 7.24 10.75 L 16.76 5.25"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3 18.5 L 21 18.5"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6 22 L 8 20.5 M 11 22 L 13 20.5 M 16 22 L 18 20.5"),
        ),
        "info" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 9.9 5.3 C 9.9 4.55 10.3 3.856 10.95 3.481 C 11.6 3.106 12.4 3.106 13.05 3.481 C 13.7 3.856 14.1 4.55 14.1 5.3 C 14.1 6.05 13.7 6.744 13.05 7.119 C 12.4 7.494 11.6 7.494 10.95 7.119 C 10.3 6.744 9.9 6.05 9.9 5.3 Z M 11.4 9.5 L 12.6 9.5 C 13.152 9.5 13.6 9.948 13.6 10.5 L 13.6 20 C 13.6 20.552 13.152 21 12.6 21 L 11.4 21 C 10.848 21 10.4 20.552 10.4 20 L 10.4 10.5 C 10.4 9.948 10.848 9.5 11.4 9.5 Z"),
        ),
        "lpg" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 6 10.5 C 6 8.8 7.3 7.5 9 7.5 L 15 7.5 C 16.7 7.5 18 8.8 18 10.5 L 18 19.5 C 18 20.6 17.1 21.5 16 21.5 L 8 21.5 C 6.9 21.5 6 20.6 6 19.5 Z M 6 12.6 L 18 12.6 L 18 14.6 L 6 14.6 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 7.5 L 12 4.2 M 8.6 3.6 L 15.4 3.6"),
        ),
        "mall" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 5.2 8 L 18.8 8 L 18 20.2 C 17.95 20.9 17.4 21.4 16.7 21.4 L 7.3 21.4 C 6.6 21.4 6.05 20.9 6 20.2 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 9 8 L 9 6.8 C 9 5.1 10.3 3.8 12 3.8 C 13.7 3.8 15 5.1 15 6.8 L 15 8"),
        ),
        "metro" to listOf(
            Part(role = Role.STROKE, width = 3.0, evenOdd = false, bareOnly = false, d = "M 5 19 L 5 5.5 L 12 13.5 L 19 5.5 L 19 19"),
        ),
        "mobileRadar" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 4 7 L 12 7 C 13.105 7 14 7.895 14 9 L 14 11.5 C 14 12.605 13.105 13.5 12 13.5 L 4 13.5 C 2.895 13.5 2 12.605 2 11.5 L 2 9 C 2 7.895 2.895 7 4 7 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6 13.5 L 3.5 20.5 L 7 20.5 L 9 13.5"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 16.43 7.77 C 17.865 9.307 17.865 11.693 16.43 13.23 M 18.99 5.39 C 21.67 8.269 21.67 12.731 18.99 15.61"),
        ),
        "note" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 5 17.6 C 5 15.943 6.343 14.6 8 14.6 C 9.657 14.6 11 15.943 11 17.6 C 11 19.257 9.657 20.6 8 20.6 C 6.343 20.6 5 19.257 5 17.6 Z M 14 15.6 C 14 13.943 15.343 12.6 17 12.6 C 18.657 12.6 20 13.943 20 15.6 C 20 17.257 18.657 18.6 17 18.6 C 15.343 18.6 14 17.257 14 15.6 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 10.9 17.6 L 10.9 6 L 19.9 4 L 19.9 15.6"),
        ),
        "other" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 4.4 12 C 4.4 7.803 7.803 4.4 12 4.4 C 16.197 4.4 19.6 7.803 19.6 12 C 19.6 16.197 16.197 19.6 12 19.6 C 7.803 19.6 4.4 16.197 4.4 12 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 9.5 12 C 9.5 10.619 10.619 9.5 12 9.5 C 13.381 9.5 14.5 10.619 14.5 12 C 14.5 13.381 13.381 14.5 12 14.5 C 10.619 14.5 9.5 13.381 9.5 12 Z"),
        ),
        "parkedCar" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6.5 9.6 L 8 6.2 C 8.2 5.7 8.7 5.4 9.2 5.4 L 14.8 5.4 C 15.3 5.4 15.8 5.7 16 6.2 L 17.5 9.6"),
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 6 9.6 L 18 9.6 C 19.105 9.6 20 10.495 20 11.6 L 20 14.1 C 20 15.205 19.105 16.1 18 16.1 L 6 16.1 C 4.895 16.1 4 15.205 4 14.1 L 4 11.6 C 4 10.495 4.895 9.6 6 9.6 Z M 6.3 12.8 C 6.3 12.082 6.882 11.5 7.6 11.5 C 8.318 11.5 8.9 12.082 8.9 12.8 C 8.9 13.518 8.318 14.1 7.6 14.1 C 6.882 14.1 6.3 13.518 6.3 12.8 Z M 15.1 12.8 C 15.1 12.082 15.682 11.5 16.4 11.5 C 17.118 11.5 17.7 12.082 17.7 12.8 C 17.7 13.518 17.118 14.1 16.4 14.1 C 15.682 14.1 15.1 13.518 15.1 12.8 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 6.7 15.1 L 7.5 15.1 C 8.163 15.1 8.7 15.637 8.7 16.3 L 8.7 17.4 C 8.7 18.063 8.163 18.6 7.5 18.6 L 6.7 18.6 C 6.037 18.6 5.5 18.063 5.5 17.4 L 5.5 16.3 C 5.5 15.637 6.037 15.1 6.7 15.1 Z M 16.5 15.1 L 17.3 15.1 C 17.963 15.1 18.5 15.637 18.5 16.3 L 18.5 17.4 C 18.5 18.063 17.963 18.6 17.3 18.6 L 16.5 18.6 C 15.837 18.6 15.3 18.063 15.3 17.4 L 15.3 16.3 C 15.3 15.637 15.837 15.1 16.5 15.1 Z"),
        ),
        "parking" to listOf(
            Part(role = Role.STROKE, width = 3.0, evenOdd = false, bareOnly = false, d = "M 8 20 L 8 4.5 L 13.2 4.5 C 15.7 4.5 17.5 6.3 17.5 8.8 C 17.5 11.3 15.7 13.1 13.2 13.1 L 8 13.1"),
        ),
        "pharmacy" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 10.5 3.5 L 13.5 3.5 C 14.233 3.5 14.6 3.867 14.6 4.6 L 14.6 8.3 C 14.6 9.033 14.967 9.4 15.7 9.4 L 19.4 9.4 C 20.133 9.4 20.5 9.767 20.5 10.5 L 20.5 13.5 C 20.5 14.233 20.133 14.6 19.4 14.6 L 15.7 14.6 C 14.967 14.6 14.6 14.967 14.6 15.7 L 14.6 19.4 C 14.6 20.133 14.233 20.5 13.5 20.5 L 10.5 20.5 C 9.767 20.5 9.4 20.133 9.4 19.4 L 9.4 15.7 C 9.4 14.967 9.033 14.6 8.3 14.6 L 4.6 14.6 C 3.867 14.6 3.5 14.233 3.5 13.5 L 3.5 10.5 C 3.5 9.767 3.867 9.4 4.6 9.4 L 8.3 9.4 C 9.033 9.4 9.4 9.033 9.4 8.3 L 9.4 4.6 C 9.4 3.867 9.767 3.5 10.5 3.5 Z"),
        ),
        "plane" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12 2.5 C 13 2.5 13.6 3.6 13.6 5 L 13.6 9.6 L 21 14 L 21 16.2 L 13.6 13.8 L 13.6 18.2 L 16 20 L 16 21.5 L 12 20.4 L 8 21.5 L 8 20 L 10.4 18.2 L 10.4 13.8 L 3 16.2 L 3 14 L 10.4 9.6 L 10.4 5 C 10.4 3.6 11 2.5 12 2.5 Z"),
        ),
        "popcorn" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 5.2 8.6 C 5.2 7.054 6.454 5.8 8 5.8 C 9.546 5.8 10.8 7.054 10.8 8.6 C 10.8 10.146 9.546 11.4 8 11.4 C 6.454 11.4 5.2 10.146 5.2 8.6 Z M 8.9 6.9 C 8.9 5.792 9.491 4.769 10.45 4.215 C 11.409 3.662 12.591 3.662 13.55 4.215 C 14.509 4.769 15.1 5.792 15.1 6.9 C 15.1 8.008 14.509 9.031 13.55 9.585 C 12.591 10.138 11.409 10.138 10.45 9.585 C 9.491 9.031 8.9 8.008 8.9 6.9 Z M 13.2 8.6 C 13.2 7.054 14.454 5.8 16 5.8 C 17.546 5.8 18.8 7.054 18.8 8.6 C 18.8 10.146 17.546 11.4 16 11.4 C 14.454 11.4 13.2 10.146 13.2 8.6 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 4.8 10.6 L 19.2 10.6 L 17.4 21.4 L 6.6 21.4 Z M 9.2 12.4 L 10.5 12.4 L 10.8 19.8 L 9.6 19.8 Z M 13.5 12.4 L 14.8 12.4 L 14.4 19.8 L 13.2 19.8 Z"),
        ),
        "post" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 2.8 L 19.5 5.6 L 19.5 11.2 C 19.5 15.8 16.4 19.3 12 21.2 C 7.6 19.3 4.5 15.8 4.5 11.2 L 4.5 5.6 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12 7.5 L 13.029 10.184 L 15.899 10.333 L 13.664 12.141 L 14.41 14.917 L 12 13.35 L 9.59 14.917 L 10.336 12.141 L 8.101 10.333 L 10.971 10.184 Z"),
        ),
        "prison" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6 4 L 18 4 C 19.105 4 20 4.895 20 6 L 20 18 C 20 19.105 19.105 20 18 20 L 6 20 C 4.895 20 4 19.105 4 18 L 4 6 C 4 4.895 4.895 4 6 4 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 9.3 4.5 L 9.3 19.5 M 14.7 4.5 L 14.7 19.5"),
        ),
        "question" to listOf(
            Part(role = Role.STROKE, width = 2.6, evenOdd = false, bareOnly = false, d = "M 8.6 8.4 C 8.6 6.1 10.1 4.6 12.2 4.6 C 14.3 4.6 15.8 6 15.8 8 C 15.8 10.9 12.2 11.3 12.2 14.4"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 10.4 18.9 C 10.4 17.906 11.206 17.1 12.2 17.1 C 13.194 17.1 14 17.906 14 18.9 C 14 19.894 13.194 20.7 12.2 20.7 C 11.206 20.7 10.4 19.894 10.4 18.9 Z"),
        ),
        "rain" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 7.2 14 C 5 14 3.2 12.3 3.2 10.1 C 3.2 8.1 4.8 6.4 6.8 6.3 C 7.6 3.9 9.8 2.2 12.5 2.2 C 15.7 2.2 18.3 4.7 18.4 7.8 C 19.9 8.3 20.9 9.6 20.9 11.2 C 20.9 12.8 19.6 14 18 14 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 8.2 17 L 6.8 21 M 12.7 17 L 11.3 21 M 17.2 17 L 15.8 21"),
        ),
        "roadworks" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 10.3 3 L 13.7 3 L 14.75 8 L 9.25 8 Z M 8.6 11 L 15.4 11 L 17.6 19 L 6.4 19 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 4 20.6 L 20 20.6"),
        ),
        "shield" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12 2.5 L 20 5.5 L 20 11 C 20 16 16.6 19.8 12 21.5 C 7.4 19.8 4 16 4 11 L 4 5.5 Z"),
        ),
        "snow" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 7.2 14 C 5 14 3.2 12.3 3.2 10.1 C 3.2 8.1 4.8 6.4 6.8 6.3 C 7.6 3.9 9.8 2.2 12.5 2.2 C 15.7 2.2 18.3 4.7 18.4 7.8 C 19.9 8.3 20.9 9.6 20.9 11.2 C 20.9 12.8 19.6 14 18 14 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 6.4 18 C 6.4 17.5 6.667 17.038 7.1 16.788 C 7.533 16.537 8.067 16.537 8.5 16.788 C 8.933 17.038 9.2 17.5 9.2 18 C 9.2 18.5 8.933 18.962 8.5 19.212 C 8.067 19.463 7.533 19.463 7.1 19.212 C 6.667 18.962 6.4 18.5 6.4 18 Z M 10.8 20.6 C 10.8 19.827 11.427 19.2 12.2 19.2 C 12.973 19.2 13.6 19.827 13.6 20.6 C 13.6 21.373 12.973 22 12.2 22 C 11.427 22 10.8 21.373 10.8 20.6 Z M 15.2 18 C 15.2 17.5 15.467 17.038 15.9 16.788 C 16.333 16.537 16.867 16.537 17.3 16.788 C 17.733 17.038 18 17.5 18 18 C 18 18.5 17.733 18.962 17.3 19.212 C 16.867 19.463 16.333 19.463 15.9 19.212 C 15.467 18.962 15.2 18.5 15.2 18 Z"),
        ),
        "star" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12 2.8 L 14.527 9.321 L 21.511 9.71 L 16.09 14.129 L 17.878 20.89 L 12 17.1 L 6.122 20.89 L 7.91 14.129 L 2.489 9.71 L 9.473 9.321 Z"),
        ),
        "stop" to listOf(
            Part(role = Role.STROKE, width = 1.7, evenOdd = false, bareOnly = false, d = "M 6.7 9.7 C 6.7 8.9 6 8.4 5.05 8.4 C 4 8.4 3.3 9 3.3 9.8 C 3.3 11.7 6.85 11.3 6.85 13.4 C 6.85 14.3 6.1 14.9 5.05 14.9 C 3.9 14.9 3.2 14.3 3.2 13.5"),
            Part(role = Role.STROKE, width = 1.7, evenOdd = false, bareOnly = false, d = "M 8 8.4 L 11.6 8.4 M 9.8 8.4 L 9.8 14.9"),
            Part(role = Role.STROKE, width = 1.7, evenOdd = false, bareOnly = false, d = "M 14.6 8.4 L 14.6 8.4 C 15.077 8.4 15.535 8.59 15.873 8.927 C 16.21 9.265 16.4 9.723 16.4 10.2 L 16.4 13.1 C 16.4 13.577 16.21 14.035 15.873 14.373 C 15.535 14.71 15.077 14.9 14.6 14.9 L 14.6 14.9 C 14.123 14.9 13.665 14.71 13.327 14.373 C 12.99 14.035 12.8 13.577 12.8 13.1 L 12.8 10.2 C 12.8 9.723 12.99 9.265 13.327 8.927 C 13.665 8.59 14.123 8.4 14.6 8.4 Z"),
            Part(role = Role.STROKE, width = 1.7, evenOdd = false, bareOnly = false, d = "M 17.8 14.9 L 17.8 8.4 L 19.35 8.4 C 20.35 8.4 21 9.05 21 10.05 C 21 11.05 20.35 11.7 19.35 11.7 L 17.8 11.7"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = true, d = "M 7.03 0.8 L 16.97 0.8 L 23.2 7.03 L 23.2 16.97 L 16.97 23.2 L 7.03 23.2 L 0.8 16.97 L 0.8 7.03 Z"),
        ),
        "supermarket" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 2.5 4 L 5.2 4 L 7.8 15.5 L 18.3 15.5 L 20.5 7.5 L 6.2 7.5"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 7.55 19.7 C 7.55 18.734 8.334 17.95 9.3 17.95 C 10.266 17.95 11.05 18.734 11.05 19.7 C 11.05 20.666 10.266 21.45 9.3 21.45 C 8.334 21.45 7.55 20.666 7.55 19.7 Z M 15.05 19.7 C 15.05 18.734 15.834 17.95 16.8 17.95 C 17.766 17.95 18.55 18.734 18.55 19.7 C 18.55 20.666 17.766 21.45 16.8 21.45 C 15.834 21.45 15.05 20.666 15.05 19.7 Z"),
        ),
        "synagogue" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 2.5 L 20.23 16.75 L 3.77 16.75 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 21.5 L 3.77 7.25 L 20.23 7.25 Z"),
        ),
        "tent" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 12.488 4.373 L 21.012 19.627 C 21.337 20.209 21.167 20.5 20.5 20.5 L 3.5 20.5 C 2.833 20.5 2.663 20.209 2.988 19.627 L 11.512 4.373 C 11.837 3.791 12.163 3.791 12.488 4.373 Z M 12 11.5 L 15.2 20.5 L 8.8 20.5 Z"),
        ),
        "thunder" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 7.2 14 C 5 14 3.2 12.3 3.2 10.1 C 3.2 8.1 4.8 6.4 6.8 6.3 C 7.6 3.9 9.8 2.2 12.5 2.2 C 15.7 2.2 18.3 4.7 18.4 7.8 C 19.9 8.3 20.9 9.6 20.9 11.2 C 20.9 12.8 19.6 14 18 14 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12.724 13.555 L 9.107 18.205 C 8.902 18.468 8.967 18.6 9.3 18.6 L 11.4 18.6 C 11.733 18.6 11.854 18.76 11.763 19.081 L 10.837 22.319 C 10.746 22.64 10.803 22.669 11.008 22.406 L 15.092 17.194 C 15.297 16.931 15.233 16.8 14.9 16.8 L 12.8 16.8 C 12.467 16.8 12.368 16.648 12.503 16.343 L 13.717 13.611 C 13.839 13.337 13.75 13.2 13.45 13.2 L 13.45 13.2 C 13.15 13.2 12.908 13.318 12.724 13.555 Z"),
        ),
        "trafficLight" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 9.5 6.3 C 9.5 4.919 10.619 3.8 12 3.8 C 13.381 3.8 14.5 4.919 14.5 6.3 C 14.5 7.681 13.381 8.8 12 8.8 C 10.619 8.8 9.5 7.681 9.5 6.3 Z M 9.5 12 C 9.5 10.619 10.619 9.5 12 9.5 C 13.381 9.5 14.5 10.619 14.5 12 C 14.5 13.381 13.381 14.5 12 14.5 C 10.619 14.5 9.5 13.381 9.5 12 Z M 9.5 17.7 C 9.5 16.319 10.619 15.2 12 15.2 C 13.381 15.2 14.5 16.319 14.5 17.7 C 14.5 19.081 13.381 20.2 12 20.2 C 10.619 20.2 9.5 19.081 9.5 17.7 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = true, d = "M 12 1 L 12 1 C 14.982 1 17.4 3.418 17.4 6.4 L 17.4 17.6 C 17.4 20.582 14.982 23 12 23 L 12 23 C 9.018 23 6.6 20.582 6.6 17.6 L 6.6 6.4 C 6.6 3.418 9.018 1 12 1 Z"),
        ),
        "train" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 8.2 2.5 L 15.8 2.5 C 17.567 2.5 19 3.933 19 5.7 L 19 14.3 C 19 16.067 17.567 17.5 15.8 17.5 L 8.2 17.5 C 6.433 17.5 5 16.067 5 14.3 L 5 5.7 C 5 3.933 6.433 2.5 8.2 2.5 Z M 8.8 5 L 15.2 5 C 16.028 5 16.7 5.672 16.7 6.5 L 16.7 8.5 C 16.7 9.328 16.028 10 15.2 10 L 8.8 10 C 8.402 10 8.021 9.842 7.739 9.561 C 7.458 9.279 7.3 8.898 7.3 8.5 L 7.3 6.5 C 7.3 6.102 7.458 5.721 7.739 5.439 C 8.021 5.158 8.402 5 8.8 5 Z M 7.4 13.7 C 7.4 12.982 7.982 12.4 8.7 12.4 C 9.418 12.4 10 12.982 10 13.7 C 10 14.418 9.418 15 8.7 15 C 7.982 15 7.4 14.418 7.4 13.7 Z M 14 13.7 C 14 12.982 14.582 12.4 15.3 12.4 C 16.018 12.4 16.6 12.982 16.6 13.7 C 16.6 14.418 16.018 15 15.3 15 C 14.582 15 14 14.418 14 13.7 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 8.6 18.6 L 6.2 21.5 M 15.4 18.6 L 17.8 21.5"),
        ),
        "tree" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 5.2 9.6 C 5.2 5.844 8.244 2.8 12 2.8 C 15.756 2.8 18.8 5.844 18.8 9.6 C 18.8 13.356 15.756 16.4 12 16.4 C 8.244 16.4 5.2 13.356 5.2 9.6 Z"),
            Part(role = Role.STROKE, width = 2.4, evenOdd = false, bareOnly = false, d = "M 12 14.5 L 12 21.2"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 8.2 21.2 L 15.8 21.2"),
        ),
        "tripod" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 7 2.5 L 17 2.5 C 18.105 2.5 19 3.395 19 4.5 L 19 8 C 19 9.105 18.105 10 17 10 L 7 10 C 5.895 10 5 9.105 5 8 L 5 4.5 C 5 3.395 5.895 2.5 7 2.5 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 7.4 6.3 C 7.4 5.527 8.027 4.9 8.8 4.9 C 9.573 4.9 10.2 5.527 10.2 6.3 C 10.2 7.073 9.573 7.7 8.8 7.7 C 8.027 7.7 7.4 7.073 7.4 6.3 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 10 L 4.5 21.5 M 12 10 L 12 21.5 M 12 10 L 19.5 21.5"),
        ),
        "tyres" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 15.2 3.4 L 9 3.4 C 6.018 3.4 3.6 7.25 3.6 12 C 3.6 16.75 6.018 20.6 9 20.6 L 15.2 20.6"),
            Part(role = Role.STROKE, width = 1.8, evenOdd = false, bareOnly = false, d = "M 3.9 12 L 9.4 12 M 5.1 6.7 L 10.6 6.7 M 5.1 17.3 L 10.6 17.3"),
            Part(role = Role.STROKE, width = 2.8, evenOdd = false, bareOnly = false, d = "M 15.2 3.4 C 18.182 3.4 20.6 7.25 20.6 12 C 20.6 16.75 18.182 20.6 15.2 20.6 C 12.218 20.6 9.8 16.75 9.8 12 C 9.8 7.25 12.218 3.4 15.2 3.4 Z"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 15.2 9.4 C 15.807 9.4 16.369 9.896 16.672 10.7 C 16.976 11.504 16.976 12.496 16.672 13.3 C 16.369 14.104 15.807 14.6 15.2 14.6 C 14.593 14.6 14.031 14.104 13.728 13.3 C 13.424 12.496 13.424 11.504 13.728 10.7 C 14.031 9.896 14.593 9.4 15.2 9.4 Z"),
        ),
        "university" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 12.722 3.844 L 21.778 8.156 C 22.259 8.385 22.259 8.615 21.778 8.844 L 12.722 13.156 C 12.241 13.385 11.759 13.385 11.278 13.156 L 2.222 8.844 C 1.741 8.615 1.741 8.385 2.222 8.156 L 11.278 3.844 C 11.759 3.615 12.241 3.615 12.722 3.844 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 6 11 L 6 15.6 C 7.5 17.4 9.6 18.4 12 18.4 C 14.4 18.4 16.5 17.4 18 15.6 L 18 11"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 21 9 L 21 14.5"),
        ),
        "waypoint" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 7.4 12 C 7.4 9.459 9.459 7.4 12 7.4 C 14.541 7.4 16.6 9.459 16.6 12 C 16.6 14.541 14.541 16.6 12 16.6 C 9.459 16.6 7.4 14.541 7.4 12 Z"),
        ),
        "wc" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 2.8 7 L 5 17 L 7.6 9.5 L 10.2 17 L 12.4 7"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 21 8.7 C 20.2 7.6 19 7 17.6 7 C 15 7 13.4 9.2 13.4 12 C 13.4 14.8 15 17 17.6 17 C 19 17 20.2 16.4 21 15.3"),
        ),
        "wind" to listOf(
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3 9 L 14.5 9 C 16.2 9 17.5 7.7 17.5 6 C 17.5 4.3 16.2 3 14.5 3 C 13 3 11.9 4 11.6 5.3"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3 14 L 18.5 14 C 20.2 14 21.5 15.3 21.5 17 C 21.5 18.7 20.2 20 18.5 20 C 17 20 15.9 19 15.6 17.7"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 3 18.5 L 10 18.5"),
        ),
        "worship" to listOf(
            Part(role = Role.FILL, width = 0.0, evenOdd = true, bareOnly = false, d = "M 4.5 14.6 C 4.5 10.4 7.6 7.9 12 6.3 C 16.4 7.9 19.5 10.4 19.5 14.6 Z M 4.5 15.8 L 19.5 15.8 C 20.052 15.8 20.5 16.248 20.5 16.8 L 20.5 20.5 C 20.5 21.052 20.052 21.5 19.5 21.5 L 4.5 21.5 C 3.948 21.5 3.5 21.052 3.5 20.5 L 3.5 16.8 C 3.5 16.248 3.948 15.8 4.5 15.8 Z M 11.8 17.4 L 12.2 17.4 C 13.028 17.4 13.7 18.072 13.7 18.9 L 13.7 20 C 13.7 20.828 13.028 21.5 12.2 21.5 L 11.8 21.5 C 10.972 21.5 10.3 20.828 10.3 20 L 10.3 18.9 C 10.3 18.072 10.972 17.4 11.8 17.4 Z"),
            Part(role = Role.STROKE, width = 2.0, evenOdd = false, bareOnly = false, d = "M 12 6.3 L 12 4"),
            Part(role = Role.FILL, width = 0.0, evenOdd = false, bareOnly = false, d = "M 10.7 2.9 C 10.7 2.182 11.282 1.6 12 1.6 C 12.718 1.6 13.3 2.182 13.3 2.9 C 13.3 3.618 12.718 4.2 12 4.2 C 11.282 4.2 10.7 3.618 10.7 2.9 Z"),
        ),
    )

    val carriers: Map<String, Carrier> = mapOf(
        "capsule" to Carrier(width = 12.0, height = 24.0, glyphX = -6.0, glyphY = 0.0, glyphSize = 24.0, anchorBottom = false, d = "M 6 0 L 6 0 C 9.314 0 12 2.686 12 6 L 12 18 C 12 21.314 9.314 24 6 24 L 6 24 C 2.686 24 0 21.314 0 18 L 0 6 C 0 2.686 2.686 0 6 0 Z"),
        "diamond" to Carrier(width = 30.0, height = 30.0, glyphX = 8.0, glyphY = 8.0, glyphSize = 14.0, anchorBottom = false, d = "M 16.838 1.838 L 28.162 13.162 C 29.387 14.387 29.387 15.613 28.162 16.838 L 16.838 28.162 C 15.613 29.387 14.387 29.387 13.162 28.162 L 1.838 16.838 C 0.613 15.613 0.613 14.387 1.838 13.162 L 13.162 1.838 C 14.387 0.613 15.613 0.613 16.838 1.838 Z"),
        "disc" to Carrier(width = 24.0, height = 24.0, glyphX = 4.0, glyphY = 4.0, glyphSize = 16.0, anchorBottom = false, d = "M 0 12 C 0 5.373 5.373 0 12 0 C 18.627 0 24 5.373 24 12 C 24 18.627 18.627 24 12 24 C 5.373 24 0 18.627 0 12 Z"),
        "octagon" to Carrier(width = 24.0, height = 24.0, glyphX = 0.0, glyphY = 0.0, glyphSize = 24.0, anchorBottom = false, d = "M 8.63 0 L 15.37 0 C 16.437 0 17.347 0.377 18.101 1.131 L 22.869 5.899 C 23.623 6.653 24 7.563 24 8.63 L 24 15.37 C 24 16.437 23.623 17.347 22.869 18.101 L 18.101 22.869 C 17.347 23.623 16.437 24 15.37 24 L 8.63 24 C 7.563 24 6.653 23.623 5.899 22.869 L 1.131 18.101 C 0.377 17.347 0 16.437 0 15.37 L 0 8.63 C 0 7.563 0.377 6.653 1.131 5.899 L 5.899 1.131 C 6.653 0.377 7.563 0 8.63 0 Z"),
        "pin" to Carrier(width = 24.0, height = 31.0, glyphX = 4.0, glyphY = 4.0, glyphSize = 16.0, anchorBottom = true, d = "M 2.7 19.58 C -1.29 14.687 -0.806 7.54 3.806 3.23 C 8.418 -1.081 15.582 -1.081 20.194 3.23 C 24.806 7.54 25.29 14.687 21.3 19.58 L 12.95 29.84 C 12.317 30.68 11.683 30.68 11.05 29.84 Z"),
        "rsquare" to Carrier(width = 24.0, height = 24.0, glyphX = 4.0, glyphY = 4.0, glyphSize = 16.0, anchorBottom = false, d = "M 6 0 L 18 0 C 21.314 0 24 2.686 24 6 L 24 18 C 24 21.314 21.314 24 18 24 L 6 24 C 2.686 24 0 21.314 0 18 L 0 6 C 0 2.686 2.686 0 6 0 Z"),
        "triangle" to Carrier(width = 28.0, height = 25.5, glyphX = 7.5, glyphY = 10.5, glyphSize = 13.0, anchorBottom = false, d = "M 15.563 3.392 L 26.037 22.108 C 27.079 23.969 26.533 24.9 24.4 24.9 L 3.6 24.9 C 1.467 24.9 0.921 23.969 1.963 22.108 L 12.437 3.392 C 13.479 1.531 14.521 1.531 15.563 3.392 Z"),
    )

    data class Colours(
        val fill: Int,
        val ink: Int,
        /** Глиф без плашки, точка места и подпись места. */
        val bare: Int,
    )

    data class ThemeColours(val day: Colours, val night: Colours)

    /** Цветовые роли набора по теме (masters/palette.json). */
    val roles: Map<String, ThemeColours> = mapOf(
        "cam_dot" to ThemeColours(day = Colours(fill = 0xFF6B7480.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF4A5260.toInt()), night = Colours(fill = 0xFFAEB6C2.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFFAEB6C2.toInt())),
        "cam_calm" to ThemeColours(day = Colours(fill = 0xFF6B7480.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF4A5260.toInt()), night = Colours(fill = 0xFFAEB6C2.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFFAEB6C2.toInt())),
        "cam_calm_kind" to ThemeColours(day = Colours(fill = 0xFF6B7480.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF4A5260.toInt()), night = Colours(fill = 0xFF8A96A3.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFFAEB6C2.toInt())),
        "cam_path" to ThemeColours(day = Colours(fill = 0xFF3D4652.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF2E3440.toInt()), night = Colours(fill = 0xFFC3CAD4.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFFD5DAE1.toInt())),
        "cam_alert" to ThemeColours(day = Colours(fill = 0xFFD93025.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFFC62B21.toInt()), night = Colours(fill = 0xFFFF6B5F.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFFFF6B5F.toInt())),
        "tripod_live" to ThemeColours(day = Colours(fill = 0xFFFFB020.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFF8A5A00.toInt()), night = Colours(fill = 0xFFFFB020.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFFFFB020.toInt())),
        "tripod_hotspot" to ThemeColours(day = Colours(fill = 0xFF79828D.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFF556070.toInt()), night = Colours(fill = 0xFF8A96A3.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFFAEB6C2.toInt())),
        "tripod_ghost" to ThemeColours(day = Colours(fill = 0xFFFFF6E0.toInt(), ink = 0xFF8A5A00.toInt(), bare = 0xFF8A5A00.toInt()), night = Colours(fill = 0xFF2A2F37.toInt(), ink = 0xFFFFB020.toInt(), bare = 0xFFFFB020.toInt())),
        "road" to ThemeColours(day = Colours(fill = 0xFF3B4047.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF3B4047.toInt()), night = Colours(fill = 0xFFC3CAD4.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFFC3CAD4.toInt())),
        "road_event" to ThemeColours(day = Colours(fill = 0xFF9A5800.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF8A4F00.toInt()), night = Colours(fill = 0xFFD9822B.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFFF0A24F.toInt())),
        "route" to ThemeColours(day = Colours(fill = 0xFF0B62D0.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF0B5BC2.toInt()), night = Colours(fill = 0xFF5FA2FF.toInt(), ink = 0xFF14181D.toInt(), bare = 0xFF7AB0FF.toInt())),
        "auto" to ThemeColours(day = Colours(fill = 0xFF6B7480.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF4A5260.toInt()), night = Colours(fill = 0xFF6B7480.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFFAEB6C2.toInt())),
        "sign" to ThemeColours(day = Colours(fill = 0xFF2D6FD6.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF1F5FBF.toInt()), night = Colours(fill = 0xFF2D6FD6.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF7AA5F2.toInt())),
        "food" to ThemeColours(day = Colours(fill = 0xFFB4560A.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF9A4A08.toInt()), night = Colours(fill = 0xFFB8590B.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFFF0A24F.toInt())),
        "shop" to ThemeColours(day = Colours(fill = 0xFF7F56C8.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF7446C2.toInt()), night = Colours(fill = 0xFF875AD4.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFFB694F0.toInt())),
        "health" to ThemeColours(day = Colours(fill = 0xFF1F7F73.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF17695F.toInt()), night = Colours(fill = 0xFF1F7F73.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF6CC5B5.toInt())),
        "culture" to ThemeColours(day = Colours(fill = 0xFFA43F7C.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF8E3568.toInt()), night = Colours(fill = 0xFFB04C86.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFFE79BC8.toInt())),
        "other" to ThemeColours(day = Colours(fill = 0xFF5E6773.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFF4A5260.toInt()), night = Colours(fill = 0xFF6B7480.toInt(), ink = 0xFFFFFFFF.toInt(), bare = 0xFFAEB6C2.toInt())),
    )

    data class Icon(
        val carrier: String,
        val glyph: String,
        val role: String,
        /** Доля номинального размера. */
        val factor: Double,
    )

    /** Значки, что приложение рисует из набора (masters/icons.json). */
    val icons: Map<String, Icon> = mapOf(
        "traffic-light" to Icon(carrier = "capsule", glyph = "trafficLight", role = "road", factor = 1.0),
        "stop" to Icon(carrier = "octagon", glyph = "stop", role = "road", factor = 1.0),
        "roadworks" to Icon(carrier = "triangle", glyph = "roadworks", role = "road_event", factor = 1.0),
        "closure" to Icon(carrier = "disc", glyph = "closure", role = "road_event", factor = 1.0),
        "fuel" to Icon(carrier = "rsquare", glyph = "fuel", role = "auto", factor = 1.0),
        "cng" to Icon(carrier = "rsquare", glyph = "cng", role = "auto", factor = 1.0),
        "lpg" to Icon(carrier = "rsquare", glyph = "lpg", role = "auto", factor = 1.0),
        "charging" to Icon(carrier = "rsquare", glyph = "charging", role = "auto", factor = 1.0),
        "car-wash" to Icon(carrier = "rsquare", glyph = "carWash", role = "auto", factor = 1.0),
        "car-repair" to Icon(carrier = "rsquare", glyph = "carRepair", role = "auto", factor = 1.0),
        "tyres" to Icon(carrier = "rsquare", glyph = "tyres", role = "auto", factor = 1.0),
        "parking" to Icon(carrier = "rsquare", glyph = "parking", role = "sign", factor = 1.0),
        "metro" to Icon(carrier = "rsquare", glyph = "metro", role = "sign", factor = 1.0),
        "bus-stop" to Icon(carrier = "rsquare", glyph = "busStop", role = "sign", factor = 1.0),
        "food" to Icon(carrier = "rsquare", glyph = "food", role = "food", factor = 1.0),
        "bazaar" to Icon(carrier = "rsquare", glyph = "bazaar", role = "food", factor = 1.0),
        "supermarket" to Icon(carrier = "rsquare", glyph = "supermarket", role = "shop", factor = 1.0),
        "mall" to Icon(carrier = "rsquare", glyph = "mall", role = "shop", factor = 1.0),
        "atm" to Icon(carrier = "rsquare", glyph = "atm", role = "shop", factor = 1.0),
        "hotel" to Icon(carrier = "rsquare", glyph = "hotel", role = "shop", factor = 1.0),
        "university" to Icon(carrier = "rsquare", glyph = "university", role = "culture", factor = 1.0),
        "pharmacy" to Icon(carrier = "rsquare", glyph = "pharmacy", role = "health", factor = 1.0),
        "hospital" to Icon(carrier = "rsquare", glyph = "hospital", role = "health", factor = 1.0),
        "cafe" to Icon(carrier = "rsquare", glyph = "cafe", role = "food", factor = 1.0),
        "bank" to Icon(carrier = "rsquare", glyph = "bank", role = "shop", factor = 1.0),
        "school" to Icon(carrier = "rsquare", glyph = "book", role = "culture", factor = 1.0),
        "worship" to Icon(carrier = "rsquare", glyph = "worship", role = "culture", factor = 1.0),
        "church" to Icon(carrier = "rsquare", glyph = "church", role = "culture", factor = 1.0),
        "synagogue" to Icon(carrier = "rsquare", glyph = "synagogue", role = "culture", factor = 1.0),
        "faith" to Icon(carrier = "rsquare", glyph = "faith", role = "culture", factor = 1.0),
        "attraction" to Icon(carrier = "rsquare", glyph = "star", role = "culture", factor = 1.0),
        "cinema" to Icon(carrier = "rsquare", glyph = "popcorn", role = "culture", factor = 1.0),
        "park" to Icon(carrier = "rsquare", glyph = "tree", role = "culture", factor = 1.0),
        "sport" to Icon(carrier = "rsquare", glyph = "ball", role = "culture", factor = 1.0),
        "railway" to Icon(carrier = "rsquare", glyph = "train", role = "sign", factor = 1.0),
        "airport" to Icon(carrier = "rsquare", glyph = "plane", role = "sign", factor = 1.0),
        "bicycle" to Icon(carrier = "rsquare", glyph = "bicycle", role = "sign", factor = 1.0),
        "campsite" to Icon(carrier = "rsquare", glyph = "tent", role = "culture", factor = 1.0),
        "cemetery" to Icon(carrier = "rsquare", glyph = "cemetery", role = "other", factor = 1.0),
        "drinking-water" to Icon(carrier = "rsquare", glyph = "drop", role = "sign", factor = 1.0),
        "entrance" to Icon(carrier = "rsquare", glyph = "entrance", role = "other", factor = 1.0),
        "harbor" to Icon(carrier = "rsquare", glyph = "anchor", role = "sign", factor = 1.0),
        "fire-station" to Icon(carrier = "rsquare", glyph = "fire", role = "other", factor = 1.0),
        "information" to Icon(carrier = "rsquare", glyph = "info", role = "sign", factor = 1.0),
        "music" to Icon(carrier = "rsquare", glyph = "note", role = "shop", factor = 1.0),
        "toilets" to Icon(carrier = "rsquare", glyph = "wc", role = "sign", factor = 1.0),
        "prison" to Icon(carrier = "rsquare", glyph = "prison", role = "other", factor = 1.0),
        "car" to Icon(carrier = "rsquare", glyph = "car", role = "auto", factor = 1.0),
        "post" to Icon(carrier = "rsquare", glyph = "envelope", role = "other", factor = 1.0),
        "police" to Icon(carrier = "rsquare", glyph = "shield", role = "sign", factor = 1.0),
        "government" to Icon(carrier = "rsquare", glyph = "bank", role = "other", factor = 1.0),
        "route-flag" to Icon(carrier = "pin", glyph = "flag", role = "route", factor = 1.0),
        "route-waypoint" to Icon(carrier = "disc", glyph = "waypoint", role = "route", factor = 0.72),
        "route-parked" to Icon(carrier = "disc", glyph = "parkedCar", role = "route", factor = 1.0),
    )

    /** Стиль Б: кант и мягкая тень под формой (dp). */
    object Plate {
        const val RIM_WIDTH_DAY = 1.5
        const val RIM_WIDTH_NIGHT = 1.25
        const val RIM_ALPHA_DAY = 1.0
        const val RIM_ALPHA_NIGHT = 0.42
        const val SHADOW_OFFSET_DAY = 1.0
        const val SHADOW_OFFSET_NIGHT = 1.0
        const val SHADOW_BLUR_DAY = 2.5
        const val SHADOW_BLUR_NIGHT = 2.5
        const val SHADOW_ALPHA_DAY = 0.28
        const val SHADOW_ALPHA_NIGHT = 0.55
        /** Поле под тень вокруг формы. */
        const val PAD = 3.5
        const val MIN_LINE = 1.3
    }

    /** Путь из строки d (M/L/C/Z) в прямоугольнике rect при сетке grid. */
    fun path(d: String, rect: RectF, grid: Double = 24.0): Path {
        val path = Path()
        val k = rect.width() / grid.toFloat()
        val nums = ArrayList<Float>(6)
        var cmd = ' '
        fun x(i: Int) = rect.left + nums[i] * k
        fun y(i: Int) = rect.top + nums[i + 1] * k
        fun flush() {
            when (cmd) {
                'M' -> path.moveTo(x(0), y(0))
                'L' -> path.lineTo(x(0), y(0))
                'C' -> path.cubicTo(x(0), y(0), x(2), y(2), x(4), y(4))
                'Z' -> path.close()
            }
            nums.clear()
        }
        for (token in d.split(' ')) {
            if (token.length == 1 && token[0] in "MLCZ") {
                if (cmd != ' ') flush()
                cmd = token[0]
            } else {
                token.toFloatOrNull()?.let { nums.add(it) }
            }
        }
        if (cmd != ' ') flush()
        return path
    }
}
