package app.inkmode.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import app.inkmode.Area
import app.inkmode.BookFolder
import app.inkmode.BuildConfig
import app.inkmode.Orientation
import app.inkmode.R
import app.inkmode.TapZone
import app.inkmode.TapZones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A screen of the library side: back arrow, title, scrolling content. */
@Composable
private fun PlainScreen(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPalette.current
    Column(
        Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            // Outside the scroll: the text stops above the gesture handle instead of running under it.
            .navigationBarsPadding(),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(Glyph.BACK, stringResource(R.string.nav_back), onBack)
            Spacer(Modifier.width(8.dp))
            Text(title, style = Type.serif(TextSize.Screen, FontWeight.Medium), maxLines = 2)
        }
        val scroll = rememberScrollState()
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .fadingEdges(scroll)
                .verticalScroll(scroll)
                .padding(bottom = 24.dp),
            content = content,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 6.dp),
        style = Type.sans(14.sp, FontWeight.SemiBold, LocalPalette.current.muted),
    )
}

@Composable
private fun SwitchRow(title: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.sans(17.sp))
            if (hint != null) Text(hint, style = Type.sans(15.sp, color = palette.muted))
        }
        Spacer(Modifier.width(16.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.background,
                checkedTrackColor = palette.text,
                checkedBorderColor = palette.text,
                uncheckedThumbColor = palette.muted,
                uncheckedTrackColor = palette.background,
                uncheckedBorderColor = palette.muted,
            ),
        )
    }
}

@Composable
private fun ActionRow(title: String, hint: String? = null, onClick: (() -> Unit)?) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(start = 24.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.sans(TextSize.Body))
            if (hint != null) Text(hint, style = Type.sans(TextSize.Secondary, color = palette.muted))
        }
        // A row that opens something says so; a row that only informs has no mark.
        if (onClick != null) {
            Spacer(Modifier.width(12.dp))
            GlyphIcon(Glyph.CHEVRON, palette.muted)
        }
    }
}

/** The same choice as "Aa → Screen" in the reading menu: one setting, two places to change it. */
@Composable
private fun OrientationRow(orientation: Orientation, onChange: (Orientation) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.settings_orientation), style = Type.sans(17.sp))
        Text(stringResource(R.string.settings_orientation_hint), style = Type.sans(15.sp, color = LocalPalette.current.muted))
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (option in Orientation.entries) {
                OrientationChoice(option, orientation) { onChange(option) }
            }
        }
    }
}

/**
 * Where taps turn pages and open the menu: both layouts in miniature, the upright screen and the
 * sideways one; a tap on either opens the editor turned that way.
 */
@Composable
private fun TapZonesRow(zones: TapZones, onEdit: (wide: Boolean) -> Unit) {
    val palette = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.settings_zones), style = Type.sans(17.sp))
        Text(stringResource(R.string.settings_zones_hint), style = Type.sans(15.sp, color = palette.muted))
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (wide in listOf(false, true)) {
                val description = stringResource(if (wide) R.string.settings_zones_sideways else R.string.settings_zones_upright)
                val editLabel = stringResource(R.string.settings_zones_edit)
                ZonesPicture(
                    zones.of(wide),
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClickLabel = editLabel) { onEdit(wide) }
                        .semantics { contentDescription = description }
                        .padding(4.dp)
                        .size(width = if (wide) 150.dp else 78.dp, height = if (wide) 78.dp else 150.dp),
                )
            }
        }
    }
}

/** The page in miniature, its zones shaded in their colours as the reading page shows them at the start. */
@Composable
internal fun ZonesPicture(zones: List<TapZone>, modifier: Modifier) {
    val palette = LocalPalette.current
    Canvas(modifier) {
        val radius = CornerRadius(8.dp.toPx())
        val clip = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), radius)) }
        clipPath(clip) {
            for (zone in zones) {
                val area = zone.area
                val topLeft = Offset(area.left * size.width, area.top * size.height)
                val zoneSize = Size(area.width * size.width, area.height * size.height)
                val tint = Color(zone.action.tint)
                drawRoundRect(tint.copy(alpha = 0.3f), topLeft, zoneSize, CornerRadius(4.dp.toPx()))
                drawRoundRect(tint, topLeft, zoneSize, CornerRadius(4.dp.toPx()), Stroke(1.dp.toPx()))
            }
        }
        drawRoundRect(palette.line, cornerRadius = radius, style = Stroke(1.dp.toPx()))
    }
}

