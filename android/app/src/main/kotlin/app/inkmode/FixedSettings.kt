package app.inkmode

import android.content.Context
import androidx.core.content.edit
import app.inkmode.fixed.Crop

/** How the margins of a fixed-layout book are cropped. */
enum class CropMode { AUTO, MANUAL, NONE }

/** What each PDF remembers apart from its position: how it is cropped, and the crop found for it. */
class FixedSettings(context: Context) {

    private val prefs = context.getSharedPreferences("fixed_books", Context.MODE_PRIVATE)

    fun cropMode(bookId: Long): CropMode =
        prefs.getString("$KEY_MODE$bookId", null)?.let { name -> CropMode.entries.firstOrNull { it.name == name } } ?: CropMode.AUTO

    fun setCropMode(bookId: Long, mode: CropMode) = prefs.edit { putString("$KEY_MODE$bookId", mode.name) }

    /** The crop measured for the book; measuring takes a moment, so it is done once. */
    fun autoCrop(bookId: Long): Crop? = Crop.decode(prefs.getString("$KEY_AUTO$bookId", null))

    fun setAutoCrop(bookId: Long, crop: Crop) = prefs.edit { putString("$KEY_AUTO$bookId", crop.encode()) }

    fun manualCrop(bookId: Long): Crop? = Crop.decode(prefs.getString("$KEY_MANUAL$bookId", null))

    fun setManualCrop(bookId: Long, crop: Crop) = prefs.edit { putString("$KEY_MANUAL$bookId", crop.encode()) }

    /** The book left the library. */
    fun forget(bookId: Long) = prefs.edit {
        remove("$KEY_MODE$bookId")
        remove("$KEY_AUTO$bookId")
        remove("$KEY_MANUAL$bookId")
    }

    private companion object {
        const val KEY_MODE = "crop_mode_"
        // Versioned: a better measure measures again.
        const val KEY_AUTO = "crop_auto_v2_"
        const val KEY_MANUAL = "crop_manual_"
    }
}
