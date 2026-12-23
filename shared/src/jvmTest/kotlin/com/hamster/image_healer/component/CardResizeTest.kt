package com.hamster.image_healer.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.hamster.image_healer.App
import org.jetbrains.skia.Bitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class CardResizeTest {
    private fun ImageComposeScene.frame() = render().close()

    private fun ImageComposeScene.drag(start: Offset, end: Offset) {
        sendPointerEvent(PointerEventType.Press, start, button = PointerButton.Primary)
        sendPointerEvent(PointerEventType.Move, (start + end) / 2f)
        frame()
        sendPointerEvent(PointerEventType.Move, end)
        frame()
        sendPointerEvent(PointerEventType.Release, end, button = PointerButton.Primary)
        frame()
    }

    @Test
    fun mainPageDividersAreBlankAndMoveWithTheirCards() {
        ImageComposeScene(960, 640) { App() }.use { scene ->
            fun checkGap(x: Int, y: Int, horizontal: Boolean) {
                scene.render().use { image ->
                    Bitmap.makeFromImage(image).use { pixels ->
                        fun brightness(offset: Int) = if (horizontal) {
                            pixels.getColor(x, y + offset) and 0xFF
                        } else {
                            pixels.getColor(x + offset, y) and 0xFF
                        }
                        assertTrue(brightness(0) >= 250, "Expected blank gap at ($x, $y)")
                        assertTrue(brightness(-16) < 250 && brightness(16) < 250, "Expected adjacent cards")
                    }
                }
            }
            scene.frame()
            checkGap(295, 239, false)
            checkGap(624, 65, true)
            checkGap(480, 472, true)
            scene.drag(Offset(293f, 239f), Offset(363f, 239f))
            checkGap(365, 239, false)
            scene.drag(Offset(624f, 67f), Offset(624f, 107f))
            checkGap(624, 105, true)
            scene.drag(Offset(480f, 474f), Offset(480f, 404f))
            checkGap(480, 402, true)
        }
    }

    @Test
    fun defaultCardIgnoresEveryEdge() {
        var bounds = Rect.Zero
        ImageComposeScene(400, 300) {
            Box(Modifier.fillMaxSize()) {
                ContentRowCard(
                    modifier = Modifier.size(200.dp, 120.dp).onGloballyPositioned { bounds = it.boundsInRoot() },
                    outerPadding = PaddingValues(0.dp)
                ) {}
            }
        }.use {
            it.frame()
            it.drag(Offset(1f, 60f), Offset(30f, 60f))
            it.drag(Offset(199f, 60f), Offset(280f, 60f))
            it.drag(Offset(100f, 1f), Offset(100f, 30f))
            it.drag(Offset(100f, 119f), Offset(100f, 180f))
            assertEquals(Rect(0f, 0f, 200f, 120f), bounds)
        }
    }

    @Test
    fun leftAndTopKeepOppositeEdgesFixedAtMinimumSize() {
        var bounds = Rect.Zero
        ImageComposeScene(400, 300) {
            Box(Modifier.fillMaxSize()) {
                ContentColumnCard(
                    modifier = Modifier.size(200.dp, 120.dp).onGloballyPositioned { bounds = it.boundsInRoot() },
                    outerPadding = PaddingValues(0.dp),
                    resizeLeft = true,
                    resizeTop = true,
                    minWidth = 120.dp,
                    minHeight = 80.dp
                ) {}
            }
        }.use {
            it.frame()
            it.drag(Offset(199f, 60f), Offset(260f, 60f))
            it.drag(Offset(100f, 119f), Offset(100f, 170f))
            assertEquals(Rect(0f, 0f, 200f, 120f), bounds)
            it.drag(Offset(1f, 60f), Offset(130f, 60f))
            it.drag(Offset(150f, 1f), Offset(150f, 80f))
            assertEquals(Rect(80f, 40f, 200f, 120f), bounds)
        }
    }

    @Test
    fun rightAndBottomRespectMinimumSizeExcludingPadding() {
        var bounds = Rect.Zero
        ImageComposeScene(400, 300) {
            Box(Modifier.fillMaxSize()) {
                ContentRowCard(
                    modifier = Modifier.size(200.dp, 120.dp).onGloballyPositioned { bounds = it.boundsInRoot() },
                    outerPadding = PaddingValues(5.dp),
                    resizeRight = true,
                    resizeBottom = true,
                    minWidth = 120.dp,
                    minHeight = 80.dp
                ) {}
            }
        }.use {
            it.frame()
            it.drag(Offset(197f, 60f), Offset(60f, 60f))
            it.drag(Offset(60f, 117f), Offset(60f, 50f))
            assertEquals(Rect(0f, 0f, 130f, 90f), bounds)
        }
    }
}
