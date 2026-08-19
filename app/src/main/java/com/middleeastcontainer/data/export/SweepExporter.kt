package com.middleeastcontainer.data.export

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.middleeastcontainer.core.common.Constants
import com.middleeastcontainer.core.common.DispatcherProvider
import com.middleeastcontainer.domain.model.Sighting
import com.middleeastcontainer.domain.model.Sweep
import com.middleeastcontainer.domain.model.UnreadUnit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** Where the file landed, so it can be opened, shared, or simply found. */
data class ExportResult(
    val uri: Uri,
    val fileName: String,
    val rows: Int,
    /** Human-readable path, so the inspector knows where to look over USB. */
    val location: String,
)

/**
 * Writes a sweep as a plain text list of container numbers.
 *
 * Text rather than a spreadsheet: the numbers get pasted into an existing sheet
 * anyway, and a .txt opens instantly on any phone, needs no app, and can be read
 * in a message. A generated .xlsx only added a format to go wrong between here
 * and the paste.
 *
 * One number per line, nothing else on it — so the whole file can be selected and
 * pasted into a column without any tidying.
 */
@Singleton
class SweepExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) {

    suspend fun export(
        sweep: Sweep,
        sightings: List<Sighting>,
        unread: List<UnreadUnit> = emptyList(),
    ): ExportResult = withContext(dispatchers.io) {
        val body = buildText(sweep, sightings, unread)
        val fileName = fileName(sweep)

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            // Pending while writing, so nothing can open a half-written file.
            put(MediaStore.Downloads.IS_PENDING, 1)
            // Beside the photos rather than in Downloads: one folder to open
            // over USB, not two places to remember.
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOCUMENTS}/${Constants.IMAGE_ROOT_DIR}/" +
                    Constants.EXPORT_DIR,
            )
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create the file in Downloads")

        try {
            resolver.openOutputStream(uri)?.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                ?: error("Could not open the file for writing")
        } catch (e: Exception) {
            // A pending entry left behind clutters Downloads invisibly.
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }

        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)

        Timber.i("Exported %s (%d numbers)", fileName, sightings.size)
        ExportResult(
            uri = uri,
            fileName = fileName,
            rows = sightings.size,
            location = "${Environment.DIRECTORY_DOCUMENTS}/${Constants.IMAGE_ROOT_DIR}/" +
                "${Constants.EXPORT_DIR}/$fileName",
        )
    }

    /**
     * The numbers, one per line.
     *
     * A short header carries the zone and count, and gaps are listed at the end
     * under their own heading — a count that quietly omits what it could not read
     * is the thing that sends nobody looking. Both sections are separated by a
     * blank line, so selecting just the numbers is a single drag.
     */
    private fun buildText(
        sweep: Sweep,
        sightings: List<Sighting>,
        unread: List<UnreadUnit>,
    ): String = buildString {
        appendLine("MECRC inventory")
        appendLine("Zone: ${sweep.zone.ifBlank { "Yard" }}")
        appendLine("Counted by: ${sweep.startedBy}")
        appendLine("Started: ${sweep.startedAt}")
        appendLine("Units: ${sightings.size}")
        if (unread.isNotEmpty()) {
            appendLine("Unread: ${unread.size}")
        }
        appendLine()

        sightings.map { it.containerNumber }.sorted().forEach { appendLine(it) }

        if (unread.isNotEmpty()) {
            appendLine()
            appendLine("NOT READABLE — photograph these again:")
            unread.forEach { u ->
                appendLine(
                    if (u.partial.isNotBlank()) "${u.tag}  ${u.partial}…" else "${u.tag}  (not legible)"
                )
            }
        }
    }

    /** Zone and date in the name, so a folder of these stays navigable. */
    private fun fileName(sweep: Sweep): String {
        val zone = sweep.zone.ifBlank { "Yard" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(24)
        val stamp = sweep.startedAt.replace(Regex("[^0-9]"), "").take(14)
        return "MECRC_inventory_${zone}_$stamp.txt"
    }
}