@Composable
fun SettingsScreen(
    volumeKeys: Boolean,
    onVolumeKeys: (Boolean) -> Unit,
    volumeUpForward: Boolean,
    onSetUpButtons: () -> Unit,
    keysOnly: Boolean,
    onKeysOnly: (Boolean) -> Unit,
    swipeTurns: Boolean,
    onSwipeTurns: (Boolean) -> Unit,
    tapZones: TapZones,
    onEditTapZones: (wide: Boolean) -> Unit,
    hasSilencePermission: Boolean,
    askOnEntry: Boolean,
    onAskOnEntry: (Boolean) -> Unit,
    onOpenSilenceSettings: () -> Unit,
    orientation: Orientation,
    onOrientation: (Orientation) -> Unit,
    folders: List<BookFolder>,
    onAddFolder: () -> Unit,
    onRemoveFolder: (BookFolder) -> Unit,
    onShareLog: () -> Unit,
    /** Null where Play cannot take money: then there is no row at all. */
    onAbout: () -> Unit,
    onBack: () -> Unit,
) {
    val palette = LocalPalette.current
    PlainScreen(stringResource(R.string.settings_title), onBack) {
        SectionTitle(stringResource(R.string.settings_reading))
        TapZonesRow(tapZones, onEditTapZones)
        SwitchRow(
            stringResource(R.string.settings_volume_keys),
            stringResource(if (volumeUpForward) R.string.settings_volume_keys_hint_up else R.string.settings_volume_keys_hint),
            volumeKeys,
            onVolumeKeys,
        )
        // Which one goes forward, and the way back after "not working" in the intro.
        ActionRow(stringResource(R.string.settings_buttons_setup), stringResource(R.string.settings_buttons_setup_hint), onSetUpButtons)
        // Only with the keys turning pages: without them the page would have no controls at all.
        if (volumeKeys) {
            SwitchRow(stringResource(R.string.settings_keys_only), stringResource(R.string.settings_keys_only_hint), keysOnly, onKeysOnly)
        }
        SwitchRow(stringResource(R.string.settings_swipe_turns), stringResource(R.string.settings_swipe_turns_hint), swipeTurns, onSwipeTurns)
        OrientationRow(orientation, onOrientation)

        SectionTitle(stringResource(R.string.settings_folders))
        Text(
            stringResource(R.string.settings_folders_hint),
            Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            style = Type.sans(TextSize.Secondary, color = palette.textSoft),
        )
        for (folder in folders) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(folder.name, Modifier.weight(1f), style = Type.sans(17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                GlyphButton(Glyph.CLOSE, stringResource(R.string.settings_folder_remove, folder.name), { onRemoveFolder(folder) })
            }
        }
        Box(Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
            QuietButton(stringResource(R.string.settings_folder_add), onAddFolder)
        }

        SectionTitle(stringResource(R.string.settings_silence))
        Text(
            stringResource(if (hasSilencePermission) R.string.settings_silence_granted else R.string.settings_silence_denied),
            Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            style = Type.sans(TextSize.Secondary, color = palette.textSoft),
        )
        Box(Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
            QuietButton(stringResource(R.string.settings_silence_open), onOpenSilenceSettings)
        }
        if (!hasSilencePermission) {
            SwitchRow(stringResource(R.string.settings_ask_on_entry), stringResource(R.string.settings_ask_on_entry_hint), askOnEntry, onAskOnEntry)
        }

        Spacer(Modifier.height(20.dp))
        Hairline(Modifier.padding(horizontal = 24.dp))
        Spacer(Modifier.height(8.dp))
        ActionRow(stringResource(R.string.settings_send_log), stringResource(R.string.settings_send_log_hint), onShareLog)
        ActionRow(stringResource(R.string.settings_about), null, onAbout)
    }
}

