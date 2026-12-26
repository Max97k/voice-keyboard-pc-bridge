// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.floating

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private const val DISMISS_EXIT_HYSTERESIS = 1.15f

internal data class DismissTargetPlacement(
    val x: Int,
    val y: Int,
    val centerX: Float,
    val centerY: Float
)

internal fun computeDismissTargetPlacement(
    screenWidth: Int,
    screenHeight: Int,
    insetLeft: Int,
    insetTop: Int,
    insetRight: Int,
    insetBottom: Int,
    targetSizePx: Int,
    bottomMarginPx: Int
): DismissTargetPlacement {
    val usableWidth = (screenWidth - insetLeft - insetRight).coerceAtLeast(targetSizePx)
    val x = insetLeft + ((usableWidth - targetSizePx) / 2f).roundToInt()
    val y = (screenHeight - insetBottom - bottomMarginPx - targetSizePx).coerceAtLeast(insetTop)
    return DismissTargetPlacement(
        x = x,
        y = y,
        centerX = x + targetSizePx / 2f,
        centerY = y + targetSizePx / 2f
    )
}

internal fun isBubbleInDismissTarget(
    bubbleX: Int,
    bubbleY: Int,
    bubbleWidth: Int,
    bubbleHeight: Int,
    targetCenterX: Float,
    targetCenterY: Float,
    hitRadiusPx: Float,
    currentlyArmed: Boolean
): Boolean {
    val bubbleCenterX = bubbleX + bubbleWidth / 2f
    val bubbleCenterY = bubbleY + bubbleHeight / 2f
    val threshold = if (currentlyArmed) hitRadiusPx * DISMISS_EXIT_HYSTERESIS else hitRadiusPx
    return hypot((bubbleCenterX - targetCenterX).toDouble(), (bubbleCenterY - targetCenterY).toDouble()) <= threshold
}

