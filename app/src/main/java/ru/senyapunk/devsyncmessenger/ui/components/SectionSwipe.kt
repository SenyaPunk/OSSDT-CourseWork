// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class MainSection {
    CHATS,
    CONVERSATION,
    SEARCH,
    THREADS,
    INTEGRATIONS,
    CHANNELS;

    // The Channels overview and the full Chats list occupy the same place in navigation.
    val swipeStop: MainSection
        get() = if (this == CHANNELS) CHATS else this
}

@Composable
internal fun rememberSectionMotion(section: MainSection?, channelId: String?): SectionMotion {
    val scope = rememberCoroutineScope()
    val motion = remember(scope) { SectionMotion(scope, section, channelId) }
    SideEffect { motion.show(section, channelId) }
    return motion
}

internal class SectionMotion(
    private val scope: CoroutineScope,
    initial: MainSection?,
    initialChannel: String?,
) {
    private var section = initial
    private var channelId = initialChannel
    private var animation: Job? = null
    private var dragging = false
    private var dragStart = 0f
    private var shift by mutableFloatStateOf(0f)
    private val enabled: Boolean
        get() = scope.coroutineContext[MotionDurationScale]?.scaleFactor != 0f

    fun Modifier.withSectionMotion(): Modifier = graphicsLayer { translationX = shift * size.width }

    fun show(next: MainSection?, nextChannel: String?) {
        val previous = section
        if (next == previous && nextChannel == channelId) return
        section = next
        channelId = nextChannel
        dragging = false
        animation?.cancel()
        if (!enabled || previous == null || next == null) {
            shift = 0f
            return
        }
        // Keep the incoming shift small so content is readable immediately after release.
        val direction = next.swipeStop.ordinal.compareTo(previous.swipeStop.ordinal)
        shift =
            when {
                direction != 0 -> direction * .075f
                next == previous -> .075f
                else -> 0f
            }
        if (shift == 0f) return
        settle(tween(145, easing = LinearOutSlowInEasing))
    }

    fun beginDrag() {
        animation?.cancel()
        dragStart = shift
        dragging = true
    }

    fun drag(fraction: Float) {
        if (!enabled) return
        shift = (dragStart + .5f * fraction / (1f + abs(fraction))).coerceIn(-.17f, .17f)
    }

    fun finish(destination: MainSection?, navigate: (MainSection) -> Unit) {
        if (!dragging) return
        dragging = false
        if (!enabled) {
            shift = 0f
        } else {
            // Returns an incomplete or rejected swipe. A new route replaces this animation.
            settle(
                spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                )
            )
        }
        destination?.let(navigate)
    }

    private fun settle(spec: FiniteAnimationSpec<Float>) {
        val startShift = shift
        animation =
            scope.launch {
                animate(startShift, 0f, animationSpec = spec) { value, _ -> shift = value }
            }
    }
}

@Composable
internal fun Modifier.swipeSections(
    section: MainSection?,
    hasChat: Boolean,
    hasThreads: Boolean,
    motion: SectionMotion,
    navigate: (MainSection) -> Unit,
): Modifier {
    val enabledSection by rememberUpdatedState(section)
    val onNavigate by rememberUpdatedState(navigate)
    if (section == null) return with(motion) { withSectionMotion() }
    val gestures =
        pointerInput(section, hasChat, hasThreads, motion) {
            val stops =
                MainSection.entries.filter {
                    it != MainSection.CHANNELS &&
                        (it != MainSection.CONVERSATION || hasChat || section == it) &&
                        (it != MainSection.THREADS || hasThreads || section == it)
                }
            val currentIndex = stops.indexOf(section.swipeStop)
            val edge = 24.dp.toPx()
            val finishDistance = 72.dp.toPx()
            awaitEachGesture {
                val start = awaitFirstDown(requireUnconsumed = false)
                if (start.position.x < edge || start.position.x > size.width - edge) {
                    return@awaitEachGesture
                }
                var destination: MainSection? = null
                var direction = 0
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.any { it.id != start.id && it.pressed })
                            return@awaitEachGesture
                        val change =
                            event.changes.firstOrNull { it.id == start.id }
                                ?: return@awaitEachGesture
                        // Child scrolling, text selection and buttons get the event before this
                        // parent.
                        if (change.isConsumed) return@awaitEachGesture
                        val delta = change.position - start.position
                        if (!change.pressed) {
                            val target =
                                destination.takeIf { -direction * delta.x >= finishDistance }
                            motion.finish(target) { if (enabledSection == section) onNavigate(it) }
                            return@awaitEachGesture
                        }
                        if (destination == null) {
                            if (
                                abs(delta.y) > viewConfiguration.touchSlop &&
                                    abs(delta.y) >= abs(delta.x)
                            ) {
                                return@awaitEachGesture
                            }
                            if (
                                abs(delta.x) <= viewConfiguration.touchSlop ||
                                    abs(delta.x) <= abs(delta.y) * 1.25f
                            ) {
                                continue
                            }
                            direction = if (delta.x < 0) 1 else -1
                            destination =
                                stops.getOrNull(currentIndex + direction) ?: return@awaitEachGesture
                            motion.beginDrag()
                        }
                        motion.drag(delta.x / size.width.coerceAtLeast(1))
                        change.consume()
                    }
                } finally {
                    motion.finish(null) {}
                }
            }
        }
    return with(motion) { then(gestures).withSectionMotion() }
}