/** Version, contact and licences. */
@Composable
fun AboutScreen(onLicense: (title: String, asset: String) -> Unit, onBack: () -> Unit) {
    val palette = LocalPalette.current
    PlainScreen(stringResource(R.string.settings_about), onBack) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
            Text(stringResource(R.string.app_name), style = Type.serif(TextSize.Heading, FontWeight.Medium))
            Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME), style = Type.sans(16.sp, color = palette.muted))
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.about_offline), style = Type.sans(16.sp))
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.about_contact), style = Type.sans(16.sp))
            val email = stringResource(R.string.support_email)
            val subject = "${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}"
            val context = LocalContext.current
            LinkText(email) { writeEmail(context, email, subject) }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.about_source), style = Type.sans(16.sp, color = palette.muted))
            // The source code: opens in the browser; the app itself stays offline.
            val sourceUrl = stringResource(R.string.source_url)
            val uriHandler = LocalUriHandler.current
            LinkText(sourceUrl.removePrefix("https://")) { runCatching { uriHandler.openUri(sourceUrl) } }
        }
        LicenseRow(stringResource(R.string.about_app_license), "GNU Affero General Public License 3.0") {
            onLicense("GNU AGPL 3.0", "licenses/AGPL-3.0.txt")
        }
        SectionTitle(stringResource(R.string.about_fonts))
        LicenseRow("Literata", "SIL Open Font License 1.1") { onLicense("Literata", "fonts/Literata-OFL.txt") }
        LicenseRow("Source Sans 3", "SIL Open Font License 1.1") { onLicense("Source Sans 3", "fonts/SourceSans3-OFL.txt") }
        SectionTitle(stringResource(R.string.about_libraries))
        LicenseRow("MuPDF", "GNU AGPL 3.0 · © Artifex Software · mupdf.com") { onLicense("GNU AGPL 3.0", "licenses/AGPL-3.0.txt") }
        LicenseRow("DjVuLibre", "GNU GPL 2.0 or later · © Léon Bottou, Yann Le Cun, AT&T, LizardTech · djvu.sourceforge.net") {
            onLicense("GNU GPL 2.0", "licenses/GPL-2.0.txt")
        }
        LicenseRow("libjpeg", "This software is based in part on the work of the Independent JPEG Group · ijg.org", null)
        LicenseRow("jsoup", "MIT License") { onLicense("jsoup", "licenses/jsoup-MIT.txt") }
        LicenseRow("juniversalchardet", "LGPL 2.1 (MPL 1.1 / GPL 2.0 / LGPL 2.1) · github.com/albfernandez/juniversalchardet", null)
        LicenseRow("AndroidX, Jetpack Compose, Kotlin", "Apache License 2.0 · apache.org/licenses/LICENSE-2.0", null)
    }
}

@Composable
private fun LinkText(text: String, onClick: () -> Unit) = Text(
    text,
    Modifier.clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
    style = Type.sans(16.sp, color = LocalPalette.current.text).copy(textDecoration = TextDecoration.Underline),
)

/** A new letter in the reader's email app; without one, the address goes to the clipboard. */
private fun writeEmail(context: Context, address: String, subject: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_SENDTO, "mailto:$address?subject=${Uri.encode(subject)}".toUri()))
    } catch (_: ActivityNotFoundException) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(address, address))
    }
}

@Composable
private fun LicenseRow(name: String, license: String, onClick: (() -> Unit)?) = ActionRow(name, license, onClick)

/** A licence text from the assets. */
@Composable
fun LicenseScreen(title: String, asset: String, onBack: () -> Unit) {
    val assets = LocalContext.current.assets
    val text by produceState<String?>(null, asset) {
        value = withContext(Dispatchers.IO) { runCatching { reflow(assets.open(asset).bufferedReader().use { it.readText() }) }.getOrNull() }
    }
    val parts = remember(text) { licenceParts(text.orEmpty()) }
    PlainScreen(title, onBack) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
            for (part in parts) {
                if (part == null) {
                    Hairline(Modifier.padding(vertical = 12.dp))
                } else {
                    Text(part, style = Type.sans(15.sp, color = LocalPalette.current.text.copy(alpha = 0.9f)))
                }
            }
        }
    }
}

/**
 * The text split at its rules of dashes (null), drawn as thin dividers: sixty dashes are wider than
 * a phone and would wrap, leaving a few of them on a line of their own.
 */
internal fun licenceParts(text: String): List<String?> {
    val parts = mutableListOf<String?>()
    val chunk = StringBuilder()
    fun flush() {
        chunk.toString().trim('\n').takeIf(String::isNotEmpty)?.let(parts::add)
        chunk.clear()
    }
    for (line in text.lines()) {
        if (line.isNotEmpty() && line.isRule()) {
            flush()
            parts += null
        } else {
            chunk.append(line).append('\n')
        }
    }
    flush()
    return parts
}

/**
 * Licence files are wrapped at about 80 columns; on a phone that leaves ragged half-lines. Lines of
 * a paragraph are joined, blank lines between paragraphs kept. Rules of dashes and a short capitals
 * heading opening a paragraph ("PREAMBLE") stay lines of their own.
 */
internal fun reflow(text: String): String =
    text.replace("\r\n", "\n")
        .split(Regex("""\n[ \t]*\n"""))
        .map { paragraph ->
            val lines = paragraph.lines().map(String::trim).filter(String::isNotEmpty)
            buildString {
                lines.forEachIndexed { index, line ->
                    if (index > 0) {
                        val previous = lines[index - 1]
                        val ownLine = line.isRule() || previous.isRule() || (index == 1 && previous.isCapsTitle())
                        append(if (ownLine) '\n' else ' ')
                    }
                    append(line)
                }
            }
        }
        .filter(String::isNotEmpty)
        .joinToString("\n\n")

private fun String.isRule() = none(Char::isLetterOrDigit)

private fun String.isCapsTitle() = length <= 40 && none(Char::isLowerCase)