internal fun computeSavedBubblePosition(
    x: Int,
    y: Int,
    bounds: Rect
): Pair<Boolean, Float> {
    val midX = (bounds.left + bounds.right) / 2
    val onRight = x > midX
    val span = (bounds.bottom - bounds.top).coerceAtLeast(1)
    val yFraction = ((y - bounds.top).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    return onRight to yFraction
}

class FloatingOverlayWindow(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val savedStateRegistryOwner: SavedStateRegistryOwner,
    private val bubbleContent: @Composable () -> Unit,
    private val panelContent: @Composable () -> Unit,
    private val dismissContent: @Composable (StateFlow<Boolean>) -> Unit,
    private val onBubbleClick: () -> Unit,
    private val onBubbleDismiss: () -> Unit,
    private val onOutsideTouch: () -> Unit,
    private val initialBubbleOnRight: Boolean = true,
    private val initialBubbleYFraction: Float = 0.35f,
    private val onBubblePositionSaved: (onRight: Boolean, yFraction: Float) -> Unit = { _, _ -> },
    private val onAttachFailed: () -> Unit = {}
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = context.resources.displayMetrics.density

    private var activeContainer: FrameLayout? = null
    private var activeComposeView: ComposeView? = null
    private var activeMode: Mode? = null
    private var lastKeepScreenOn = false

    private var dismissContainer: FrameLayout? = null
    private var dismissComposeView: ComposeView? = null
    private var dismissParams: WindowManager.LayoutParams? = null
    private var dismissPlacement: DismissTargetPlacement? = null
    private val dismissArmedFlow = MutableStateFlow(false)

    private var bubbleParams = createBubbleParams()
    private var bubblePositioned = false
    private var panelParams = createPanelParams()

    private enum class Mode {
        BUBBLE,
        PANEL
    }

    fun render(state: FloatingUiState) {
        val targetMode = if (state.isExpanded) Mode.PANEL else Mode.BUBBLE
        if (activeMode != targetMode) {
            detachActive()
            if (targetMode == Mode.PANEL) {
                attachPanel(state.keepScreenOn)
            } else {
                attachBubble()
            }
        } else if (targetMode == Mode.PANEL && lastKeepScreenOn != state.keepScreenOn) {
            updatePanelKeepScreenOn(state.keepScreenOn)
        }
    }

    fun onConfigurationChanged() {
        val container = activeContainer
        if (container != null) {
            if (activeMode == Mode.BUBBLE) {
                clampBubblePosition(container.width, container.height)
                safeUpdateViewLayout(container, bubbleParams)
            } else if (activeMode == Mode.PANEL) {
                safeUpdateViewLayout(container, panelParams)
            }
        }
        val dismissView = dismissContainer
        val params = dismissParams
        if (dismissView != null && params != null) {
            val placement = currentDismissPlacement()
            dismissPlacement = placement
            params.x = placement.x
            params.y = placement.y
            safeUpdateViewLayout(dismissView, params)
        }
    }

    fun destroy() {
        detachActive()
    }

    private fun attachBubble() {
        val container = BubbleTouchContainer(context).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(savedStateRegistryOwner)
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width > 0 && v.height > 0) {
                    v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
                    if (!bubblePositioned) {
                        bubblePositioned = true
                        val bounds = safeBubbleBounds(v.width, v.height)
                        bubbleParams.x = if (initialBubbleOnRight) bounds.right else bounds.left
                        bubbleParams.y = bounds.top + (
                            (bounds.bottom - bounds.top) * initialBubbleYFraction.coerceIn(0f, 1f)
                            ).roundToInt()
                        safeUpdateViewLayout(v, bubbleParams)
                    } else {
                        val beforeX = bubbleParams.x
                        val beforeY = bubbleParams.y
                        clampBubblePosition(v.width, v.height)
                        if (bubbleParams.x != beforeX || bubbleParams.y != beforeY) {
                            safeUpdateViewLayout(v, bubbleParams)
                        }
                    }
                }
            }
        }
        val composeView = createManagedComposeView(bubbleContent)
        container.addView(
            composeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        if (!bubblePositioned) {
            val approxPx = (BUBBLE_ESTIMATED_DP * density).roundToInt()
            val bounds = safeBubbleBounds(approxPx, approxPx)
            bubbleParams.x = if (initialBubbleOnRight) bounds.right else bounds.left
            bubbleParams.y = bounds.top + (
                (bounds.bottom - bounds.top) * initialBubbleYFraction.coerceIn(0f, 1f)
                ).roundToInt()
        } else {
            val approxPx = (BUBBLE_ESTIMATED_DP * density).roundToInt()
            clampBubblePosition(approxPx, approxPx)
        }

        if (safeAddView(container, bubbleParams)) {
            activeContainer = container
            activeComposeView = composeView
            activeMode = Mode.BUBBLE
            lastKeepScreenOn = false
        } else {
            composeView.disposeComposition()
            onAttachFailed()
        }
    }

    private fun attachPanel(keepScreenOn: Boolean) {
        panelParams = createPanelParams().apply {
            if (keepScreenOn) {
                flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            }
        }
        val container = PanelOutsideContainer(context).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(savedStateRegistryOwner)
        }
        val composeView = createManagedComposeView(panelContent)
        container.addView(
            composeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        if (safeAddView(container, panelParams)) {
            activeContainer = container
            activeComposeView = composeView
            activeMode = Mode.PANEL
            lastKeepScreenOn = keepScreenOn
        } else {
            composeView.disposeComposition()
            onAttachFailed()
        }
    }

    private fun updatePanelKeepScreenOn(keepScreenOn: Boolean) {
        val container = activeContainer ?: return
        lastKeepScreenOn = keepScreenOn
        panelParams.flags = if (keepScreenOn) {
            panelParams.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            panelParams.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        safeUpdateViewLayout(container, panelParams)
    }

    private fun detachActive() {
        detachDismissTarget()
        val container = activeContainer
        val composeView = activeComposeView
        activeContainer = null
        activeComposeView = null
        activeMode = null
        lastKeepScreenOn = false
        if (container != null) {
            safeRemoveView(container)
        }
        composeView?.disposeComposition()
    }

    private fun currentDismissPlacement(): DismissTargetPlacement {
        val targetSizePx = (DISMISS_CONTAINER_DP * density).roundToInt()
        val bottomMarginPx = (DISMISS_BOTTOM_MARGIN_DP * density).roundToInt()
        val wm = windowManager ?: return DismissTargetPlacement(0, 0, targetSizePx / 2f, targetSizePx / 2f)
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        return computeDismissTargetPlacement(
            screenWidth = metrics.bounds.width(),
            screenHeight = metrics.bounds.height(),
            insetLeft = insets.left,
            insetTop = insets.top,
            insetRight = insets.right,
            insetBottom = insets.bottom,
            targetSizePx = targetSizePx,
            bottomMarginPx = bottomMarginPx
        )
    }

    private fun attachDismissTarget() {
        if (dismissContainer != null) return
        val targetSizePx = (DISMISS_CONTAINER_DP * density).roundToInt()
        val placement = currentDismissPlacement()
        val params = WindowManager.LayoutParams(
            targetSizePx,
            targetSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            fitInsetsTypes = 0
            x = placement.x
            y = placement.y
        }
        val container = FrameLayout(context).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(savedStateRegistryOwner)
        }
        dismissArmedFlow.value = false
        val composeView = createManagedComposeView { dismissContent(dismissArmedFlow) }
        container.addView(
            composeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        if (safeAddView(container, params)) {
            dismissContainer = container
            dismissComposeView = composeView
            dismissParams = params
            dismissPlacement = placement
        } else {
            composeView.disposeComposition()
        }
    }

    private fun detachDismissTarget() {
        dismissArmedFlow.value = false
        val container = dismissContainer
        val composeView = dismissComposeView
        dismissContainer = null
        dismissComposeView = null
        dismissParams = null
        dismissPlacement = null
        if (container != null) {
            safeRemoveView(container)
        }
        composeView?.disposeComposition()
    }

    private fun createManagedComposeView(content: @Composable () -> Unit): ComposeView {
        return ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(savedStateRegistryOwner)
            setContent(content)
        }
    }

    private fun createBubbleParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            fitInsetsTypes = 0
        }
    }

    private fun createPanelParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            fitInsetsTypes = 0
        }
    }

    private fun safeBubbleBounds(viewWidth: Int, viewHeight: Int): Rect {
        val wm = windowManager ?: return Rect(0, 0, 0, 0)
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        val marginPx = (EDGE_MARGIN_DP * density).roundToInt()
        val width = viewWidth.coerceAtLeast(1)
        val height = viewHeight.coerceAtLeast(1)
        val minX = insets.left + marginPx
        val maxX = (metrics.bounds.width() - insets.right - width - marginPx).coerceAtLeast(minX)
        val minY = insets.top + marginPx
        val maxY = (metrics.bounds.height() - insets.bottom - height - marginPx).coerceAtLeast(minY)
        return Rect(minX, minY, maxX, maxY)
    }

    private fun clampBubblePosition(viewWidth: Int, viewHeight: Int) {
        val bounds = safeBubbleBounds(viewWidth, viewHeight)
        bubbleParams.x = bubbleParams.x.coerceIn(bounds.left, bounds.right)
        bubbleParams.y = bubbleParams.y.coerceIn(bounds.top, bounds.bottom)
    }

    private fun snapBubbleToEdge(viewWidth: Int, viewHeight: Int) {
        val bounds = safeBubbleBounds(viewWidth, viewHeight)
        val midX = (bounds.left + bounds.right) / 2
        bubbleParams.x = if (bubbleParams.x <= midX) bounds.left else bounds.right
        bubbleParams.y = bubbleParams.y.coerceIn(bounds.top, bounds.bottom)
    }

    private fun safeAddView(view: View, params: WindowManager.LayoutParams): Boolean {
        val wm = windowManager ?: return false
        return try {
            wm.addView(view, params)
            true
        } catch (_: WindowManager.BadTokenException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun safeUpdateViewLayout(view: View, params: WindowManager.LayoutParams) {
        val wm = windowManager ?: return
        if (!view.isAttachedToWindow) return
        try {
            wm.updateViewLayout(view, params)
        } catch (_: WindowManager.BadTokenException) {
            // Overlay permission may have been revoked asynchronously.
        } catch (_: IllegalArgumentException) {
            // View was detached concurrently.
        }
    }

    private fun safeRemoveView(view: View) {
        val wm = windowManager ?: return
        try {
            wm.removeViewImmediate(view)
        } catch (_: IllegalArgumentException) {
            // Already removed or never attached.
        }
    }

    private inner class BubbleTouchContainer(context: Context) : FrameLayout(context) {
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = bubbleParams.x
                    startY = bubbleParams.y
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) >= touchSlop) {
                        dragging = true
                        attachDismissTarget()
                    }
                    if (dragging) {
                        bubbleParams.x = startX + dx.roundToInt()
                        bubbleParams.y = startY + dy.roundToInt()
                        clampBubblePosition(width, height)
                        safeUpdateViewLayout(this, bubbleParams)
                        val placement = dismissPlacement
                        if (placement != null) {
                            val bubbleW = if (width > 0) width else (BUBBLE_ESTIMATED_DP * density).roundToInt()
                            val bubbleH = if (height > 0) height else (BUBBLE_ESTIMATED_DP * density).roundToInt()
                            val wasArmed = dismissArmedFlow.value
                            val armed = isBubbleInDismissTarget(
                                bubbleX = bubbleParams.x,
                                bubbleY = bubbleParams.y,
                                bubbleWidth = bubbleW,
                                bubbleHeight = bubbleH,
                                targetCenterX = placement.centerX,
                                targetCenterY = placement.centerY,
                                hitRadiusPx = DISMISS_HIT_RADIUS_DP * density,
                                currentlyArmed = wasArmed
                            )
                            if (armed != wasArmed) {
                                dismissArmedFlow.value = armed
                                if (armed) {
                                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            }
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        val shouldDismiss = dismissArmedFlow.value
                        dragging = false
                        detachDismissTarget()
                        if (shouldDismiss) {
                            ContextCompat.getMainExecutor(context).execute { onBubbleDismiss() }
                        } else {
                            snapBubbleToEdge(width, height)
                            safeUpdateViewLayout(this, bubbleParams)
                            val bounds = safeBubbleBounds(width, height)
                            val (onRight, yFraction) = computeSavedBubblePosition(
                                bubbleParams.x,
                                bubbleParams.y,
                                bounds
                            )
                            onBubblePositionSaved(onRight, yFraction)
                        }
                    } else {
                        performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        detachDismissTarget()
                        snapBubbleToEdge(width, height)
                        safeUpdateViewLayout(this, bubbleParams)
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            onBubbleClick()
            return true
        }
    }

    private inner class PanelOutsideContainer(context: Context) : FrameLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                onOutsideTouch()
                return true
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    companion object {
        private const val EDGE_MARGIN_DP = 8
        private const val BUBBLE_ESTIMATED_DP = 64
        private const val DISMISS_CONTAINER_DP = 76
        private const val DISMISS_BOTTOM_MARGIN_DP = 24
        private const val DISMISS_HIT_RADIUS_DP = 68f
    }
}
