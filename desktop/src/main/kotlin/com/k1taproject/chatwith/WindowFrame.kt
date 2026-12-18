package com.k1taproject.chatwith

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.WindowState
import java.awt.Toolkit
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.geom.RoundRectangle2D

@Composable
internal fun FrameWindowScope.WindowFrame(state: WindowState, logo: Painter, close: () -> Unit, content: @Composable () -> Unit) {
    val floating = state.placement == WindowPlacement.Floating
    val colors = MaterialTheme.colorScheme
    fun toggle() {
        if (floating) {
            val display = window.graphicsConfiguration
            val insets = Toolkit.getDefaultToolkit().getScreenInsets(display)
            window.maximizedBounds = display.bounds.apply {
                x += insets.left
                y += insets.top
                width -= insets.left + insets.right
                height -= insets.top + insets.bottom
            }
        }
        state.placement = if (floating) WindowPlacement.Maximized else WindowPlacement.Floating
    }
    DisposableEffect(window, floating) {
        fun outline() {
            window.shape = if (floating) RoundRectangle2D.Double(0.0, 0.0,
                window.width.toDouble(), window.height.toDouble(), 24.0, 24.0) else null
        }
        val listener = object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = outline()
        }
        outline()
        window.addComponentListener(listener)
        onDispose { window.removeComponentListener(listener) }
    }
    Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(if (floating) 12.dp else 0.dp),
        border = if (floating) BorderStroke(1.dp, colors.onSurface.copy(alpha = .18f)) else null) {
        Column {
            Row(Modifier.fillMaxWidth().height(42.dp).background(colors.surfaceVariant),
                verticalAlignment = Alignment.CenterVertically) {
                WindowDraggableArea(Modifier.weight(1f).fillMaxHeight()) {
                    Row(Modifier.fillMaxSize().pointerInput(floating) {
                        // Observe without consuming the press needed by WindowDraggableArea.
                        var last = 0L
                        var position = Offset.Zero
                        awaitEachGesture {
                            val down = awaitFirstDown(false, PointerEventPass.Initial)
                            while (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) Unit
                            if (down.uptimeMillis - last in 1..viewConfiguration.doubleTapTimeoutMillis &&
                                (down.position - position).getDistance() < viewConfiguration.touchSlop) toggle()
                            position = down.position
                            last = down.uptimeMillis
                        }
                    }.padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Image(logo, null, Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("ChatWith", fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    }
                }
                FrameButton("最小化", 0) { state.isMinimized = true }
                FrameButton(if (floating) "最大化" else "还原", if (floating) 1 else 2, ::toggle)
                FrameButton("关闭", 3, close)
            }
            HorizontalDivider(color = colors.outlineVariant)
            Box(Modifier.fillMaxSize()) { content() }
        }
    }
}

@Composable
private fun FrameButton(label: String, icon: Int, action: () -> Unit) {
    val events = remember { MutableInteractionSource() }
    val hover by events.collectIsHoveredAsState()
    val fg = if (hover && icon == 3) Color.White else MaterialTheme.colorScheme.onSurface
    val bg = if (!hover) Color.Transparent else if (icon == 3) Color(0xffbf413f) else fg.copy(alpha = .09f)
    Box(Modifier.width(46.dp).fillMaxHeight().background(bg).semantics { contentDescription = label }
        .clickable(interactionSource = events, indication = null, onClick = action), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(11.dp)) {
            val stroke = 1.dp.toPx()
            val edge = size.width
            when (icon) {
                0 -> drawLine(fg, Offset(0f, edge / 2), Offset(edge, edge / 2), stroke)
                1 -> drawRect(fg, style = Stroke(stroke))
                2 -> {
                    val d = edge / 4
                    drawRect(fg, Offset(0f, d), Size(edge - d, edge - d), style = Stroke(stroke))
                    drawLine(fg, Offset(d, 0f), Offset(edge, 0f), stroke)
                    drawLine(fg, Offset(edge, 0f), Offset(edge, edge - d), stroke)
                }
                else -> {
                    drawLine(fg, Offset.Zero, Offset(edge, edge), stroke)
                    drawLine(fg, Offset(0f, edge), Offset(edge, 0f), stroke)
                }
            }
        }
    }
}
