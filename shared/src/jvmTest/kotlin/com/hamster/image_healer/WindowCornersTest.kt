package com.hamster.image_healer

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import org.jetbrains.skia.Bitmap
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalComposeUiApi::class)
class WindowCornersTest {
    @Test
    fun onlyFloatingWindowHasTransparentCorners() {
        for (maximized in listOf(false, true)) {
            ImageComposeScene(480, 320) { App(isMaximized = maximized) }.use { scene ->
                scene.render().use { image ->
                    Bitmap.makeFromImage(image).use { pixels ->
                        val expectedAlpha = if (maximized) 255 else 0
                        for (x in listOf(0, pixels.width - 1)) {
                            for (y in listOf(0, pixels.height - 1)) {
                                assertEquals(expectedAlpha, pixels.getColor(x, y) ushr 24)
                            }
                        }
                        assertEquals(255, pixels.getColor(240, 0) ushr 24)
                    }
                }
            }
        }
    }
}
