package com.hamster.image_healer.component

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.takeOrElse

/** onResize 的位移向右、向下为正。未提供回调时，由卡片自己维护大小和位置。 */
enum class CardEdge { Left, Right, Top, Bottom }

internal expect fun resizeCursor(orientation: Orientation): PointerIcon

@Composable
internal fun CardResizeBox(
    modifier: Modifier,
    padding: PaddingValues,
    minWidth: Dp,
    minHeight: Dp,
    resizeLeft: Boolean,
    resizeRight: Boolean,
    resizeTop: Boolean,
    resizeBottom: Boolean,
    onResize: ((CardEdge, Dp) -> Unit)?,
    content: @Composable () -> Unit
) {
    val direction = LocalLayoutDirection.current
    val left = padding.calculateLeftPadding(direction)
    val right = padding.calculateRightPadding(direction)
    val top = padding.calculateTopPadding()
    val bottom = padding.calculateBottomPadding()
    val enabled = resizeLeft || resizeRight || resizeTop || resizeBottom
    val bounds = if (enabled && onResize == null) remember { CardBounds() } else null
    val density = LocalDensity.current
    val resize = onResize ?: bounds?.let { state ->
        { edge: CardEdge, delta: Dp -> state.resize(edge, delta, density) }
    }
    val sizing = Modifier.sizeIn(
        minWidth = minWidth + left + right,
        minHeight = minHeight + top + bottom
    )
    Box(
        modifier = sizing.then(bounds?.modifier() ?: Modifier).then(modifier),
        propagateMinConstraints = true
    ) {
        Box(Modifier.padding(padding), propagateMinConstraints = true) { content() }
        if (enabled && resize != null) {
            Box(Modifier.matchParentSize()) {
                if (resizeLeft) ResizeEdge(CardEdge.Left, left, resize)
                if (resizeRight) ResizeEdge(CardEdge.Right, right, resize)
                if (resizeTop) ResizeEdge(CardEdge.Top, top, resize)
                if (resizeBottom) ResizeEdge(CardEdge.Bottom, bottom, resize)
            }
        }
    }
}

@Composable
private fun BoxScope.ResizeEdge(edge: CardEdge, padding: Dp, resize: (CardEdge, Dp) -> Unit) {
    val horizontal = edge == CardEdge.Left || edge == CardEdge.Right
    val orientation = if (horizontal) Orientation.Horizontal else Orientation.Vertical
    val density = LocalDensity.current
    // 覆盖卡片内侧 4dp 和外侧最多 5dp，两个相邻边缘共同覆盖间隙。
    val inset = (padding - 5.dp).coerceAtLeast(0.dp)
    val thickness = padding - inset + 4.dp
    val region = when (edge) {
        CardEdge.Left -> Modifier.align(AbsoluteAlignment.CenterLeft).absoluteOffset(x = inset)
        CardEdge.Right -> Modifier.align(AbsoluteAlignment.CenterRight).absoluteOffset(x = -inset)
        CardEdge.Top -> Modifier.align(Alignment.TopCenter).absoluteOffset(y = inset)
        CardEdge.Bottom -> Modifier.align(Alignment.BottomCenter).absoluteOffset(y = -inset)
    }
    val size = if (horizontal) {
        Modifier.width(thickness).fillMaxHeight()
    } else {
        Modifier.height(thickness).fillMaxWidth()
    }
    val drag = rememberDraggableState { delta -> resize(edge, with(density) { delta.toDp() }) }
    Spacer(region.then(size).pointerHoverIcon(resizeCursor(orientation)).draggable(drag, orientation))
}

private class CardBounds {
    private var width by mutableStateOf(Dp.Unspecified)
    private var height by mutableStateOf(Dp.Unspecified)
    private var x by mutableStateOf(0.dp)
    private var y by mutableStateOf(0.dp)
    private var limits = Constraints()
    private var measured = IntSize.Zero

    // 尚未拖动的轴沿用调用方的尺寸。拖动后仍受父布局和卡片最小尺寸约束。
    fun modifier() = Modifier
        .absoluteOffset(x, y)
        .layout { measurable, constraints ->
            limits = constraints
            val child = measurable.measure(constraints)
            measured = IntSize(child.width, child.height)
            layout(child.width, child.height) { child.place(0, 0) }
        }
        .size(width, height)

    fun resize(edge: CardEdge, delta: Dp, density: Density) = with(density) {
        if (edge == CardEdge.Left || edge == CardEdge.Right) {
            val old = limits.constrainWidth(width.takeOrElse { measured.width.toDp() }.roundToPx()).toDp()
            val next = old + if (edge == CardEdge.Left) -delta else delta
            width = limits.constrainWidth(next.roundToPx()).toDp()
            if (edge == CardEdge.Left) x += old - width
        } else {
            val old = limits.constrainHeight(height.takeOrElse { measured.height.toDp() }.roundToPx()).toDp()
            val next = old + if (edge == CardEdge.Top) -delta else delta
            height = limits.constrainHeight(next.roundToPx()).toDp()
            if (edge == CardEdge.Top) y += old - height
        }
    }
}
