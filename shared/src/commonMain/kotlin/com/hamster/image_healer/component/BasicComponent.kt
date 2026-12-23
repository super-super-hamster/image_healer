package com.hamster.image_healer.component

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlurEffect as ComposeBlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hamster.image_healer.component.parameter.card_hex
import com.hamster.image_healer.component.parameter.shadow_hex
import com.hamster.image_healer.component.parameter.squircleShape
import com.hamster.image_healer.component.parameter.squircleShapeSmall
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private val defaultCardPadding = PaddingValues(horizontal = 20.dp, vertical = 1.dp)

@Composable
fun ContentColumnCard(
    modifier: Modifier = Modifier,
    color: Color = Color(card_hex),
    outerPadding: PaddingValues = defaultCardPadding,
    resizeLeft: Boolean = false,
    resizeRight: Boolean = false,
    resizeTop: Boolean = false,
    resizeBottom: Boolean = false,
    minWidth: Dp = 0.dp,
    minHeight: Dp = 0.dp,
    onResize: ((CardEdge, Dp) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    CardResizeBox(
        modifier, outerPadding, minWidth, minHeight,
        resizeLeft, resizeRight, resizeTop, resizeBottom, onResize
    ) {
        ContentCard(color) { Column(modifier = Modifier.fillMaxWidth(), content = content) }
    }
}

@Composable
fun ContentRowCard(
    modifier: Modifier = Modifier,
    color: Color = Color(card_hex),
    outerPadding: PaddingValues = defaultCardPadding,
    resizeLeft: Boolean = false,
    resizeRight: Boolean = false,
    resizeTop: Boolean = false,
    resizeBottom: Boolean = false,
    minWidth: Dp = 0.dp,
    minHeight: Dp = 0.dp,
    onResize: ((CardEdge, Dp) -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    CardResizeBox(
        modifier, outerPadding, minWidth, minHeight,
        resizeLeft, resizeRight, resizeTop, resizeBottom, onResize
    ) {
        ContentCard(color) { Row(modifier = Modifier.fillMaxHeight(), content = content) }
    }
}

@Composable
private fun ContentCard(color: Color, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.shadow(
            elevation = 2.dp,
            shape = squircleShape,
            clip = false,
            spotColor = Color(shadow_hex),
            ambientColor = Color(shadow_hex)
        ),
        colors = CardDefaults.cardColors(containerColor = color),
        shape = squircleShape,
        content = content
    )
}

enum class TooltipDirection { Top, Bottom, Left, Right }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tooltip(
    text: String,
    modifier: Modifier = Modifier,
    direction: TooltipDirection = TooltipDirection.Top,
    backgroundColor: Color = Color(0xE6393939),
    textColor: Color = Color.White,
    fontSize: TextUnit = 12.sp,
    spacing: Dp = 6.dp,
    maxWidth: Dp = 240.dp,
    delayMillis: Long = 400L,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val position = when (direction) {
        TooltipDirection.Top -> TooltipAnchorPosition.Above
        TooltipDirection.Bottom -> TooltipAnchorPosition.Below
        TooltipDirection.Left -> TooltipAnchorPosition.Left
        TooltipDirection.Right -> TooltipAnchorPosition.Right
    }
    val state = rememberTooltipState(isPersistent = true)
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    val active = enabled && text.isNotBlank()

    // 移出或禁用时取消等待中的显示任务，也会结束已经显示的提示。
    LaunchedEffect(hovered, active, delayMillis) {
        if (hovered && active) {
            delay(delayMillis.milliseconds)
            state.show()
        }
    }

    Box(modifier) {
        TooltipBox(
            modifier = Modifier.hoverable(interactions, enabled = active),
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(position, spacing),
            state = state,
            enableUserInput = false,
            tooltip = {
                PlainTooltip(
                    shape = squircleShapeSmall,
                    containerColor = backgroundColor,
                    contentColor = textColor,
                    maxWidth = maxWidth
                ) {
                    Text(text, modifier = Modifier.padding(2.dp), fontSize = fontSize)
                }
            },
            content = content
        )
    }
}

@Composable
fun BlurEffect(
    blurRadius: Dp,
    blurDimAmount: Float = 0f,
    fallbackDimAmount: Float = 0.6f,
    content: @Composable () -> Unit,
) {
    val blurLayer = if (blurRadius > 0.dp) rememberGraphicsLayer() else null
    val background = Modifier.fillMaxSize()

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = if (blurLayer == null) background else {
                background.drawWithContent {
                    blurLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(blurLayer)
                }
            }
        ) {
            content()
        }

        if (blurLayer != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val radius = blurRadius.toPx()
                        renderEffect = ComposeBlurEffect(radius, radius, TileMode.Clamp)
                    }
                    .drawBehind { drawLayer(blurLayer) }
                    .background(Color.Black.copy(alpha = blurDimAmount))
            )
        } else if (fallbackDimAmount > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = fallbackDimAmount))
            )
        }
    }
}
