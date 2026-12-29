@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.core.designsystem

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButtonSize
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth

@Composable
fun ReVeneraTagButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    emphasized: Boolean = false,
    italic: Boolean = false,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val haptics = LocalReVeneraHaptics.current
    val click = { haptics.tap(); onClick() }
    val colors = if (emphasized) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()
    val size = ButtonDefaults.ExtraSmallContainerHeight
    val shapes = ButtonDefaults.shapesFor(size)
    val style = if (emphasized) MaterialTheme.typography.labelMediumEmphasized else MaterialTheme.typography.labelMedium
    val padding = ButtonDefaults.ExtraSmallContentPadding
    val target = modifier.minimumInteractiveComponentSize().heightIn(min = size)
    val content: @Composable RowScope.() -> Unit = {
        Layout(content = {
            Text(
                label, style = style, fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (trailingIcon != null) Box { trailingIcon() }
        }) { children, constraints ->
            // A scrolling row has no finite remainder to distribute via weight.
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val arrow = children.getOrNull(1)?.measure(loose)
            val reserved = if (arrow == null) 0 else arrow.width + ButtonDefaults.ExtraSmallIconSpacing.roundToPx()
            val labelNode = children.first()
            val textWidth = if (loose.hasBoundedWidth) {
                (loose.maxWidth - reserved).coerceAtLeast(0)
            } else {
                labelNode.maxIntrinsicWidth(loose.maxHeight)
            }
            val text = labelNode.measure(loose.copy(maxWidth = textWidth))
            val width = constraints.constrainWidth(text.width + reserved)
            val height = constraints.constrainHeight(maxOf(text.height, arrow?.height ?: 0))
            layout(width, height) {
                text.placeRelative(0, (height - text.height) / 2)
                arrow?.placeRelative(width - arrow.width, (height - arrow.height) / 2)
            }
        }
    }
    if (onLongClick == null) {
        FilledTonalButton(
            onClick = click, modifier = target, enabled = enabled, shapes = shapes,
            colors = colors, contentPadding = padding, content = content,
        )
    } else {
        // Button owns a click recognizer. A long-press tag needs one recognizer for both actions.
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        Surface(
            modifier = target,
            shape = if (pressed && !LocalReduceMotion.current) shapes.pressedShape else shapes.shape,
            color = if (enabled) colors.containerColor else colors.disabledContainerColor,
            contentColor = if (enabled) colors.contentColor else colors.disabledContentColor,
        ) {
            Row(
                Modifier.combinedClickable(
                    interactionSource = source, enabled = enabled, role = Role.Button,
                    hapticFeedbackEnabled = false, onClick = click,
                    onLongClick = { haptics.longPress(); onLongClick() },
                ).padding(padding),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

@Composable
fun ReVeneraFilterToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showCheck: Boolean = true,
) {
    val haptics = LocalReVeneraHaptics.current
    FilledTonalToggleButton(
        checked = checked,
        onCheckedChange = { haptics.select(); onCheckedChange(it) },
        modifier = modifier, enabled = enabled, buttonSize = ToggleButtonSize.ExtraSmall,
        icon = if (showCheck && checked) {
            { Icon(Icons.Filled.Check, null, Modifier.size(ButtonDefaults.ExtraSmallIconSize)) }
        } else null,
    ) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
