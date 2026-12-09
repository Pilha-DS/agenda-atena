/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 *
 * Agenda is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * Agenda is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with Agenda.
 * If not, see <https://www.gnu.org/licenses/>.
 */

package com.openappslabs.agenda.platform

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openappslabs.agenda.ui.theme.KdeColors
import com.openappslabs.agenda.ui.theme.readKdeColors
import java.awt.GraphicsEnvironment
import java.awt.geom.RoundRectangle2D
import javax.swing.JWindow
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * The app's toasts: a borderless card in the top-right corner that goes away
 * on its own after a couple of seconds, instead of the system notification
 * popup.
 *
 * It is a window of its own (`JWindow`) rather than an overlay inside the main
 * window: the agenda is prewarmed at login and spends most of its life hidden,
 * and the timer alarm has to be visible exactly then. The window is created
 * once and only hidden, so the second toast does not pay for building a
 * Compose scene — and it is not focusable, so showing a toast never steals the
 * focus (which would make the agenda hide itself, thinking the user clicked
 * outside). Cards that carry buttons are the exception: they are focusable so
 * a click is delivered reliably, but still never request the focus.
 *
 * The window is **opaque** and rounded through `setShape`: a transparent
 * `JWindow` painted by a `ComposePanel` does not composite correctly in Plasma
 * 6 (the card adds its color over whatever is behind it instead of covering
 * it), while solid windows are painted as expected. The corner radius is the
 * price to pay for a card that actually looks like a card.
 *
 * `show` never throws and never blocks: it is called from the notification
 * threads. When the toast cannot exist (a headless run), it falls back to the
 * regular desktop notification.
 */
object AgendaToasts {

    /** Long enough to read a title and a line, short enough to stay out of the way. */
    const val VISIBLE_MS = 2_000L

    private const val WIDTH_DP = 340
    private const val HEIGHT_DP = 88
    /** Extra room for the row of buttons of an interactive notification. */
    private const val ACTIONS_DP = 34
    private const val MARGIN_DP = 16
    private const val CORNER_DP = 10
    private const val BAR_DP = 2
    /** The bar moves in these steps: smooth enough, cheap enough to redraw. */
    private const val TICK_MS = 50L
    private const val FADE_STEP_MS = 60
    private const val FADE_STEPS = 3

    /** The card does not leave under the pointer: it gets this much time back. */
    private const val RESUME_MS = 1_500L

    private val content = mutableStateOf<ToastContent?>(null)

    /** How much of the visible time is left, 1 → 0, drawn as the thin bar. */
    private val progress = mutableFloatStateOf(1f)

    /**
     * Whether the pointer rests on the card, as Compose sees it (the
     * `hoverable` modifier on the root box). It is not polled from `MouseInfo`:
     * in a Wayland session Compose runs through XWayland and `MouseInfo` keeps
     * reporting the last place the pointer was over an X11 surface, so a card
     * the pointer had already left stayed "hovered" and the countdown froze
     * for good.
     */
    private val hovering = mutableStateOf(false)

    /** AWT is single threaded: everything below only runs on the event thread. */
    private var window: JWindow? = null
    private var panel: ComposePanel? = null
    private var countdown: Timer? = null
    private var fadeTimer: Timer? = null

    /** What is left of the current toast and what it started with, in ms. */
    private var remainingMs = 0L
    private var totalMs = 0L

    /** When the countdown last ran, so a late tick does not add time. */
    private var lastTickAt = 0L

    /** Buttons of an app-owned notification (the event alarm's "stop"). */
    private var localAction: ((String) -> Unit)? = null

    /** A toast from a script (`agenda-toast`), with no id and no buttons. */
    fun show(title: String, body: String, urgent: Boolean = false): Boolean = enqueue(
        ToastNotification(
            id = 0,
            title = title.trim(),
            body = body.trim(),
            urgent = urgent,
            timeoutMs = VISIBLE_MS,
            actions = emptyList()
        )
    )

    /** A notification from the session server: it has an id and may have buttons. */
    fun show(notification: ToastNotification): Boolean = enqueue(notification)

