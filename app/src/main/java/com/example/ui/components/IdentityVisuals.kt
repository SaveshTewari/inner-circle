package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Geometric emblem of two interlocking circular outlines representing a trusted inner circle.
 * Drawn directly with Canvas (zero gradients, zero raster bloat).
 */
@Composable
fun InnerCircleMark(
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    description: String? = "Inner Circle interlocking circles emblem",
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)

    Canvas(
        modifier = modifier
            .size(size)
            .let { base ->
                if (description != null) {
                    base.semantics { contentDescription = description }
                } else {
                    base
                }
            },
    ) {
        val strokeWidth = this.size.minDimension * 0.068f
        val radius = this.size.minDimension * 0.28f
        val centerY = this.size.height / 2f
        val offsetX = radius * 0.56f
        val leftCenter = Offset(this.size.width / 2f - offsetX, centerY)
        val rightCenter = Offset(this.size.width / 2f + offsetX, centerY)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)

        drawCircle(
            color = primaryColor,
            radius = radius,
            center = leftCenter,
            style = stroke,
        )
        drawCircle(
            color = secondaryColor,
            radius = radius,
            center = rightCenter,
            style = stroke,
        )
        // Top-right weave segment of left circle over right circle
        drawArc(
            color = primaryColor,
            startAngle = -65f,
            sweepAngle = 55f,
            useCenter = false,
            topLeft = Offset(leftCenter.x - radius, leftCenter.y - radius),
            size = Size(radius * 2f, radius * 2f),
            style = stroke,
        )
    }
}

@Composable
fun InitialsAvatar(
    initials: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    isSandbox: Boolean = false,
) {
    val bgColor = if (isSandbox) {
        MaterialTheme.colorScheme.surfaceVariant
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val borderColor = if (isSandbox) {
        MaterialTheme.colorScheme.outline
    } else {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    }
    val textColor = if (isSandbox) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bgColor)
            .border(width = 1.dp, color = borderColor, shape = CircleShape),
    ) {
        Text(
            text = initials.take(2).uppercase(),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = textColor,
        )
    }
}
