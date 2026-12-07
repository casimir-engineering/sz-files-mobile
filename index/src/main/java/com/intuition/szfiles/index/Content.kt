package com.intuition.szfiles.index

import android.location.Geocoder
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.intuition.szfiles.core.feature.FileType
import java.io.File
import java.util.Locale

/**
 * Reads what is inside files, newest first: document text into the full-text index, and photo date and place
 * (EXIF, place names through Android's Geocoder when the device has one). Each file is read once per change.
 */
internal object Content {
    private const val TAG = "SzIndex"
    private const val MAX_DOC_BYTES = 50L * 1024 * 1024
    private val places = HashMap<Long, String?>()

    suspend fun run() {
        val db = Indexer.db
        val types = "${FileType.DOCUMENT.ordinal},${FileType.IMAGE.ordinal}"
        while (true) {
            val batch = db.wQuery(
                "SELECT id, path, name, mtime, size, type FROM files WHERE is_dir=0 AND hidden=0 AND text_mtime<>mtime " +
                    "AND type IN ($types) ORDER BY mtime DESC LIMIT 50",
            ) { c -> Item(c.getLong(0), c.getText(1), c.getText(2), c.getLong(3), c.getLong(4), c.getLong(5).toInt()) }
            if (batch.isEmpty()) return
            Indexer.updateStatus(Indexer.Phase.READING_TEXT)
            for (it in batch) {
                val ext = Kinds.ext(it.name)
                val f = File(it.path)
                try {
                    when {
                        it.type == FileType.DOCUMENT.ordinal && Kinds.hasText(ext) && it.size <= MAX_DOC_BYTES -> {
                            val text = TextExtract.extract(f, ext).orEmpty()
                            val snippet = text.take(300).ifEmpty { null }
                            db.tx { db.setText(it.id, it.mtime, text, snippet) }
                        }
                        it.type == FileType.IMAGE.ordinal && ext in Kinds.exif -> photo(it, f)
                        else -> db.tx { db.setText(it.id, it.mtime, "", null) }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "could not read ${it.path}", t)
                    db.tx { db.setText(it.id, it.mtime, "", null) }
                }
                Indexer.breathe()
            }
        }
    }

    private class Item(val id: Long, val path: String, val name: String, val mtime: Long, val size: Long, val type: Int)

    private fun photo(it: Item, f: File) {
        val exif = ExifInterface(f)
        val taken = exif.dateTimeOriginal ?: exif.dateTimeDigitized ?: 0L
        val ll = exif.latLong
        val place = ll?.let { (lat, lon) -> placeName(lat, lon) }
        Indexer.db.tx { Indexer.db.setPhoto(it.id, it.mtime, taken, ll?.get(0), ll?.get(1), place) }
        if (taken > 0) Indexer.names.setTaken(it.id, taken)
    }

    /** "Lisbon, Portugal" for a position, cached per ~10 km; null without a geocoder or network. */
    private fun placeName(lat: Double, lon: Double): String? {
        if (!Geocoder.isPresent()) return null
        val key = (Math.round(lat * 10) shl 32) xor Math.round(lon * 10)
        places[key]?.let { return it }
        if (key in places) return null
        val name = try {
            @Suppress("DEPRECATION")
            val a = Geocoder(Indexer.context, Locale.getDefault()).getFromLocation(lat, lon, 1)?.firstOrNull()
            a?.let { listOfNotNull(it.subLocality, it.locality, it.subAdminArea, it.adminArea, it.countryName).distinct().joinToString(", ") }
        } catch (_: Throwable) {
            null
        }
        places[key] = name
        return name
    }
}