    /**
     * A locally created notification whose buttons are handled here.
     *
     * The session server's buttons go back to it through the spool; an alarm
     * the app raised itself has nobody to answer to, so the action is a plain
     * callback.
     */
    fun show(notification: ToastNotification, onAction: (String) -> Unit): Boolean {
        localAction = onAction
        return enqueue(notification)
    }

    private fun enqueue(notification: ToastNotification): Boolean {
        // Do Not Disturb is a session decision, not a preference of one app:
        // it silences the agenda's own reminders too, not only what the server
        // forwards. The server already filters, but a flag turned on between
        // the two checks still has to win.
        if (DndFlag.isEnabled()) {
            if (notification.id > 0) {
                NotificationSpool.report(
                    notification.id,
                    NotificationRequests.CLOSED_KEY,
                    "expired"
                )
            }
            return true
        }
        if (GraphicsEnvironment.isHeadless()) {
            if (notification.id > 0) {
                // Going back to `notify-send` here would come right back to
                // the server that called us: there is simply no screen.
                NotificationSpool.report(
                    notification.id,
                    NotificationRequests.CLOSED_KEY,
                    "expired"
                )
                return true
            }
            return DesktopNotifier.send(notification.title, notification.body, notification.urgent)
        }
        SwingUtilities.invokeLater {
            runCatching { present(notification) }
                .onFailure {
                    System.err.println("agenda: toast failed: $it")
                    if (notification.id > 0) {
                        NotificationSpool.report(
                            notification.id,
                            NotificationRequests.CLOSED_KEY,
                            "expired"
                        )
                    } else {
                        DesktopNotifier.send(notification.title, notification.body, notification.urgent)
                    }
                }
        }
        return true
    }

    /**
     * Builds the window ahead of the first notification. Loading the Compose
     * scene takes a good part of the two seconds the toast is on screen, and
     * the first one usually arrives right when the user is waiting for it.
     */
    fun prewarm() {
        if (GraphicsEnvironment.isHeadless()) return
        SwingUtilities.invokeLater {
            runCatching { window ?: createWindow().also { window = it } }
                .onFailure { System.err.println("agenda: toast prewarm failed: $it") }
        }
    }

    private fun present(notification: ToastNotification) {
        val toastWindow = window ?: createWindow().also { window = it }

        // The card being replaced will not be seen anymore; the server is told
        // so, instead of waiting for its own timeout.
        content.value?.takeIf { it.id > 0 }?.let {
            NotificationSpool.report(it.id, NotificationRequests.CLOSED_KEY, "dismissed")
        }

        val scale = scaleFactor()
        val width = (WIDTH_DP * scale).toInt()
        val extra = if (notification.actions.isEmpty()) 0 else ACTIONS_DP
        val height = ((HEIGHT_DP + extra) * scale).toInt()
        val margin = (MARGIN_DP * scale).toInt()
        val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        val placed = ToastPlacement.topRight(screen, width, height, margin)
        val colors = readKdeColors(Xdg.kdeGlobalsFile)
        val card = java.awt.Color(colors.surfaceVariant.toArgb(), true)

        countdown?.stop()
        // A toast arriving during the fade-out replaces it: the old fade would
        // otherwise hide the new one mid-animation.
        fadeTimer?.stop()
        restoreOpacity(toastWindow)
        toastWindow.background = card
        panel?.background = card
        toastWindow.setBounds(placed.x, placed.y, width, height)
        // Buttons have to receive the click; without actions the card keeps
        // the strict "never focusable" behaviour of a plain toast.
        runCatching { toastWindow.setFocusableWindowState(notification.actions.isNotEmpty()) }
        // Shaping is what gives the opaque window its rounded corners. Where
        // the platform refuses it, a square card is still a card.
        runCatching {
            val radius = 2 * CORNER_DP * scale.toFloat()
            toastWindow.shape = RoundRectangle2D.Float(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                radius,
                radius
            )
        }
        // Only after the colors: a window shown with the previous card visible
        // would flash the old text for a frame.
        content.value = ToastContent(
            id = notification.id,
            title = notification.title,
            body = notification.body,
            urgent = notification.urgent,
            actions = notification.actions,
            timeoutMs = notification.timeoutMs,
            colors = colors,
            onAction = { key ->
                dismiss(toastWindow, closedReason = null)
                if (notification.id > 0) {
                    NotificationSpool.report(notification.id, key)
                } else {
                    localAction?.invoke(key)
                }
            },
            onClosed = { reason ->
                dismiss(toastWindow, closedReason = null)
                if (notification.id > 0) {
                    NotificationSpool.report(
                        notification.id,
                        NotificationRequests.CLOSED_KEY,
                        reason
                    )
                }
            }
        )
        progress.floatValue = 1f
        if (!toastWindow.isVisible) {
            toastWindow.isVisible = true
        }
        startCountdown(toastWindow, notification.timeoutMs)
    }

