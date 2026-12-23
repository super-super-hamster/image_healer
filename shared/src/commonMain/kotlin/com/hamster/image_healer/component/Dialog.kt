package com.hamster.image_healer.component

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog as ComposeDialog
import androidx.compose.ui.window.DialogProperties
import com.hamster.image_healer.component.parameter.card_hex
import com.hamster.image_healer.component.parameter.squircleShape

private val LocalDialogCount = staticCompositionLocalOf<MutableIntState?> { null }

@Composable
fun DialogHost(
    modifier: Modifier = Modifier,
    blurRadius: Int = 8,
    dimAmount: Float = 0f,
    content: @Composable () -> Unit
) {
    val count = remember { mutableIntStateOf(0) }
    val visible = count.intValue > 0
    val animatedRadius by animateDpAsState(
        targetValue = if (visible) blurRadius.dp else 0.dp,
        animationSpec = tween(100),
        label = "DialogBlur"
    )

    CompositionLocalProvider(LocalDialogCount provides count) {
        Box(modifier.fillMaxSize()) {
            BlurEffect(
                blurRadius = animatedRadius,
                blurDimAmount = dimAmount,
                fallbackDimAmount = if (visible) dimAmount else 0f,
                content = content
            )
        }
    }
}

@Composable
fun Dialog(
    visible: MutableState<Boolean>,
    modifier: Modifier = Modifier,
    onDismissRequest: () -> Unit = { visible.value = false },
    content: @Composable () -> Unit
) {
    Dialog(visible.value, onDismissRequest, modifier, content)
}

@Composable
fun Dialog(
    visible: Boolean = true,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    if (!visible) return

    val count = LocalDialogCount.current
    if (count != null) {
        DisposableEffect(count) {
            count.intValue++
            onDispose { count.intValue-- }
        }
    }

    ComposeDialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            scrimColor = if (count == null) Color.Black.copy(alpha = 0.2f) else Color.Transparent
        )
    ) {
        Card(
            modifier = modifier,
            shape = squircleShape,
            border = BorderStroke(2.dp, Color.LightGray),
            colors = CardDefaults.cardColors(containerColor = Color(card_hex)),
            elevation = CardDefaults.cardElevation(defaultElevation = 16.dp)
        ) {
            content()
        }
    }
}

