package com.runsight.console.domain

import kotlin.math.sqrt

/** Rear projection in outward coordinates. Mirror at draw time. Positive depth faces the viewer. */
class RearArm {
    var depth = 0f
        private set
    var blade = 0f
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    var dx = 0f
        private set
    var dy = 0f
        private set
    var foreX = 0f
        private set
    var foreY = 0f
        private set

    fun solve(extension: Float, hand: Float, turn: Float) {
        depth = extension.coerceIn(-1f, 1f)
        // The shoulder girdle follows the trunk. Retraction draws the blade toward the spine.
        blade = (.62f * turn + .38f * depth).coerceIn(-1f, 1f)
        x = 31f - 2.6f * blade
        y = -19f - 2.4f * blade
        dx = 9f + 6f * depth + 2f * blade
        // Orthographic projection of the same 54-unit upper arm used in the side view.
        val z = 10f + 33f * depth
        dy = sqrt(54f * 54f - dx * dx - z * z)
        val swing = hand.coerceIn(-1f, 1f)
        foreX = -27f + 5f * swing
        foreY = -10f + 25f * swing + 6f * depth
    }
}
