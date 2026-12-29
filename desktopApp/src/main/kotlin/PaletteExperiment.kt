import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.cross.sync.clipboard.presentation.CategoryBar
import com.cross.sync.clipboard.presentation.CopiedDataList
import com.cross.sync.clipboard.presentation.model.CategoryStable
import com.cross.sync.clipboard.presentation.model.CopiedDataStable
import com.cross.sync.clipboard.presentation.ui.TopBar
import com.cross.sync.components.dragAndDrop.rememberDragAndDropState
import com.cross.sync.theme.AppColors
import com.cross.sync.theme.AppShapes
import com.cross.sync.theme.AppTheme
import com.cross.sync.theme.AppTypography
import com.cross.sync.theme.LocalAppColors
import com.cross.sync.theme.LocalAppShapes
import com.cross.sync.theme.LocalAppTypography
import com.cross.sync.theme.lightColors
import androidx.compose.ui.graphics.toArgb
import com.cross.sync.components.button.RoundedTextButton
import com.cross.sync.theme.darkColors

@OptIn(ExperimentalComposeUiApi::class)
fun paletteExperimentApplication() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "CrossSync · Palette Study",
        state = rememberWindowState(size = DpSize(1450.dp, 940.dp)),
    ) {
        CompositionLocalProvider(
            LocalAppColors provides lightColors,
            LocalAppShapes provides AppShapes(),
            LocalAppTypography provides AppTypography(),
        ) {
            MaterialTheme(colorScheme = lightColors.toMaterialColorScheme()) {
                PaletteExperimentScreen()
            }
        }
    }
}

@Composable
private fun PaletteExperimentScreen() {
    var dark by remember { mutableStateOf(false) }
    var colors by remember { mutableStateOf(lightColors.copy(
            primary = Color(0xFF3455DB),
            onPrimary = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFFE9EDFF),
            onSurfaceVariant = Color(0xFF3B4D83),
            background = Color(0xFFF5F7FF),
            outline = Color(0xFF7583A8),
        )) }
    var editorVersion by remember { mutableStateOf(0) }
    val defaults = if (dark) darkColors else lightColors

    Row(
        modifier = Modifier.fillMaxSize().background(defaults.background).padding(24.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("CrossSync colors", style = AppTheme.typography.semiBold28, color = defaults.onSurface)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RoundedTextButton(text = if (dark) "Light theme" else "Dark theme", onClick = {
                    dark = !dark
                    colors = if (dark) darkColors else lightColors
                    editorVersion++
                })
                RoundedTextButton(text = "Reset", onClick = {
                    colors = defaults
                    editorVersion++
                })
            }
            Text("Enter #RRGGBB or #AARRGGBB", color = defaults.onSurface)
            ColorField("primary", colors.primary, editorVersion) { colors = colors.copy(primary = it) }
            ColorField("onPrimary", colors.onPrimary, editorVersion) { colors = colors.copy(onPrimary = it) }
            ColorField("surface", colors.surface, editorVersion) { colors = colors.copy(surface = it) }
            ColorField("onSurface", colors.onSurface, editorVersion) { colors = colors.copy(onSurface = it) }
            ColorField("surfaceVariant", colors.surfaceVariant, editorVersion) { colors = colors.copy(surfaceVariant = it) }
            ColorField("onSurfaceVariant", colors.onSurfaceVariant, editorVersion) { colors = colors.copy(onSurfaceVariant = it) }
            ColorField("background", colors.background, editorVersion) { colors = colors.copy(background = it) }
            ColorField("outline", colors.outline, editorVersion) { colors = colors.copy(outline = it) }
            ColorField("redContainer", colors.redContainer, editorVersion) { colors = colors.copy(redContainer = it) }
            ColorField("onRedContainer", colors.onRedContainer, editorVersion) { colors = colors.copy(onRedContainer = it) }
        }
        PalettePanel(colors, Modifier.weight(2f).fillMaxHeight())
    }
}

@Composable
private fun ColorField(name: String, color: Color, editorVersion: Int, onColor: (Color) -> Unit) {
    var hex by remember(editorVersion) { mutableStateOf("#%08X".format(color.toArgb())) }
    var pickerOpen by remember(editorVersion) { mutableStateOf(false) }
    val digits = hex.removePrefix("#")
    val valid = (digits.length == 6 || digits.length == 8) &&
        digits.all { it in "0123456789abcdefABCDEF" }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = hex,
                onValueChange = { input ->
                    hex = input
                    val raw = input.removePrefix("#")
                    if (raw.all { it in "0123456789abcdefABCDEF" }) {
                        when (raw.length) {
                            6 -> onColor(Color(raw.toLong(16) or 0xFF000000L))
                            8 -> onColor(Color(raw.toLong(16)))
                        }
                    }
                },
                label = { Text(name) },
                isError = !valid,
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Surface(
                modifier = Modifier.padding(top = 8.dp).size(48.dp),
                onClick = { pickerOpen = !pickerOpen },
                shape = AppTheme.shapes.round12,
                color = color,
                border = BorderStroke(1.dp, AppTheme.colors.outline),
            ) {
                Box(Modifier.semantics { contentDescription = "Pick $name color" })
            }
        }
        if (pickerOpen) {
            ColorPicker(color) { picked ->
                hex = "#%08X".format(picked.toArgb())
                onColor(picked)
            }
        }
    }
}

