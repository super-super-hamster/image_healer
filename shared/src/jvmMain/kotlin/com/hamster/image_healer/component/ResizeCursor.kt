package com.hamster.image_healer.component

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.input.pointer.PointerIcon
import java.awt.Cursor

private val horizontal = PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR))
private val vertical = PointerIcon(Cursor.getPredefinedCursor(Cursor.S_RESIZE_CURSOR))

internal actual fun resizeCursor(orientation: Orientation): PointerIcon =
    if (orientation == Orientation.Horizontal) horizontal else vertical
