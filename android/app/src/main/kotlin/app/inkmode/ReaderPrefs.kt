package app.inkmode

import app.inkmode.fixed.FixedMode
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.annotation.StringRes
import androidx.core.content.edit

/** Page tones: no pure white or pure black, like paper and e-ink. */
enum class Tone(@StringRes val label: Int, val background: Int, val text: Int) {
    PAPER(R.string.tone_paper, 0xFFF4EFE6.toInt(), 0xFF2B2B2B.toInt()),
    SEPIA(R.string.tone_sepia, 0xFFE9DFC8.toInt(), 0xFF3B3024.toInt()),
    NIGHT(R.string.tone_night, 0xFF1C1B19.toInt(), 0xFFB8B2A7.toInt()),
    ;

    val isDark: Boolean get() = this == NIGHT
}

enum class FontChoice(val label: String) { LITERATA("Literata"), SOURCE_SANS("Source Sans 3") }

enum class Margins(@StringRes val label: Int, val sideDp: Int) {
    NARROW(R.string.margins_narrow, 16),
    MEDIUM(R.string.margins_medium, 24),
    WIDE(R.string.margins_wide, 32),
    ;

    /** Top and bottom are a little wider than the sides. */
    val verticalDp: Int get() = sideDp + 8
}

/**
 * How the screen is turned, chosen in the menu: the phone's own rotation never turns the page, so a
 * book read lying down stays put. [request] is the activity's requested orientation.
 */
enum class Orientation(@StringRes val label: Int, val request: Int) {
    PORTRAIT(R.string.orientation_portrait, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
    LANDSCAPE(R.string.orientation_landscape, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE),
    REVERSE_PORTRAIT(R.string.orientation_reverse_portrait, ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT),
    REVERSE_LANDSCAPE(R.string.orientation_reverse_landscape, ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE),
    ;

    val wide: Boolean get() = this == LANDSCAPE || this == REVERSE_LANDSCAPE
}

/** Everything about how the page looks. Tone and brightness do not move line breaks; orientation does, through the screen size. */
data class Appearance(
    val tone: Tone = Tone.PAPER,
    val font: FontChoice = FontChoice.LITERATA,
    /** Index into [ReaderPrefs.TEXT_SIZES_SP]. */
    val sizeStep: Int = ReaderPrefs.DEFAULT_SIZE_STEP,
    val margins: Margins = Margins.MEDIUM,
    /** Index into [ReaderPrefs.LINE_SPACINGS]. */
    val spacingStep: Int = 1,
    /** Hidden test flag: hyphenation plus justification. */
    val justify: Boolean = false,
    /** Window brightness from 0 to 1, or [SYSTEM_BRIGHTNESS] to follow the system. */
    val brightness: Float = SYSTEM_BRIGHTNESS,
    val orientation: Orientation = Orientation.PORTRAIT,
    /** How the pages of a PDF follow each other. */
    val fixedMode: FixedMode = FixedMode.PAGED,
    /** Whether a PDF page of two columns is read column by column on an upright screen. */
    val fixedColumns: Boolean = true,
    /** Whether a book of text scrolls instead of turning pages. */
    val textScroll: Boolean = false,
    /** A font the reader added (see [CustomFonts]), by family id; it replaces [font] on the page while set. */
    val customFont: String? = null,
) {
    val textSizeSp: Float get() = ReaderPrefs.TEXT_SIZES_SP[sizeStep]
    val lineSpacing: Float get() = ReaderPrefs.LINE_SPACINGS[spacingStep]

    companion object {
        const val SYSTEM_BRIGHTNESS = -1f
    }
}

/**
 * Reader settings and app flags in shared preferences. Small and read once at start; the library
 * and positions live in the data module.
 */
class ReaderPrefs(context: Context) {

    private val prefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)

