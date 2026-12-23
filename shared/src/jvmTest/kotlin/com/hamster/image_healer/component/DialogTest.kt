package com.hamster.image_healer.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import org.jetbrains.skia.Bitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class DialogTest : NavigationEventDispatcherOwner {
    private val back = DirectNavigationEventInput()
    override val navigationEventDispatcher = NavigationEventDispatcher().apply { addInput(back) }
    private var time = 0L

    private fun scene(content: @Composable () -> Unit) = ImageComposeScene(400, 300) {
        CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides this@DialogTest) {
            DialogHost(content = content)
        }
    }

    private fun ImageComposeScene.settle() {
        repeat(6) {
            time += 100_000_000L
            render(time).close()
        }
    }

    private fun ImageComposeScene.click(x: Float, y: Float) {
        val point = Offset(x, y)
        sendPointerEvent(PointerEventType.Press, point, button = PointerButton.Primary)
        sendPointerEvent(PointerEventType.Release, point, button = PointerButton.Primary)
        settle()
    }

    @Test
    fun contentIsInteractiveAndOutsideClickDoesNotReachBackground() {
        val visible = mutableStateOf(true)
        var backgroundClicks = 0
        var contentClicks = 0
        scene {
            Box(Modifier.fillMaxSize().clickable { backgroundClicks++ })
            Dialog(visible, modifier = Modifier.size(160.dp, 100.dp)) {
                Box(Modifier.size(50.dp).clickable { contentClicks++ })
            }
        }.use { scene ->
            scene.settle()
            scene.click(200f, 150f)
            assertTrue(visible.value)
            scene.click(145f, 125f)
            assertEquals(1, contentClicks)
            assertTrue(visible.value)
            scene.click(25f, 25f)
            assertFalse(visible.value)
            assertEquals(0, backgroundClicks)
            scene.click(25f, 25f)
            assertEquals(1, backgroundClicks)
        }
    }

    @Test
    fun controlledCallbackCanKeepDialogOpenOnBackAndOutsideClick() {
        val visible = mutableStateOf(false)
        var requests = 0
        scene {
            Dialog(visible = visible.value, onDismissRequest = { requests++ }) {
                Box(Modifier.size(80.dp))
            }
        }.use { scene ->
            scene.settle()
            visible.value = true
            scene.settle()
            back.backCompleted()
            scene.settle()
            assertEquals(1, requests)
            scene.click(10f, 10f)
            assertEquals(2, requests)
        }
    }

    @Test
    fun blurOnlyAffectsBackgroundAndPreservesItsState() {
        val visible = mutableStateOf(false)
        var created = 0
        scene {
            remember { ++created }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Box(Modifier.fillMaxWidth(0.5f).fillMaxSize().background(Color.White))
            }
            Dialog(visible, modifier = Modifier.size(100.dp)) {
                Box(Modifier.fillMaxSize().background(Color.Red))
            }
        }.use { scene ->
            fun color(x: Int, y: Int) = scene.render(time).use { image ->
                Bitmap.makeFromImage(image).use { it.getColor(x, y) }
            }
            // 在黑白分界的黑色一侧逐帧采样，模糊越强，该点越亮。
            fun sampleTransition() = List(16) {
                time += 10_000_000L
                color(203, 20) and 255
            }
            scene.settle()
            assertEquals(0, color(201, 20) and 255)
            repeat(2) {
                visible.value = true
                val opening = sampleTransition()
                val blurred = opening.last()
                assertTrue(opening.any { it in 1 until blurred }, "Expected gradual blur: $opening")
                scene.settle()
                assertTrue((color(25, 20) and 255) >= 250, "Blur should not dim the white background")
                assertTrue((color(201, 20) and 255) in 10..245)
                assertEquals(0xFFFF0000.toInt(), color(200, 150))
                back.backCompleted()
                val closing = sampleTransition()
                assertTrue(closing.any { it in 1 until blurred }, "Expected gradual clearing: $closing")
                assertEquals(0, closing.last())
                scene.settle()
                assertFalse(visible.value)
                assertEquals(0, color(201, 20) and 255)
            }
            assertEquals(1, created)
        }
    }
}
