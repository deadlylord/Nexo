package com.stree.nexo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Minimize
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Splitscreen
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.stree.nexo.data.Haptics
import com.stree.nexo.data.ItemType
import com.stree.nexo.data.Prefs
import com.stree.nexo.data.SearchItem
import com.stree.nexo.floating.FloatingAppEntry
import com.stree.nexo.ui.theme.visualSpec

private enum class MenuPickerTarget {
    NONE,
    ADD_FLOATING,
    SPLIT_FIRST,
    SPLIT_SECOND
}

@Composable
fun FloatingWindowMenuContent(
    entries: List<FloatingAppEntry>,
    availableApps: List<SearchItem>,
    initialSplitMode: Boolean = false,
    onMinimizeApp: (String) -> Unit,
    onMinimizeAll: () -> Unit,
    onFocusApp: (FloatingAppEntry) -> Unit,
    onMaximizeApp: (String) -> Unit,
    onSplitScreen: (firstPackage: String, secondPackage: String?) -> Unit,
    onRemoveApp: (String) -> Unit,
    onClearAll: () -> Unit,
    onAddApp: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val themeRevision = Prefs.themeRevision
    val style = remember(themeRevision) { Prefs.panelStyle(context) }
    val spec = remember(style, themeRevision) { style.visualSpec(context, light = false) }
    val shape = RoundedCornerShape(28.dp)

    var selectedPkg by remember { mutableStateOf(entries.firstOrNull()?.packageName) }
    var splitFirstPkg by remember { mutableStateOf(entries.getOrNull(0)?.packageName) }
    var splitSecondPkg by remember { mutableStateOf(entries.getOrNull(1)?.packageName) }
    var pickerTarget by remember {
        mutableStateOf(
            when {
                initialSplitMode && entries.isNotEmpty() -> MenuPickerTarget.SPLIT_SECOND
                initialSplitMode -> MenuPickerTarget.SPLIT_FIRST
                entries.isEmpty() -> MenuPickerTarget.SPLIT_FIRST
                else -> MenuPickerTarget.NONE
            }
        )
    }
    var pickerQuery by remember { mutableStateOf("") }

    LaunchedEffect(entries) {
        if (selectedPkg == null || entries.none { it.packageName == selectedPkg }) {
            selectedPkg = entries.firstOrNull()?.packageName
        }
        if (splitFirstPkg == null) {
            splitFirstPkg = entries.getOrNull(0)?.packageName
        }
        if (splitSecondPkg == null) {
            splitSecondPkg = entries.firstOrNull { it.packageName != splitFirstPkg }?.packageName
        }
    }

    val selectedEntry = entries.firstOrNull { it.packageName == selectedPkg } ?: entries.firstOrNull()
    val appTitleByPkg = remember(availableApps, entries) {
        buildMap {
            availableApps.forEach { app ->
                val pkg = app.packageName
                if (!pkg.isNullOrBlank()) put(pkg, app.title)
            }
            entries.forEach { putIfAbsent(it.packageName, it.label) }
        }
    }
    val trackedPackages = remember(entries) { entries.map { it.packageName }.toSet() }
    val filteredApps = remember(availableApps, pickerQuery, trackedPackages, pickerTarget, splitFirstPkg, splitSecondPkg) {
        val q = pickerQuery.trim()
        availableApps
            .filter { it.type == ItemType.APP && !it.packageName.isNullOrBlank() }
            .filter { app ->
                val pkg = app.packageName
                when (pickerTarget) {
                    MenuPickerTarget.ADD_FLOATING -> pkg !in trackedPackages
                    MenuPickerTarget.SPLIT_FIRST -> pkg != splitSecondPkg
                    MenuPickerTarget.SPLIT_SECOND -> pkg != splitFirstPkg
                    MenuPickerTarget.NONE -> false
                }
            }
            .filter { q.isEmpty() || it.title.contains(q, ignoreCase = true) }
            .take(40)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .border(1.2.dp, spec.borderBrush, shape),
        shape = shape,
        color = spec.surface.copy(alpha = 0.94f),
        shadowElevation = 18.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(spec.sheenBrush)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Encabezado
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(spec.primary.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.PictureInPictureAlt,
                        contentDescription = null,
                        tint = spec.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Ventanas y división",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = spec.onSurface
                        )
                        if (entries.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = spec.primary.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = "${entries.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = spec.primary,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = "Burbujas activas y pantalla dividida nativa",
                        style = MaterialTheme.typography.labelSmall,
                        color = spec.onSurfaceVariant
                    )
                }
                if (entries.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            Haptics.perform(context)
                            onMinimizeAll()
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Minimize,
                            contentDescription = "Minimizar todas a burbuja",
                            tint = spec.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            Haptics.perform(context, strong = true)
                            onClearAll()
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = "Cerrar burbujas",
                            tint = Color(0xFFFB7185),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Cerrar menú",
                        tint = spec.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // 2. Carrusel de burbujas/apps activas o minimizadas + "+ Flotante"
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(
                    items = entries,
                    key = { it.packageName },
                    contentType = { "floating_entry" }
                ) { entry ->
                    val isSelected = entry.packageName == selectedEntry?.packageName
                    FloatingAppChipCard(
                        entry = entry,
                        selected = isSelected,
                        accent = spec.primary,
                        surfaceColor = spec.surfaceVariant.copy(alpha = if (isSelected) 0.85f else 0.48f),
                        textColor = spec.onSurface,
                        mutedColor = spec.onSurfaceVariant,
                        onSelect = {
                            Haptics.perform(context)
                            selectedPkg = entry.packageName
                            splitFirstPkg = entry.packageName
                            if (splitSecondPkg == entry.packageName) {
                                splitSecondPkg = entries.firstOrNull { it.packageName != entry.packageName }?.packageName
                            }
                        },
                        onRemove = {
                            Haptics.perform(context)
                            onRemoveApp(entry.packageName)
                        }
                    )
                }
                item(key = "add_floating_app", contentType = "add_floating") {
                    val adding = pickerTarget == MenuPickerTarget.ADD_FLOATING
                    Surface(
                        onClick = {
                            Haptics.perform(context)
                            pickerQuery = ""
                            pickerTarget = if (adding) MenuPickerTarget.NONE else MenuPickerTarget.ADD_FLOATING
                        },
                        shape = RoundedCornerShape(16.dp),
                        color = if (adding) spec.primary.copy(alpha = 0.24f) else spec.primary.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, spec.primary.copy(alpha = 0.45f))
                    ) {
                        Column(
                            modifier = Modifier
                                .width(78.dp)
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = "Abrir app flotante",
                                tint = spec.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = "Flotante",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = spec.primary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // 3. Acciones rápidas para la burbuja/ventana seleccionada
            if (selectedEntry != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    WindowActionPill(
                        icon = Icons.Filled.Minimize,
                        label = "Burbuja",
                        tint = spec.primary,
                        textColor = spec.onSurface,
                        bgColor = spec.surfaceVariant.copy(alpha = 0.58f),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            Haptics.perform(context)
                            onMinimizeApp(selectedEntry.packageName)
                        }
                    )
                    WindowActionPill(
                        icon = Icons.AutoMirrored.Filled.OpenInNew,
                        label = if (selectedEntry.minimized) "Reabrir" else "Enfocar",
                        tint = Color(0xFF34D399),
                        textColor = spec.onSurface,
                        bgColor = spec.surfaceVariant.copy(alpha = 0.58f),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            Haptics.perform(context)
                            onFocusApp(selectedEntry)
                        }
                    )
                    WindowActionPill(
                        icon = Icons.Filled.Fullscreen,
                        label = "Maximizar",
                        tint = spec.onSurface,
                        textColor = spec.onSurface,
                        bgColor = spec.surfaceVariant.copy(alpha = 0.58f),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            Haptics.perform(context)
                            onMaximizeApp(selectedEntry.packageName)
                        }
                    )
                    WindowActionPill(
                        icon = Icons.Filled.Close,
                        label = "Cerrar",
                        tint = Color(0xFFFB7185),
                        textColor = spec.onSurface,
                        bgColor = spec.surfaceVariant.copy(alpha = 0.58f),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            Haptics.perform(context, strong = true)
                            onRemoveApp(selectedEntry.packageName)
                        }
                    )
                }
            }

            HorizontalDivider(thickness = 0.6.dp, color = spec.outlineVariant.copy(alpha = 0.3f))

            // 4. Pantalla dividida nativa del sistema (únicamente 2 apps nativas, sin layouts freeform)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Splitscreen,
                        contentDescription = null,
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "PANTALLA DIVIDIDA NATIVA",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        color = spec.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    if (splitFirstPkg != null && splitSecondPkg != null) {
                        IconButton(
                            onClick = {
                                Haptics.perform(context)
                                val first = splitFirstPkg
                                splitFirstPkg = splitSecondPkg
                                splitSecondPkg = first
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SwapHoriz,
                                contentDescription = "Intercambiar apps",
                                tint = spec.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SplitSlotCard(
                        slotLabel = "App 1 · Arriba",
                        packageName = splitFirstPkg,
                        appTitle = splitFirstPkg?.let { appTitleByPkg[it] ?: it },
                        active = pickerTarget == MenuPickerTarget.SPLIT_FIRST,
                        accent = spec.primary,
                        cardBg = spec.surfaceVariant.copy(alpha = 0.52f),
                        textColor = spec.onSurface,
                        mutedColor = spec.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            Haptics.perform(context)
                            pickerQuery = ""
                            pickerTarget = if (pickerTarget == MenuPickerTarget.SPLIT_FIRST) {
                                MenuPickerTarget.NONE
                            } else {
                                MenuPickerTarget.SPLIT_FIRST
                            }
                        }
                    )
                    SplitSlotCard(
                        slotLabel = "App 2 · Abajo",
                        packageName = splitSecondPkg,
                        appTitle = splitSecondPkg?.let { appTitleByPkg[it] ?: it },
                        active = pickerTarget == MenuPickerTarget.SPLIT_SECOND,
                        accent = Color(0xFF38BDF8),
                        cardBg = spec.surfaceVariant.copy(alpha = 0.52f),
                        textColor = spec.onSurface,
                        mutedColor = spec.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            Haptics.perform(context)
                            pickerQuery = ""
                            pickerTarget = if (pickerTarget == MenuPickerTarget.SPLIT_SECOND) {
                                MenuPickerTarget.NONE
                            } else {
                                MenuPickerTarget.SPLIT_SECOND
                            }
                        }
                    )
                }

                val canLaunchPair = !splitFirstPkg.isNullOrBlank() &&
                    !splitSecondPkg.isNullOrBlank() &&
                    splitFirstPkg != splitSecondPkg
                val canLaunchSingle = !splitFirstPkg.isNullOrBlank()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        onClick = {
                            val first = splitFirstPkg
                            val second = splitSecondPkg
                            if (!first.isNullOrBlank() && !second.isNullOrBlank() && first != second) {
                                Haptics.perform(context, strong = true)
                                onSplitScreen(first, second)
                            } else if (!first.isNullOrBlank()) {
                                Haptics.perform(context)
                                pickerQuery = ""
                                pickerTarget = MenuPickerTarget.SPLIT_SECOND
                            } else {
                                Haptics.perform(context)
                                pickerQuery = ""
                                pickerTarget = MenuPickerTarget.SPLIT_FIRST
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        color = if (canLaunchPair) spec.primary else spec.primary.copy(alpha = 0.22f),
                        border = if (canLaunchPair) null else BorderStroke(1.dp, spec.primary.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Splitscreen,
                                contentDescription = null,
                                tint = if (canLaunchPair) spec.onPrimary else spec.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = when {
                                    canLaunchPair -> "Abrir en pantalla dividida"
                                    canLaunchSingle -> "Elegir 2ª app para dividir"
                                    else -> "Elegir apps para dividir"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (canLaunchPair) spec.onPrimary else spec.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (canLaunchSingle && !canLaunchPair) {
                        Surface(
                            onClick = {
                                val first = splitFirstPkg ?: return@Surface
                                Haptics.perform(context)
                                onSplitScreen(first, null)
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = spec.surfaceVariant.copy(alpha = 0.58f),
                            border = BorderStroke(0.8.dp, spec.outlineVariant.copy(alpha = 0.35f))
                        ) {
                            Text(
                                text = "Dividir ya",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = spec.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp)
                            )
                        }
                    }
                }
            }

            // 5. Selector rápido inline de aplicaciones
            AnimatedVisibility(visible = pickerTarget != MenuPickerTarget.NONE) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(spec.surfaceVariant.copy(alpha = 0.42f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = when (pickerTarget) {
                                MenuPickerTarget.SPLIT_FIRST -> "Elige la 1ª app (parte superior)"
                                MenuPickerTarget.SPLIT_SECOND -> "Elige la 2ª app (parte inferior)"
                                MenuPickerTarget.ADD_FLOATING -> "Abrir una app en ventana flotante"
                                MenuPickerTarget.NONE -> ""
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = spec.primary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                pickerTarget = MenuPickerTarget.NONE
                                pickerQuery = ""
                            },
                            modifier = Modifier.size(26.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Cerrar selector",
                                tint = spec.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = spec.surface.copy(alpha = 0.72f),
                        border = BorderStroke(0.8.dp, spec.outlineVariant.copy(alpha = 0.32f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = null,
                                tint = spec.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Box(Modifier.weight(1f)) {
                                if (pickerQuery.isEmpty()) {
                                    Text(
                                        text = "Filtrar aplicaciones…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = spec.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                }
                                BasicTextField(
                                    value = pickerQuery,
                                    onValueChange = { pickerQuery = it },
                                    singleLine = true,
                                    textStyle = TextStyle(color = spec.onSurface, fontSize = 13.sp),
                                    cursorBrush = SolidColor(spec.primary),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (pickerQuery.isNotEmpty()) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Limpiar",
                                    tint = spec.onSurfaceVariant,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { pickerQuery = "" }
                                )
                            }
                        }
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 210.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(
                            items = filteredApps,
                            key = { it.id },
                            contentType = { "picker_app" }
                        ) { app ->
                            val pkg = app.packageName ?: return@items
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        Haptics.perform(context)
                                        when (pickerTarget) {
                                            MenuPickerTarget.SPLIT_FIRST -> {
                                                splitFirstPkg = pkg
                                                pickerQuery = ""
                                                pickerTarget = if (splitSecondPkg.isNullOrBlank()) {
                                                    MenuPickerTarget.SPLIT_SECOND
                                                } else {
                                                    MenuPickerTarget.NONE
                                                }
                                            }
                                            MenuPickerTarget.SPLIT_SECOND -> {
                                                splitSecondPkg = pkg
                                                pickerQuery = ""
                                                pickerTarget = MenuPickerTarget.NONE
                                            }
                                            MenuPickerTarget.ADD_FLOATING -> {
                                                pickerQuery = ""
                                                pickerTarget = MenuPickerTarget.NONE
                                                onAddApp(pkg)
                                            }
                                            MenuPickerTarget.NONE -> Unit
                                        }
                                    }
                                    .padding(vertical = 6.dp, horizontal = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                AppPackageIcon(packageName = pkg, sizeDp = 38)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = app.title,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = spec.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SplitSlotCard(
    slotLabel: String,
    packageName: String?,
    appTitle: String?,
    active: Boolean,
    accent: Color,
    cardBg: Color,
    textColor: Color,
    mutedColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = if (active) accent.copy(alpha = 0.18f) else cardBg,
        border = BorderStroke(
            width = if (active) 1.3.dp else 0.8.dp,
            color = if (active) accent else mutedColor.copy(alpha = 0.24f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!packageName.isNullOrBlank()) {
                AppPackageIcon(packageName = packageName, sizeDp = 32)
            } else {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = slotLabel,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = slotLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = if (active) accent else mutedColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = appTitle ?: "Elegir app",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun FloatingAppChipCard(
    entry: FloatingAppEntry,
    selected: Boolean,
    accent: Color,
    surfaceColor: Color,
    textColor: Color,
    mutedColor: Color,
    onSelect: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(16.dp),
        color = surfaceColor,
        border = BorderStroke(
            width = if (selected) 1.4.dp else 0.8.dp,
            color = if (selected) accent else mutedColor.copy(alpha = 0.22f)
        )
    ) {
        Column(
            modifier = Modifier
                .width(98.dp)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (entry.minimized) "Burbuja" else "Activa",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    fontWeight = FontWeight.Medium,
                    color = if (entry.minimized) mutedColor else Color(0xFF34D399)
                )
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Quitar ${entry.label}",
                    tint = mutedColor,
                    modifier = Modifier
                        .size(14.dp)
                        .clickable(onClick = onRemove)
                )
            }
            AppPackageIcon(packageName = entry.packageName, sizeDp = 34)
            Text(
                text = entry.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun WindowActionPill(
    icon: ImageVector,
    label: String,
    tint: Color,
    textColor: Color,
    bgColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = bgColor
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                fontWeight = FontWeight.Medium,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AppPackageIcon(packageName: String, sizeDp: Int) {
    val context = LocalContext.current
    val bitmap = remember(packageName) {
        runCatching {
            context.packageManager.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(RoundedCornerShape(10.dp))
        )
    } else {
        Box(
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.14f))
        )
    }
}
