package com.hamster.image_healer.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.use
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalComposeUiApi::class)
class TooltipTest {
    private fun scene(
        direction: TooltipDirection,
        alignment: Alignment = Alignment.Center,
        enabled: Boolean = true,
        delayMillis: Long = 0L,
        onClick: () -> Unit = {}
    ) = ImageComposeScene(320, 240) {
        Box(Modifier.fillMaxSize(), contentAlignment = alignment) {
            Tooltip("Help", direction = direction, enabled = enabled, delayMillis = delayMillis) {
                IconButton(icon = ColorPainter(Color.Blue), onClick = onClick)
            }
        }
    }

    private var time = 0L

    private fun ImageComposeScene.moveTo(x: Int, y: Int) {
        sendPointerEvent(PointerEventType.Move, Offset(x.toFloat(), y.toFloat()))
        settle()
    }

    private fun ImageComposeScene.settle() {
        repeat(8) {
            time += 100_000_000L
            render(time).close()
        }
    }

    private fun ImageComposeScene.hasContent(x: Int, y: Int) =
        render(time).use { image ->
            Bitmap.makeFromImage(image).use { (it.getColor(x, y) ushr 24) > 0 }
        }

    @Test
    fun showsOnRequestedSideAndHidesOnExit() {
        val samples = mapOf(
            TooltipDirection.Top to (160 to 84),
            TooltipDirection.Bottom to (160 to 156),
            TooltipDirection.Left to (124 to 120),
            TooltipDirection.Right to (196 to 120)
        )
        for (direction in TooltipDirection.entries) {
            scene(direction).use { scene ->
                scene.render().close()
                scene.moveTo(160, 120)
                for ((side, point) in samples) {
                    assertEquals(side == direction, scene.hasContent(point.first, point.second), "$direction at $side")
                }
                scene.moveTo(10, 10)
                val (x, y) = samples.getValue(direction)
                assertEquals(false, scene.hasContent(x, y))
            }
        }
    }

    @Test
    fun flipsAtTopEdgeAndKeepsButtonClickable() {
        var clicks = 0
        scene(TooltipDirection.Top, Alignment.TopCenter) { clicks++ }.use { scene ->
            scene.render().close()
            scene.moveTo(160, 18)
            assertEquals(true, scene.hasContent(160, 54))
            val center = Offset(160f, 18f)
            scene.sendPointerEvent(PointerEventType.Press, center, button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, center, button = PointerButton.Primary)
            assertEquals(1, clicks)
        }
    }

    @Test
    fun leavingBeforeDelayCancelsPendingTooltip() = runBlocking {
        scene(TooltipDirection.Bottom, delayMillis = 400L).use { scene ->
            scene.render().close()
            scene.moveTo(160, 120)
            assertEquals(false, scene.hasContent(160, 156))
            scene.moveTo(10, 10)
            delay(450)
            scene.settle()
            assertEquals(false, scene.hasContent(160, 156))
            scene.moveTo(160, 120)
            delay(450)
            scene.settle()
            assertEquals(true, scene.hasContent(160, 156))
        }
    }

    @Test
    fun disabledTooltipStaysHidden() {
        scene(TooltipDirection.Bottom, enabled = false).use { scene ->
            scene.render().close()
            scene.moveTo(160, 120)
            assertEquals(false, scene.hasContent(160, 156))
        }
    }
}
