package com.hamster.image_healer.component.parameter

import androidx.compose.ui.unit.dp
import sv.lib.squircleshape.CornerSmoothing
import sv.lib.squircleshape.SquircleShape

val squircleShape = SquircleShape(
    radius = 16.dp,
    smoothing = CornerSmoothing.Medium
)

val squircleShapeSmall = SquircleShape(
    radius = 12.dp,
    smoothing = CornerSmoothing.Medium
)