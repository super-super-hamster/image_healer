package com.hamster.image_healer

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hamster.image_healer.component.CardEdge
import com.hamster.image_healer.component.ContentColumnCard
import com.hamster.image_healer.component.ContentRowCard
import com.hamster.image_healer.component.DialogHost
import com.hamster.image_healer.component.IconButton
import com.hamster.image_healer.component.Tooltip
import com.hamster.image_healer.component.TooltipDirection
import com.hamster.image_healer.component.parameter.squircleShape
import image_healer.shared.generated.resources.Res
import image_healer.shared.generated.resources.close_line
import image_healer.shared.generated.resources.fullscreen_exit_line
import image_healer.shared.generated.resources.fullscreen_line
import image_healer.shared.generated.resources.minimize_line
import org.jetbrains.compose.resources.painterResource

private val halfGap = 5.dp
private val gap = halfGap * 2
private val minLeftWidth = 140.dp
private val minRightWidth = 280.dp
private val minTitleHeight = 48.dp
private val minContentHeight = 100.dp
private val minTopHeight = maxOf(180.dp, minTitleHeight + gap + minContentHeight)
private val minBottomHeight = 80.dp

private fun Dp.resizedBy(delta: Dp, min: Dp, max: Dp): Dp {
    val upper = max.coerceAtLeast(min)
    return (coerceIn(min, upper) + delta).coerceIn(min, upper)
}

@Composable
@Preview
fun App(
    isMaximized: Boolean = false,
    onMinimize: () -> Unit = {},
    onToggleMaximize: () -> Unit = {},
    onClose: () -> Unit = {},
    windowDragArea: @Composable (Modifier) -> Unit = { Box(it) }
) {
    DialogHost(Modifier.clip(if (isMaximized) RectangleShape else squircleShape)) {
        MainPage {
            TitleBar(isMaximized, onMinimize, onToggleMaximize, onClose, windowDragArea)
        }
    }
}

@Composable
private fun MainPage(titleBar: @Composable RowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White).padding(12.dp)) {
        val width = (maxWidth - gap).coerceAtLeast(1.dp)
        val height = (maxHeight - gap).coerceAtLeast(1.dp)
        var leftFraction by remember { mutableFloatStateOf(0.3f) }
        var topFraction by remember { mutableFloatStateOf(0.75f) }
        var titleHeight by remember { mutableStateOf(minTitleHeight) }

        fun leftSize(delta: Dp = 0.dp) =
            (width * leftFraction).resizedBy(delta, minLeftWidth, width - minRightWidth)
        fun topSize(delta: Dp = 0.dp) =
            (height * topFraction).resizedBy(delta, minTopHeight, height - minBottomHeight)
        fun titleSize(delta: Dp = 0.dp) =
            titleHeight.resizedBy(delta, minTitleHeight, topSize() - gap - minContentHeight)

        fun resizeColumns(delta: Dp) { leftFraction = leftSize(delta) / width }
        fun resizeRows(delta: Dp) { topFraction = topSize(delta) / height }
        fun resizeTitle(delta: Dp) { titleHeight = titleSize(delta) }

        Column(Modifier.fillMaxSize()) {
            Row(Modifier.height(topSize() + halfGap)) {
                ContentColumnCard(
                    modifier = Modifier.width(leftSize() + halfGap).fillMaxHeight(),
                    outerPadding = PaddingValues(end = halfGap, bottom = halfGap),
                    resizeRight = true,
                    resizeBottom = true,
                    minWidth = minLeftWidth,
                    minHeight = minTopHeight,
                    onResize = { edge, delta ->
                        if (edge == CardEdge.Right) resizeColumns(delta) else resizeRows(delta)
                    }
                ) {}

                Column(Modifier.weight(1f).fillMaxHeight()) {
                    ContentRowCard(
                        modifier = Modifier.fillMaxWidth().height(titleSize() + halfGap),
                        outerPadding = PaddingValues(start = halfGap, bottom = halfGap),
                        resizeLeft = true,
                        minWidth = minRightWidth,
                        minHeight = minTitleHeight,
                        onResize = { edge, delta ->
                            if (edge == CardEdge.Left) resizeColumns(delta) else resizeTitle(delta)
                        },
                        content = titleBar
                    )

                    ContentColumnCard(
                        modifier = Modifier.fillMaxSize(),
                        outerPadding = PaddingValues(start = halfGap, top = halfGap, bottom = halfGap),
                        resizeLeft = true,
                        resizeBottom = true,
                        minWidth = minRightWidth,
                        minHeight = minContentHeight,
                        onResize = { edge, delta ->
                            when (edge) {
                                CardEdge.Left -> resizeColumns(delta)
                                CardEdge.Top -> resizeTitle(delta)
                                CardEdge.Bottom -> resizeRows(delta)
                                CardEdge.Right -> Unit
                            }
                        }
                    ) {}
                }
            }
            ContentRowCard(
                modifier = Modifier.fillMaxSize(),
                outerPadding = PaddingValues(top = halfGap),
                resizeTop = true,
                minWidth = minLeftWidth + gap + minRightWidth,
                minHeight = minBottomHeight,
                onResize = { _, delta -> resizeRows(delta) }
            ) {}
        }
    }
}

@Composable
private fun RowScope.TitleBar(
    isMaximized: Boolean,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
    windowDragArea: @Composable (Modifier) -> Unit
) {
    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
        Text(
            text = "Image Healer",
            modifier = Modifier.padding(start = 16.dp),
            color = Color(0xFF09244B),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
        windowDragArea(
            Modifier.matchParentSize().pointerInput(onToggleMaximize) {
                detectTapGestures(onDoubleTap = { onToggleMaximize() })
            }
        )
    }

    val buttonModifier = Modifier.align(Alignment.CenterVertically)
    Tooltip("最小化", buttonModifier, TooltipDirection.Bottom) {
        IconButton(
            icon = painterResource(Res.drawable.minimize_line),
            onClick = onMinimize,
            contentDescription = "最小化"
        )
    }
    val maximizeLabel = if (isMaximized) "还原" else "最大化"
    Tooltip(maximizeLabel, buttonModifier, TooltipDirection.Bottom) {
        IconButton(
            icon = painterResource(
                if (isMaximized) Res.drawable.fullscreen_exit_line else Res.drawable.fullscreen_line
            ),
            onClick = onToggleMaximize,
            contentDescription = maximizeLabel
        )
    }
    Tooltip("关闭", buttonModifier.padding(end = 6.dp), TooltipDirection.Bottom) {
        IconButton(
            icon = painterResource(Res.drawable.close_line),
            onClick = onClose,
            hoverColor = Color(0xFFFF383C),
            contentDescription = "关闭"
        )
    }
}