@Composable
private fun ColorPicker(color: Color, onColor: (Color) -> Unit) {
    val hsb = java.awt.Color.RGBtoHSB(
        (color.toArgb() shr 16) and 255,
        (color.toArgb() shr 8) and 255,
        color.toArgb() and 255,
        null,
    )
    var hue by remember(hsb[0]) { mutableStateOf(hsb[0] * 360f) }
    var saturation by remember(hsb[1]) { mutableStateOf(hsb[1]) }
    var brightness by remember(hsb[2]) { mutableStateOf(hsb[2]) }
    fun publish() = onColor(Color.hsv(hue, saturation, brightness, color.alpha))

    Text("Hue")
    Slider(value = hue, onValueChange = { hue = it; publish() }, valueRange = 0f..360f)
    Text("Saturation")
    Slider(value = saturation, onValueChange = { saturation = it; publish() })
    Text("Brightness")
    Slider(value = brightness, onValueChange = { brightness = it; publish() })
    Text("Opacity")
    Slider(value = color.alpha, onValueChange = {
        onColor(Color.hsv(hue, saturation, brightness, it))
    })
}

@Composable
private fun PalettePanel(colors: AppColors, modifier: Modifier = Modifier) {
    val dragAndDropState = rememberDragAndDropState<CopiedDataStable>()
    val categories = remember { listOf(CategoryStable(id = 3, name = "Pinned")) }
    var selectedCategory by remember { mutableStateOf<CategoryStable?>(null) }
    var clipboardItems by remember {
        mutableStateOf<List<CopiedDataStable>>(
            listOf(
                CopiedDataStable.Text(
                    id = 401L,
                    text = "Design notes: one anchor color, with related tints for structure.",
                    applicationId = null,
                ),
                CopiedDataStable.Text(
                    id = 402L,
                    text = "Paste across devices with a single click.",
                    applicationId = null,
                ),
                CopiedDataStable.Text(
                    id = 403L,
                    text = "CrossSync keeps useful snippets close at hand.",
                    applicationId = null,
                ),
            ),
        )
    }
    var currentCopiedData by remember {
        mutableStateOf(clipboardItems.firstOrNull())
    }

    CompositionLocalProvider(
        LocalAppColors provides colors,
        LocalAppShapes provides AppShapes(),
        LocalAppTypography provides AppTypography(),
    ) {
        MaterialTheme(colorScheme = colors.toMaterialColorScheme()) {
            Surface(
                modifier = modifier,
                shape = AppTheme.shapes.round16,
                color = AppTheme.colors.background,
                border = BorderStroke(width = 1.dp, color = AppTheme.colors.outline),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TopBar(
                        onClose = null,
                        actionButtonSize = 26.dp,
                        logoSize = 26.dp,
                        contentPadding = 0.dp,
                        topPadding = 0.dp,
                    )

                    CategoryBar(
                        modifier = Modifier,
                        categories = categories,
                        selectedCategory = selectedCategory,
                        clearAll = {
                            clipboardItems = emptyList()
                            currentCopiedData = null
                        },
                        onSelect = { selectedCategory = it },
                        addCopiedDataToCategory = { _, _ -> },
                        dragAndDropState = dragAndDropState,
                        isLargeControls = false,
                        categoryActions = {},
                        showClearAllButton = true,
                        contentHorizontalPadding = 0.dp,
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        CopiedDataList(
                            copiedDataList = clipboardItems,
                            onPaste = { currentCopiedData = it },
                            currentCategory = selectedCategory,
                            onAddCopiedData = { currentCopiedData = it },
                            onDelete = {
                                clipboardItems = clipboardItems - it
                                if (currentCopiedData == it) {
                                    currentCopiedData = clipboardItems.firstOrNull()
                                }
                            },
                            currentCopiedData = currentCopiedData,
                            dragAndDropState = dragAndDropState,
                            hasMoreCopiedData = false,
                            onLoadMore = {},
                            contentHorizontalPadding = 0.dp,
                            bottomPadding = 0.dp,
                        )
                    }
                }
            }
        }
    }
}

private fun AppColors.toMaterialColorScheme(
    secondary: Color = onSurfaceVariant,
    onSecondary: Color = surface,
    tertiary: Color = primary,
    onTertiary: Color = onPrimary,
) = lightColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    secondary = secondary,
    onSecondary = onSecondary,
    tertiary = tertiary,
    onTertiary = onTertiary,
    background = background,
    onBackground = onSurface,
    surface = surface,
    onSurface = onSurface,
    surfaceVariant = surfaceVariant,
    onSurfaceVariant = onSurfaceVariant,
    outline = outline,
    outlineVariant = surfaceVariant,
    error = redContainer,
    onError = onRedContainer,
)