    /**
     * Drives the thin bar and the moment the toast goes away.
     *
     * The countdown is the *time left*, not how long ago the card appeared:
     * while the pointer is over the card nothing is subtracted, so the bar
     * freezes and the toast stays. When the pointer leaves, the bar resumes
     * from exactly where it stopped. The elapsed time between two ticks is
     * measured on the clock, so a delayed tick shortens the toast instead of
     * stretching it.
     */
    private fun startCountdown(toastWindow: JWindow, durationMs: Long) {
        totalMs = durationMs
        remainingMs = durationMs
        lastTickAt = System.currentTimeMillis()
        countdown = Timer(TICK_MS.toInt()) { event ->
            val now = System.currentTimeMillis()
            val elapsed = (now - lastTickAt).coerceAtLeast(0L)
            lastTickAt = now
            val over = pointerOver(toastWindow)
            remainingMs = advanceRemaining(remainingMs, elapsed, over)
            if (over && (fadeTimer != null || remainingMs <= 0L)) {
                // Catching the card mid-fade (or right at the end) brings it
                // back: it only leaves after the pointer is gone again. The
                // restart gives the bar a fresh, short life under the pointer.
                (event.source as Timer).stop()
                countdown = null
                fadeTimer?.stop()
                fadeTimer = null
                restoreOpacity(toastWindow)
                startCountdown(toastWindow, RESUME_MS)
                return@Timer
            }
            progress.floatValue = toastProgressFromRemaining(remainingMs, totalMs)
            if (remainingMs <= 0L && fadeTimer == null) {
                fadeOut(toastWindow)
            }
        }.apply {
            isRepeats = true
            start()
        }
    }

    /**
     * Whether the pointer rests on the card. Compose decides it (`hoverable`
     * on the root box), which is the only signal that keeps working both on
     * X11 and under Wayland/XWayland and still ignores the internal boundaries
     * of the scene.
     */
    private fun pointerOver(toastWindow: JWindow): Boolean =
        toastWindow.isVisible && hovering.value

    /**
     * Fades out before hiding. Opacity is a compositor feature: where it is
     * refused the toast simply disappears, which is still correct.
     */
    private fun fadeOut(toastWindow: JWindow) {
        var step = 0
        fadeTimer = Timer(FADE_STEP_MS) { event ->
            step++
            val applied = runCatching {
                toastWindow.opacity = (1f - step.toFloat() / FADE_STEPS).coerceAtLeast(0.2f)
            }.isSuccess
            if (!applied || step >= FADE_STEPS) {
                (event.source as Timer).stop()
                dismiss(toastWindow, closedReason = "expired")
            }
        }.apply {
            isRepeats = true
            start()
        }
    }

    private fun dismiss(toastWindow: JWindow, closedReason: String?) {
        countdown?.stop()
        countdown = null
        fadeTimer?.stop()
        fadeTimer = null
        toastWindow.isVisible = false
        restoreOpacity(toastWindow)
        val current = content.value
        content.value = null
        // The card leaves while the pointer may still be on it: the exit event
        // never arrives, so the next toast would start frozen for good.
        hovering.value = false
        if (closedReason != null) current?.onClosed?.invoke(closedReason)
    }