    /**
     * The reading session's own keys, in a file Auto Backup leaves out: restored on a new phone,
     * they would drop the user straight into a book in the reading mode.
     */
    private val session = context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)

    init {
        migrateSession()
    }

    var appearance: Appearance
        get() = Appearance(
            tone = enumOr(KEY_TONE, Tone.PAPER),
            font = enumOr(KEY_FONT, FontChoice.LITERATA),
            sizeStep = prefs.getInt(KEY_SIZE, DEFAULT_SIZE_STEP).coerceIn(TEXT_SIZES_SP.indices),
            margins = enumOr(KEY_MARGINS, Margins.MEDIUM),
            spacingStep = prefs.getInt(KEY_SPACING, 1).coerceIn(LINE_SPACINGS.indices),
            justify = prefs.getBoolean(KEY_JUSTIFY, false),
            brightness = prefs.getFloat(KEY_BRIGHTNESS, Appearance.SYSTEM_BRIGHTNESS),
            orientation = enumOr(KEY_ORIENTATION, Orientation.PORTRAIT),
            fixedMode = enumOr(KEY_FIXED_MODE, FixedMode.PAGED),
            fixedColumns = prefs.getBoolean(KEY_FIXED_COLUMNS, true),
            textScroll = prefs.getBoolean(KEY_TEXT_SCROLL, false),
            customFont = prefs.getString(KEY_CUSTOM_FONT, null),
        )
        set(value) = prefs.edit {
            putString(KEY_TONE, value.tone.name)
            putString(KEY_FONT, value.font.name)
            putInt(KEY_SIZE, value.sizeStep.coerceIn(TEXT_SIZES_SP.indices))
            putString(KEY_MARGINS, value.margins.name)
            putInt(KEY_SPACING, value.spacingStep.coerceIn(LINE_SPACINGS.indices))
            putBoolean(KEY_JUSTIFY, value.justify)
            putFloat(KEY_BRIGHTNESS, value.brightness)
            putString(KEY_ORIENTATION, value.orientation.name)
            putString(KEY_FIXED_MODE, value.fixedMode.name)
            putBoolean(KEY_FIXED_COLUMNS, value.fixedColumns)
            putBoolean(KEY_TEXT_SCROLL, value.textScroll)
            putString(KEY_CUSTOM_FONT, value.customFont)
        }

    /** The volume buttons turn pages. On by default: in Do Not Disturb they have nothing else to do. */
    var volumeKeys: Boolean
        get() = prefs.getBoolean(KEY_VOLUME_KEYS, true)
        set(value) = prefs.edit { putBoolean(KEY_VOLUME_KEYS, value) }

    /** The volume button that turns forward; the other turns back. Down unless the check chose up. */
    var volumeForward: VolumeButton
        get() = enumOr(KEY_VOLUME_FORWARD, VolumeButton.DOWN)
        set(value) = prefs.edit { putString(KEY_VOLUME_FORWARD, value.name) }

    /** The first-run intro was gone through or skipped; never shown again. */
    var introDone: Boolean
        get() = prefs.getBoolean(KEY_INTRO_DONE, false)
        set(value) = prefs.edit { putBoolean(KEY_INTRO_DONE, value) }

    /** The explainer of Do Not Disturb access was answered once: the app was used before the intro existed. */
    val permissionAnswered: Boolean
        get() = prefs.contains(KEY_ASK_PERMISSION)

    /**
     * The page answers only the volume keys, not touches: both keys together open the menu. Off by
     * default: on a phone whose keys misbehave the page would be left with the back gesture alone.
     */
    var keysOnly: Boolean
        get() = prefs.getBoolean(KEY_KEYS_ONLY, false)
        set(value) = prefs.edit { putBoolean(KEY_KEYS_ONLY, value) }

    /** A sideways swipe turns the page. Off by default: it is easy to make by accident, adjusting the grip. */
    var swipeTurns: Boolean
        get() = prefs.getBoolean(KEY_SWIPE_TURNS, false)
        set(value) = prefs.edit { putBoolean(KEY_SWIPE_TURNS, value) }

    /** Where taps turn pages and open the menu, one layout for a tall page and one for a wide one. */
    var tapZones: TapZones
        get() {
            // Before the layouts were drawn by hand, both orientations shared a few presets: they carry over.
            val legacy = legacyZones()
            return TapZones(
                portrait = prefs.getString(KEY_ZONES_PORTRAIT, null)?.let(TapZones::decode) ?: legacy ?: TapZones.DEFAULT,
                landscape = prefs.getString(KEY_ZONES_LANDSCAPE, null)?.let(TapZones::decode) ?: legacy ?: TapZones.DEFAULT,
            )
        }
        set(value) = prefs.edit {
            putString(KEY_ZONES_PORTRAIT, TapZones.encode(value.portrait))
            putString(KEY_ZONES_LANDSCAPE, TapZones.encode(value.landscape))
        }

    /** The zones of the old presets (corners or sides, centre or top, three sizes), or null if none was ever chosen. */
    private fun legacyZones(): List<TapZone>? {
        if (LEGACY_KEYS.none(prefs::contains)) return null
        fun size(key: String, default: String, small: Float, medium: Float, large: Float) =
            when (prefs.getString(key, default)) {
                "SMALL" -> small
                "LARGE" -> large
                else -> medium
            }
        val sides = prefs.getString(KEY_TURN_PLACE, null) == "MIDDLE_SIDES"
        val turnWidth = if (sides) size(KEY_TURN_SIZE, "MEDIUM", 0.18f, 0.22f, 0.26f) else size(KEY_TURN_SIZE, "MEDIUM", 0.28f, 0.33f, 0.4f)
        val turnHeight = if (sides) size(KEY_TURN_SIZE, "MEDIUM", 0.3f, 0.36f, 0.42f) else size(KEY_TURN_SIZE, "MEDIUM", 0.22f, 0.3f, 0.4f)
        val turnTop = if (sides) (1f - turnHeight) / 2 else 1f - turnHeight
        val menuWidth = size(KEY_MENU_SIZE, "SMALL", 0.36f, 0.5f, 0.66f)
        val menuHeight = size(KEY_MENU_SIZE, "SMALL", 0.2f, 0.3f, 0.4f)
        val menuTop = if (prefs.getString(KEY_MENU_PLACE, null) == "TOP") 0f else (1 - menuHeight) / 2
        return listOf(
            TapZones.DEFAULT_SCROLL,
            TapZone(Zone.MENU, Area((1 - menuWidth) / 2, menuTop, (1 + menuWidth) / 2, menuTop + menuHeight)),
            TapZone(Zone.BACK, Area(0f, turnTop, turnWidth, turnTop + turnHeight)),
            TapZone(Zone.FORWARD, Area(1f - turnWidth, turnTop, 1f, turnTop + turnHeight)),
        )
    }

    /**
     * Whether entering the mode without Do Not Disturb access shows the explainer first. Turned off
     * once the user has answered it either way; Settings can turn it back on.
     */
    var askPermissionOnEntry: Boolean
        get() = prefs.getBoolean(KEY_ASK_PERMISSION, true)
        set(value) = prefs.edit { putBoolean(KEY_ASK_PERMISSION, value) }

    /** The book of the open reading session, to reopen it after the process died. */
    var readingBookId: Long?
        get() = session.getLong(KEY_READING_BOOK, NO_BOOK).takeIf { it != NO_BOOK }
        set(value) = session.edit { putLong(KEY_READING_BOOK, value ?: NO_BOOK) }

    /**
     * Set while a book reopened after a process death is being opened: if the process dies again
     * before its first page is up, the next launch goes to the library instead of a crash loop.
     * Committed, since the point is to survive a crash right after.
     */
    var recoveringBookId: Long?
        get() = session.getLong(KEY_RECOVERING_BOOK, NO_BOOK).takeIf { it != NO_BOOK }
        set(value) = session.edit(commit = true) { putLong(KEY_RECOVERING_BOOK, value ?: NO_BOOK) }

    /** Moves the session key of earlier builds out of the backed-up settings. */
    private fun migrateSession() {
        if (!prefs.contains(KEY_READING_BOOK)) return
        val id = prefs.getLong(KEY_READING_BOOK, NO_BOOK)
        if (!session.contains(KEY_READING_BOOK)) session.edit(commit = true) { putLong(KEY_READING_BOOK, id) }
        prefs.edit { remove(KEY_READING_BOOK) }
    }

    private inline fun <reified T : Enum<T>> enumOr(key: String, default: T): T =
        prefs.getString(key, null)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

    companion object {
        val TEXT_SIZES_SP = listOf(15f, 16f, 18f, 20f, 22f, 25f, 28f)
        val LINE_SPACINGS = listOf(1.3f, 1.5f, 1.7f)
        const val DEFAULT_SIZE_STEP = 2

        /** Excluded from backup in data's backup rules, as is core-mode's `reading_mode`. */
        const val SESSION_PREFS = "reader_session"

        private const val NO_BOOK = -1L
        private const val KEY_RECOVERING_BOOK = "recovering_book"
        private const val KEY_TONE = "tone"
        private const val KEY_FONT = "font"
        private const val KEY_CUSTOM_FONT = "custom_font"
        private const val KEY_SIZE = "size"
        private const val KEY_MARGINS = "margins"
        private const val KEY_SPACING = "spacing"
        private const val KEY_JUSTIFY = "justify"
        private const val KEY_BRIGHTNESS = "brightness"
        private const val KEY_ORIENTATION = "orientation"
        private const val KEY_FIXED_MODE = "fixed_mode"
        private const val KEY_FIXED_COLUMNS = "fixed_columns"
        private const val KEY_TEXT_SCROLL = "text_scroll"
        private const val KEY_VOLUME_KEYS = "volume_keys"
        private const val KEY_VOLUME_FORWARD = "volume_forward"
        private const val KEY_INTRO_DONE = "intro_done"
        private const val KEY_SWIPE_TURNS = "swipe_turns"
        private const val KEY_KEYS_ONLY = "keys_only"
        private const val KEY_TURN_PLACE = "turn_place"
        private const val KEY_TURN_SIZE = "turn_size"
        private const val KEY_MENU_PLACE = "menu_place"
        private const val KEY_MENU_SIZE = "menu_size"
        private val LEGACY_KEYS = listOf(KEY_TURN_PLACE, KEY_TURN_SIZE, KEY_MENU_PLACE, KEY_MENU_SIZE)
        private const val KEY_ZONES_PORTRAIT = "zones_portrait"
        private const val KEY_ZONES_LANDSCAPE = "zones_landscape"
        private const val KEY_ASK_PERMISSION = "ask_permission"
        private const val KEY_READING_BOOK = "reading_book"
    }
}
