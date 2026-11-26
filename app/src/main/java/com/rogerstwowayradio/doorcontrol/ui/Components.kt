package com.rogerstwowayradio.doorcontrol.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rogerstwowayradio.doorcontrol.Conn
import com.rogerstwowayradio.doorcontrol.DoorStatus
import com.rogerstwowayradio.doorcontrol.R
import com.rogerstwowayradio.doorcontrol.data.DoorConfig
import com.rogerstwowayradio.doorcontrol.ui.theme.Amber
import com.rogerstwowayradio.doorcontrol.ui.theme.Muted
import com.rogerstwowayradio.doorcontrol.ui.theme.OkGreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val HOLD_MS = 700

@Composable
fun BrandMark(modifier: Modifier = Modifier, size: Int = 52) {
    Image(
        painter = painterResource(R.drawable.brand_logo),
        contentDescription = stringResource(R.string.company_name),
        modifier = modifier.size(size.dp).clip(CircleShape),
    )
}

@Composable
fun BrandHeader(conn: Conn, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandMark()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.company_name),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.company_location) + " · Door Control",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(4.dp))
            ConnPill(conn)
        }
        trailing()
    }
}

@Composable
fun ConnPill(conn: Conn) {
    val (color, text) = when (conn) {
        Conn.Online -> OkGreen to "Online"
        Conn.Connecting -> Amber to "Connecting…"
        Conn.Searching -> Amber to "Searching for controller…"
        is Conn.NotConfigured -> Muted to "Not set up"
        is Conn.Offline -> MaterialTheme.colorScheme.error to "Offline · ${conn.reason}"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Simple garage outline; shows a raised door (one slat) when open. */
@Composable
fun GarageIcon(color: Color, open: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = w * 0.07f
        val roof = Path().apply {
            moveTo(w * 0.06f, h * 0.42f); lineTo(w * 0.5f, h * 0.1f); lineTo(w * 0.94f, h * 0.42f)
        }
        drawPath(roof, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(color, Offset(w * 0.16f, h * 0.4f), Offset(w * 0.16f, h * 0.92f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.84f, h * 0.4f), Offset(w * 0.84f, h * 0.92f), sw, StrokeCap.Round)
        val top = h * 0.5f
        val gap = (h * 0.9f - top) / 4
        val slats = if (open) 1 else 4
        for (i in 0 until slats) {
            val y = top + gap * i + gap * 0.5f
            drawLine(color, Offset(w * 0.3f, y), Offset(w * 0.7f, y), sw * 0.8f, StrokeCap.Round)
        }
    }
}

/**
 * One big door button. In hold mode the card fills from the bottom while held and fires
 * when full; releasing early cancels. In tap mode it asks for confirmation.
 */
@Composable
fun DoorCard(
    door: DoorConfig,
    status: DoorStatus,
    busy: Boolean,
    holdToActivate: Boolean,
    onActivate: () -> Unit,
    onRequestConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    val fire by rememberUpdatedState(onActivate)
    val confirm by rememberUpdatedState(onRequestConfirm)
    val enabled = !busy && status != DoorStatus.OFFLINE

    val accent = when {
        busy -> Amber
        status == DoorStatus.OPEN -> Amber
        status == DoorStatus.CLOSED -> OkGreen
        status == DoorStatus.ACTIVE -> Amber
        status == DoorStatus.OFFLINE -> Muted
        else -> MaterialTheme.colorScheme.primary
    }
    val shape = RoundedCornerShape(24.dp)
    val hint = if (holdToActivate) "Hold to operate" else "Tap to operate"

    Box(
        modifier
            .aspectRatio(0.95f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(BorderStroke(if (busy) 2.dp else 1.dp, accent.copy(alpha = if (busy) 1f else 0.4f)), shape)
            .drawBehind {
                val fill = size.height * progress.value
                if (fill > 0f) {
                    drawRect(accent.copy(alpha = 0.30f), Offset(0f, size.height - fill), Size(size.width, fill))
                }
            }
            .pointerInput(enabled, holdToActivate) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown()
                    if (!holdToActivate) {
                        if (waitForUpOrCancellation() != null) confirm()
                        return@awaitEachGesture
                    }
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    var fired = false
                    val job = scope.launch {
                        progress.snapTo(0f)
                        progress.animateTo(1f, tween(HOLD_MS, easing = LinearEasing))
                        fired = true
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        fire()
                    }
                    waitForUpOrCancellation()
                    if (!fired) job.cancel()
                    scope.launch {
                        if (fired) delay(250)
                        progress.animateTo(0f, tween(250))
                    }
                }
            }
            .semantics {
                role = Role.Button
                contentDescription = "${door.name}, ${status.label}. $hint"
                if (enabled) onClick(label = "Operate ${door.name}") { confirm(); true }
            }
            .padding(16.dp),
    ) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "RELAY ${door.relay}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (busy) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Amber, strokeWidth = 2.dp)
                } else {
                    Box(Modifier.size(10.dp).background(accent, CircleShape))
                }
            }
            Spacer(Modifier.weight(1f))
            GarageIcon(accent, open = status == DoorStatus.OPEN, modifier = Modifier.size(64.dp))
            Spacer(Modifier.weight(1f))
            Text(
                door.name,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    busy -> "Operating…"
                    status == DoorStatus.OFFLINE -> "Offline"
                    status == DoorStatus.READY -> hint
                    else -> "${status.label} · $hint"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (busy) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (busy) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 20.dp, bottom = 8.dp),
    )
}

