package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun ReVeneraFavoriteIcon(
    favorited: Boolean,
    modifier: Modifier = Modifier,
    iconSize: Dp = 24.dp,
    contentDescription: String? = "收藏",
) {
    ReactionIcon(favorited, if (favorited) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
        MaterialTheme.colorScheme.tertiary, 0f, modifier.size(iconSize), contentDescription)
}

@Composable
fun ReVeneraLikeIcon(
    liked: Boolean,
    modifier: Modifier = Modifier,
    iconSize: Dp = 24.dp,
    contentDescription: String? = "点赞",
) {
    ReactionIcon(liked, if (liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
        MaterialTheme.colorScheme.primary, -16f, modifier.size(iconSize), contentDescription)
}

@Composable
fun ReVeneraReactionPop(active: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.reactionPop(active, 0f)) { content() }
}

// Both endpoints are at rest, including an initially selected item and a newly keyed book.
@Composable
private fun Modifier.reactionPop(active: Boolean, tilt: Float): Modifier {
    if (LocalReduceMotion.current) return this
    val phase = animateFloatAsState(if (active) 1f else 0f, spatialSpec(MotionPace.FAST), label = "Reaction")
    return graphicsLayer {
        val t = phase.value
        val pulse = 4f * t * (1f - t)
        scaleX = 1f + pulse * if (active) .26f else -.09f
        scaleY = scaleX
        rotationZ = if (active) tilt * pulse else 0f
    }
}

@Composable
private fun ReactionIcon(
    active: Boolean,
    image: ImageVector,
    accent: Color,
    tilt: Float,
    modifier: Modifier,
    description: String?,
) {
    val base = LocalContentColor.current
    val tint = accent.copy(alpha = base.alpha)
    if (LocalReduceMotion.current) {
        Icon(image, description, modifier, tint = if (active) tint else base)
        return
    }
    val phase = animateFloatAsState(if (active) 1f else 0f, effectsSpec(MotionPace.FAST), label = "Spark")
    // Draw outside the vector layer so neither its bounds nor its tilt affect the burst.
    val burst = modifier.drawBehind {
        val t = phase.value
        if (active && t > 0f && t < 1f) {
            val radius = size.minDimension * (.42f + .32f * t)
            repeat(8) { i ->
                rotate(i * 45f) {
                    drawCircle(tint, size.minDimension * .066f * (1f - t * t),
                        center - Offset(0f, radius), alpha = 4f * t * (1f - t))
                }
            }
        }
    }
    Icon(rememberVectorPainter(image), { lerp(base, tint, phase.value) }, description, burst.reactionPop(active, tilt))
}

@Composable
fun ReVeneraCountText(
    count: Int,
    modifier: Modifier = Modifier,
    prefix: String = "",
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
) {
    Row(modifier.clearAndSetSemantics { text = AnnotatedString("$prefix$count") }) {
        if (prefix.isNotEmpty()) Text(prefix, color = color, style = style, maxLines = 1)
        if (LocalReduceMotion.current) {
            Text(count.toString(), color = color, style = style, maxLines = 1)
            return@Row
        }
        val slide = spatialSpec<Float>(MotionPace.FAST)
        val fade = effectsSpec<Float>(MotionPace.FAST)
        val counter = updateTransition(count, label = "ReactionCount")
        val direction = if (counter.targetState > counter.currentState) 1f else -1f
        counter.AnimatedContent(
            modifier = Modifier.clipToBounds(),
            transitionSpec = { (fadeIn(fade) togetherWith fadeOut(fade)).using(null) },
        ) { value ->
            val offset = transition.animateFloat({ slide }, label = "DigitOffset") {
                when (it) {
                    EnterExitState.PreEnter -> direction
                    EnterExitState.Visible -> 0f
                    EnterExitState.PostExit -> -direction
                }
            }
            Text(value.toString(), Modifier.graphicsLayer { translationY = size.height * offset.value },
                color = color, style = style, maxLines = 1)
        }
    }
}
