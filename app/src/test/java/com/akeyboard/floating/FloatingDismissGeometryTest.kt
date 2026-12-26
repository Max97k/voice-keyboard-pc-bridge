// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.floating

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingDismissGeometryTest {

    @Test
    fun `portrait placement centers target above bottom gesture inset`() {
        val placement = computeDismissTargetPlacement(
            screenWidth = 1080,
            screenHeight = 2400,
            insetLeft = 0,
            insetTop = 120,
            insetRight = 0,
            insetBottom = 64,
            targetSizePx = 228,
            bottomMarginPx = 72
        )

        assertEquals(426, placement.x)
        assertEquals(2036, placement.y)
        assertEquals(540f, placement.centerX, 0.01f)
        assertEquals(2150f, placement.centerY, 0.01f)
    }

    @Test
    fun `landscape placement respects asymmetric cutout and nav insets`() {
        val placement = computeDismissTargetPlacement(
            screenWidth = 2400,
            screenHeight = 1080,
            insetLeft = 100,
            insetTop = 0,
            insetRight = 60,
            insetBottom = 48,
            targetSizePx = 228,
            bottomMarginPx = 72
        )

        // Usable width = 2240, offset = (2240 - 228) / 2 = 1006, x = 100 + 1006 = 1106.
        assertEquals(1106, placement.x)
        assertEquals(732, placement.y)
        assertEquals(1220f, placement.centerX, 0.01f)
        assertEquals(846f, placement.centerY, 0.01f)
    }

    @Test
    fun `tiny screen height clamps dismiss target to top inset`() {
        val placement = computeDismissTargetPlacement(
            screenWidth = 600,
            screenHeight = 300,
            insetLeft = 0,
            insetTop = 80,
            insetRight = 0,
            insetBottom = 60,
            targetSizePx = 228,
            bottomMarginPx = 72
        )

        assertEquals(80, placement.y)
    }

    @Test
    fun `bubble inside hit radius arms and hysteresis prevents edge flicker`() {
        val bubbleSize = 192
        val targetCenterX = 540f
        val targetCenterY = 2150f
        val hitRadius = 200f

        // Direct center alignment -> armed.
        assertTrue(
            isBubbleInDismissTarget(
                bubbleX = 444,
                bubbleY = 2054,
                bubbleWidth = bubbleSize,
                bubbleHeight = bubbleSize,
                targetCenterX = targetCenterX,
                targetCenterY = targetCenterY,
                hitRadiusPx = hitRadius,
                currentlyArmed = false
            )
        )

        // Exact enter radius boundary (dx = 200) -> armed.
        assertTrue(
            isBubbleInDismissTarget(
                bubbleX = 644,
                bubbleY = 2054,
                bubbleWidth = bubbleSize,
                bubbleHeight = bubbleSize,
                targetCenterX = targetCenterX,
                targetCenterY = targetCenterY,
                hitRadiusPx = hitRadius,
                currentlyArmed = false
            )
        )

        // Side-edge miss (dx = 215 > 200) -> disarmed when entering.
        assertFalse(
            isBubbleInDismissTarget(
                bubbleX = 659,
                bubbleY = 2054,
                bubbleWidth = bubbleSize,
                bubbleHeight = bubbleSize,
                targetCenterX = targetCenterX,
                targetCenterY = targetCenterY,
                hitRadiusPx = hitRadius,
                currentlyArmed = false
            )
        )

        // Same 215px offset stays armed when already armed (exit radius = 200 * 1.15 = 230).
        assertTrue(
            isBubbleInDismissTarget(
                bubbleX = 659,
                bubbleY = 2054,
                bubbleWidth = bubbleSize,
                bubbleHeight = bubbleSize,
                targetCenterX = targetCenterX,
                targetCenterY = targetCenterY,
                hitRadiusPx = hitRadius,
                currentlyArmed = true
            )
        )

        // Far outside hysteresis (dx = 235 > 230) -> disarmed.
        assertFalse(
            isBubbleInDismissTarget(
                bubbleX = 679,
                bubbleY = 2054,
                bubbleWidth = bubbleSize,
                bubbleHeight = bubbleSize,
                targetCenterX = targetCenterX,
                targetCenterY = targetCenterY,
                hitRadiusPx = hitRadius,
                currentlyArmed = true
            )
        )
    }

    @Test
    fun `computeSavedBubblePosition maps side and clamped fraction`() {
        val bounds = android.graphics.Rect()
        bounds.left = 0
        bounds.top = 100
        bounds.right = 1000
        bounds.bottom = 2100

        val (rightSide, midY) = computeSavedBubblePosition(900, 1100, bounds)
        assertTrue(rightSide)
        assertEquals(0.5f, midY, 0.001f)

        val (leftSide, clampedTop) = computeSavedBubblePosition(100, 0, bounds)
        assertFalse(leftSide)
        assertEquals(0f, clampedTop, 0.001f)

        val (_, clampedBottom) = computeSavedBubblePosition(100, 3000, bounds)
        assertEquals(1f, clampedBottom, 0.001f)
    }
}
