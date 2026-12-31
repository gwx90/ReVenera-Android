@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow

@Composable
fun ReVeneraSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val haptics = LocalReVeneraHaptics.current
    Switch(
        checked = checked, modifier = modifier, enabled = enabled,
        onCheckedChange = onCheckedChange?.let { change ->
            { value ->
                if (value != checked) haptics.select()
                change(value)
            }
        },
        thumbContent = if (checked) {
            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }
        } else null,
    )
}

@Composable
fun ReVeneraTopBar(
    title: String,
    subtitle: String? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    MediumFlexibleTopAppBar(
        title = {
            // Preserve the two native title sizes as the bar collapses.
            Text(title, fontWeight = MaterialTheme.typography.titleLargeEmphasized.fontWeight,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        subtitle = subtitle?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            val haptics = LocalReVeneraHaptics.current
            if (onBack != null) IconButton(onClick = { haptics.tap(); onBack() }, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
        },
        actions = actions,
    )
}

@Composable
fun ReVeneraListItem(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    supporting: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val shapes = ListItemDefaults.segmentedShapes(index, count)
    val colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    val spaced = if (index == 0) modifier else modifier.padding(top = ReVeneraRadii.SettingsGroupGap)
    if (onClick == null) {
        SegmentedListItem(
            shapes = shapes, modifier = spaced, colors = colors,
            leadingContent = leading, supportingContent = supporting, trailingContent = trailing, content = content,
        )
    } else {
        val haptics = LocalReVeneraHaptics.current
        SegmentedListItem(
            selected = selected, onClick = { haptics.tap(); onClick() }, shapes = shapes, modifier = spaced, colors = colors,
            leadingContent = leading, supportingContent = supporting, trailingContent = trailing, content = content,
        )
    }
}

@Composable
fun <T : Any> ReVeneraButtonGroup(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val haptics = LocalReVeneraHaptics.current
    ButtonGroup(
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it, enabled = enabled) },
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        // Material 3 measures the overflow button with the remaining width but inherits
        // the group's minimum. Keep the caller's width outside that measurement.
        modifier = modifier.wrapContentWidth(Alignment.Start),
    ) {
        options.forEachIndexed { index, option ->
            customItem(
                buttonGroupContent = {
                    val shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = selected == option,
                        onCheckedChange = { checked ->
                            if (checked && selected != option) {
                                haptics.select()
                                onSelect(option)
                            }
                        },
                        shapes = shapes, enabled = enabled,
                    ) { Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                },
                menuContent = { state ->
                    ReVeneraMenuOption(
                        text = label(option), selected = selected == option, enabled = enabled,
                        onClick = { state.dismiss(); if (selected != option) onSelect(option) },
                    )
                },
            )
        }
    }
}

@Composable
fun ReVeneraSplitButton(
    label: String,
    onClick: () -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    menuContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val haptics = LocalReVeneraHaptics.current
    SplitButtonLayout(
        modifier = modifier,
        leadingButton = {
            SplitButtonDefaults.LeadingButton(onClick = { haptics.tap(); onClick() }, enabled = enabled) {
                Text(label, style = MaterialTheme.typography.labelLargeEmphasized)
            }
        },
        trailingButton = {
            Box {
                SplitButtonDefaults.TrailingButton(
                    checked = expanded, enabled = enabled, onCheckedChange = { haptics.tap(); onExpandedChange(it) },
                ) {
                    val angle = animateFloatAsState(if (expanded) 180f else 0f, spatialSpec(MotionPace.FAST))
                    Icon(
                        Icons.Filled.KeyboardArrowDown, "更多操作",
                        Modifier.size(SplitButtonDefaults.TrailingIconSize).graphicsLayer { rotationZ = angle.value },
                    )
                }
                if (menuContent != null) ReVeneraMenu(expanded, { onExpandedChange(false) }, menuContent)
            }
        },
    )
}

@Composable
fun ReVeneraMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Keep the offset when the popup closes. Only the group's content scrolls inside its rounded surface.
    val scroll = rememberScrollState()
    DropdownMenuPopup(expanded = expanded, onDismissRequest = onDismissRequest) {
        DropdownMenuGroup(
            shapes = MenuDefaults.groupShapes(),
            modifier = Modifier.verticalScroll(scroll),
            content = content,
        )
    }
}

@Composable
fun ReVeneraMenuOption(text: String, selected: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    val haptics = LocalReVeneraHaptics.current
    SelectableDropdownMenuItem(
        selected = selected, enabled = enabled, shapes = MenuDefaults.itemShapes(), text = { Text(text) },
        onClick = {
            if (!selected) haptics.select()
            onClick()
        },
    )
}

/** A command can change shape on press without being announced as a selection. */
@Composable
fun ReVeneraMenuAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    shape: Shape = MenuDefaults.standaloneItemShape,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val haptics = LocalReVeneraHaptics.current
    val pressed = remember { mutableStateOf(false) }
    val feedback = if (!enabled || LocalReduceMotion.current) Modifier else Modifier.pointerInput(Unit) {
        observePress { pressed.value = it }
    }
    DropdownMenuItem(
        onClick = { haptics.tap(); onClick() }, text = { Text(text) }, enabled = enabled, leadingIcon = leadingIcon,
        modifier = feedback, shape = if (pressed.value) MenuDefaults.selectedItemShape else shape,
    )
}