    private fun restoreOpacity(toastWindow: JWindow) {
        runCatching { toastWindow.opacity = 1f }
    }

    private fun createWindow(): JWindow {
        val composePanel = ComposePanel()
        composePanel.setContent {
            ToastCard(content.value)
        }
        panel = composePanel

        return JWindow().apply {
            contentPane.add(composePanel)
            isAlwaysOnTop = true
            // Never takes focus: the agenda hides itself when it loses focus,
            // and a toast is not something to interact with.
            setFocusableWindowState(false)
            setAutoRequestFocus(false)
        }
    }

    private fun scaleFactor(): Double = runCatching {
        GraphicsEnvironment.getLocalGraphicsEnvironment()
            .defaultScreenDevice
            .defaultConfiguration
            .defaultTransform
            .scaleX
    }.getOrDefault(1.0)

    private data class ToastContent(
        val id: Long,
        val title: String,
        val body: String,
        val urgent: Boolean,
        val actions: List<ToastAction>,
        val timeoutMs: Long,
        val colors: KdeColors,
        val onAction: (String) -> Unit,
        val onClosed: (String) -> Unit
    )

    @Composable
    private fun ToastCard(toast: ToastContent?) {
        if (toast == null) return

        val interaction = remember { MutableInteractionSource() }
        val hovered by interaction.collectIsHoveredAsState()
        LaunchedEffect(hovered) { hovering.value = hovered }

        val header = headerColor(toast.colors.surfaceVariant)
        Box(
            Modifier
                .fillMaxSize()
                .hoverable(interaction)
                .background(toast.colors.surfaceVariant)
        ) {
            Column(Modifier.fillMaxSize()) {
                // The title sits on a shade darker than the body, so the card
                // reads as header + content instead of one flat block of text.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(header)
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = toast.title,
                        color = if (toast.urgent) toast.colors.accent else toast.colors.foreground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (toast.body.isNotEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = toast.body,
                            color = toast.colors.foreground.copy(alpha = 0.78f),
                            fontSize = 12.sp,
                            maxLines = if (toast.actions.isEmpty()) 2 else 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (toast.actions.isNotEmpty()) {
                    // The buttons the client expects an answer for, aligned to
                    // the right like a dialog's confirmation row.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(toast.colors.foreground.copy(alpha = 0.08f))
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        for (action in toast.actions) {
                            Box(
                                Modifier
                                    .clickable { toast.onAction(action.key) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = action.label,
                                    color = toast.colors.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // The bar is the countdown: it is full when the toast appears and
            // reaches the right edge as the toast goes away. Full width at the
            // bottom edge, so the window's round corners clip its ends.
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(progress.floatValue)
                    .height(BAR_DP.dp)
                    .background(
                        if (toast.urgent) {
                            toast.colors.accent
                        } else {
                            toast.colors.foreground.copy(alpha = 0.38f)
                        }
                    )
            )
        }
    }
}

/**
 * The band behind the title: the card body pulled toward black, so it is
 * always darker than the content — in a dark scheme the difference has to be
 * perceptible, in a light one a faint gray is enough.
 */
internal fun headerColor(body: Color): Color {
    val amount = if (body.luminance() < 0.5f) 0.35f else 0.08f
    return lerp(body, Color.Black, amount)
}

/**
 * How much of the toast is left, from 1 (full) to 0 (gone).
 *
 * Pure, and on the *remaining* time instead of the elapsed one: the bar has to
 * stop where it is while the pointer rests on the card, which a subtraction
 * from a start instant cannot express.
 */
internal fun toastProgressFromRemaining(remainingMs: Long, durationMs: Long): Float {
    if (durationMs <= 0L) return 0f
    return (remainingMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

/**
 * The time left after [elapsedMs].
 *
 * Pure and separate from the timer so the freeze is testable: with the pointer
 * over the card the clock does not run, and a clock that went backwards never
 * gives time back.
 */
internal fun advanceRemaining(remainingMs: Long, elapsedMs: Long, hovered: Boolean): Long =
    if (hovered) {
        remainingMs
    } else {
        (remainingMs - elapsedMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    }
