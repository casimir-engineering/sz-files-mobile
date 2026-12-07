package com.intuition.szfiles.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties

// Dialogs, sheets and menus with the family look (DESIGN.md § 8): the `dialog` colour, flat, separated by the scrim;
// on e-ink a 2 dp black border instead of the scrim.

/** Scrim behind sheets and dialogs. */
@Composable
fun szScrim(): Color = LocalSz.current.let { if (it.eink) Color.Transparent else Color.Black.copy(alpha = if (it.dark) 0.56f else 0.32f) }

/** M3 AlertDialog with the `dialog` colour and the e-ink border. */
@Composable
fun SzAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
) {
    val sz = LocalSz.current
    val shape = RoundedCornerShape(28.dp)
    AlertDialog(
        onDismissRequest = onDismissRequest, confirmButton = confirmButton,
        modifier = if (sz.eink) modifier.border(2.dp, Color.Black, shape) else modifier,
        dismissButton = dismissButton, icon = icon, title = title, text = text, shape = shape,
        containerColor = sz.dialog, tonalElevation = 0.dp, properties = properties,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** M3 ModalBottomSheet with the `dialog` colour, the theme's scrim, max width 640 (centred on tablets). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SzSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    sheetGesturesEnabled: Boolean = true,
    dragHandle: (@Composable () -> Unit)? = { BottomSheetDefaults.DragHandle(width = 32.dp, height = 4.dp) },
    properties: ModalBottomSheetProperties = ModalBottomSheetProperties(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val sz = LocalSz.current
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = if (sz.eink) modifier.border(2.dp, Color.Black, shape) else modifier,
        sheetState = sheetState, sheetMaxWidth = 640.dp, sheetGesturesEnabled = sheetGesturesEnabled,
        shape = shape, containerColor = sz.dialog, tonalElevation = 0.dp, scrimColor = szScrim(),
        dragHandle = dragHandle, properties = properties, content = content,
    )
}

/** M3 DropdownMenu as a light card: `dialog` colour, 12 dp corners, small shadow (border on dark and e-ink). */
@Composable
fun SzMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    val sz = LocalSz.current
    DropdownMenu(
        expanded = expanded, onDismissRequest = onDismissRequest, modifier = modifier.widthIn(min = 180.dp), offset = offset,
        properties = properties, shape = RoundedCornerShape(12.dp), containerColor = sz.dialog,
        tonalElevation = 0.dp, shadowElevation = if (sz.eink) 0.dp else 3.dp,
        border = when {
            sz.eink -> BorderStroke(2.dp, Color.Black)
            sz.dark -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            else -> null
        },
        content = content,
    )
}

/** Centred message for a place with nothing to show (DESIGN.md § 22). */
@Composable
fun EmptyState(
    icon: ImageVector?,
    title: String,
    body: String? = null,
    action: String? = null,
    onAction: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
        Column(Modifier.widthIn(max = 320.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (icon != null) {
                val tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (LocalSz.current.eink) 1f else 0.6f)
                Icon(icon, null, Modifier.size(48.dp), tint = tint)
                Spacer(Modifier.height(16.dp))
            }
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
            if (body != null) {
                Spacer(Modifier.height(4.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            if (action != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

/** A group of rows on a tonal card (properties, settings): `surfaceContainerLow`, 16 corners; outlined on e-ink. */
@Composable
fun SzGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val sz = LocalSz.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.fillMaxWidth()
            .then(if (sz.eink) Modifier.border(1.dp, Color.Black, shape) else Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow, shape))
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.Top,
        content = content,
    )
}

/** Section title inside pages and sheets: `titleSmall` in the accent-free variant colour, 16 start. */
@Composable
fun SzSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

/** What the person calls this device in text: "tablet" on large screens, else "phone". */
val deviceNoun: String
    get() = if (com.intuition.szfiles.core.AppGraph.context.resources.configuration.smallestScreenWidthDp >= 600) "tablet" else "phone"
