package com.hamster.image_healer

import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension

fun main() = application {
    val state = rememberWindowState(width = 960.dp, height = 640.dp)
    Window(
        onCloseRequest = ::exitApplication,
        state = state,
        title = "Image Healer",
        undecorated = true,
        transparent = true
    ) {
        LaunchedEffect(window) {
            window.minimumSize = Dimension(480, 320)
        }
        App(
            isMaximized = state.placement == WindowPlacement.Maximized,
            onMinimize = { state.isMinimized = true },
            onToggleMaximize = {
                state.placement = if (state.placement == WindowPlacement.Maximized) {
                    WindowPlacement.Floating
                } else {
                    WindowPlacement.Maximized
                }
            },
            onClose = ::exitApplication,
            windowDragArea = { WindowDraggableArea(it) }
        )
    }
}
