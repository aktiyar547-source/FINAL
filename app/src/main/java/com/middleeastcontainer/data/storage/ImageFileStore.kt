package com.middleeastcontainer.data.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.middleeastcontainer.core.common.Constants
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where inspection and inventory photos live.
 *
 *     Documents/OCR2/Inspection/<yyyy>/<MM>/<yyyy-MM-dd>/<container>/
 *     Documents/OCR2/Inventory/<yyyy>/<MM>/<yyyy-MM-dd>/<zone>/
 *
 * Written through MediaStore rather than with plain file APIs, which is what
 * makes this work with **no storage permission at all**. Since Android 10 an app
 * cannot write to the top of shared storage directly — that needs all-files
 * access, a trip to system settings, and on some manufacturer builds it is
 * refused even after being granted. MediaStore has none of those problems: the
 * folder still sits outside Android/, visible over USB and in any file manager.
 *
 * Documents rather than Pictures deliberately: photos indexed into Pictures turn
 * up in the phone's gallery, and several hundred container shots mixed in with
 * personal photographs is its own kind of mess.
 *
 * Paths stored in the database are content URIs. They are opaque strings, which
 * is why nothing outside this class should try to build one by hand.
 */
@Singleton
class ImageFileStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val resolver get() = context.contentResolver

    /** MediaStore needs no permission, so access is never in question. */
    val hasRootAccess: Boolean get() = true

    /** Where the photos will appear when the phone is browsed. */
    fun sharedRootPath(): String =
        "${Environment.DIRECTORY_DOCUMENTS}/${Constants.IMAGE_ROOT_DIR}"

    /**
     * Proves photos can actually be written, by writing one and reading it back.
     *
     * MediaStore needs no permission, but "should work" is not evidence: a
     * manufacturer build, a full disk or a missing volume all fail here, and the
     * only honest way to tell Settings the folder is ready is to have used it.
     * Returning true unconditionally would repeat the mistake this replaced —
     * reporting success on a device that will lose the first photograph.
     */
    fun ensureFolders(): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, PROBE_NAME)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, sharedRootPath())
        }
        var uri: Uri? = null
        return runCatching {
            uri = resolver.insert(collection(), values) ?: return false
            resolver.openOutputStream(uri!!)?.use { it.write(PROBE_BYTES) } ?: return false
            val readBack = resolver.openInputStream(uri!!)?.use { it.readBytes() }
            readBack?.contentEquals(PROBE_BYTES) == true
        }.getOrElse {
            Timber.w(it, "Photo folder is not writable")
            false
        }.also {
            // Never leave the probe behind for the inspector to wonder about.
            uri?.let { u -> runCatching { resolver.delete(u, null, null) } }
        }
    }

    /** Free space on the volume holding the photos, in megabytes. */
    fun freeSpaceMb(): Long = runCatching {
        (Environment.getExternalStorageDirectory()?.usableSpace ?: 0L) / (1024 * 1024)
    }.getOrDefault(0L)

    /**
     * Whether there is room to keep capturing.
     *
     * A full disk otherwise shows up as a failed write in the middle of a yard,
     * long after the inspector could have acted on it.
     */
    fun isLowOnSpace(): Boolean = freeSpaceMb() < LOW_SPACE_MB

    /**
     * Stores a freshly captured photo and returns the content URI to keep.
     *
     * The source is a temporary file from the camera; it is removed once the
     * bytes are safely written, and only then — a storage refusal must not cost
     * the photograph.
     */
    fun importCapture(section: String, group: String, source: File): String {
        val relative = "${sharedRootPath()}/${FolderPathBuilder.relativeDir(section, group)}"
        val name = FolderPathBuilder.captureFileName(group)

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, JPEG)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri = resolver.insert(collection(), values)
            ?: error("Could not create $relative/$name")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { it.copyTo(out) }
            } ?: error("Could not open $name for writing")
        } catch (e: Exception) {
            // Leave nothing half-written behind.
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }

        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)

        source.delete()
        Timber.d("Stored %s/%s", relative, name)
        return uri.toString()
    }

    /**
     * Opens a stored photo.
     *
     * Kept as the single reading point so callers never need to know whether a
     * stored string is a content URI or, for older records, a plain file path.
     */
    fun openStream(stored: String): java.io.InputStream? = runCatching {
        if (stored.startsWith("content://")) {
            resolver.openInputStream(Uri.parse(stored))
        } else {
            // Photos captured before this changed are still on disk.
            File(stored).takeIf { it.isFile }?.inputStream()
        }
    }.getOrNull()

    /** True when the photo behind [stored] can still be read. */
    fun exists(stored: String): Boolean =
        runCatching { openStream(stored)?.use { true } ?: false }.getOrDefault(false)

    /** Deletes one stored photo. Silent if it has already gone. */
    fun deleteRelative(stored: String) {
        runCatching {
            if (stored.startsWith("content://")) {
                resolver.delete(Uri.parse(stored), null, null)
            } else {
                File(stored).delete()
            }
        }
    }

    fun deleteAll(stored: List<String>) = stored.forEach { deleteRelative(it) }

    /**
     * Deletes every photo belonging to one container or zone.
     *
     * Matched on the stored path rather than by walking directories, because a
     * MediaStore entry is found by query, not by listing a folder.
     */
    fun deleteGroupDir(section: String, group: String) {
        val folder = "${sharedRootPath()}/${FolderPathBuilder.safeName(section)}"
        val target = FolderPathBuilder.safeName(group)

        // Matched on the FULL final segment, never a substring.
        //
        // Container numbers share prefixes constantly, so a LIKE '%PIDU200110%'
        // also matches PIDU2001101 and PIDU20011012 — deleting one container
        // would take the photographs of every unit whose number begins the same
        // way. The query narrows by date folder, then the exact folder name is
        // checked in code.
        runCatching {
            resolver.query(
                collection(),
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH),
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("$folder/%"),
                null,
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                var removed = 0
                while (cursor.moveToNext()) {
                    val path = cursor.getString(pathColumn).orEmpty().trimEnd('/')
                    if (path.substringAfterLast('/') != target) continue
                    val id = cursor.getLong(idColumn)
                    resolver.delete(
                        Uri.withAppendedPath(collection(), id.toString()), null, null
                    )
                    removed++
                }
                Timber.d("Cleared %d photo(s) for %s", removed, target)
            }
        }.onFailure { Timber.w(it, "Could not clear %s/%s", folder, target) }
    }

    private fun collection(): Uri =
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    private companion object {
        const val JPEG = "image/jpeg"
        const val PROBE_NAME = ".mecrc-write-test"
        val PROBE_BYTES = "ok".toByteArray()

        /**
         * Free megabytes below which capture is at risk — about a hundred more
         * photos, so the warning arrives while there is still time to act.
         */
        const val LOW_SPACE_MB = 200L
    }
}
