package br.com.fieldcompanion.ui.screens

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.model.SiteImportError
import br.com.fieldcompanion.data.model.SiteImportResult
import br.com.fieldcompanion.data.model.SitePackageFile
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The package file the technician picked through the Storage Access Framework. */
internal data class PickedPackage(val uri: Uri, val name: String?, val sizeBytes: Long?, val deletable: Boolean)

/** Where the import stands. */
internal sealed interface SiteImportState {
    /** Picking the package file. */
    data class Choosing(val file: PickedPackage? = null) : SiteImportState

    data class Importing(val file: PickedPackage) : SiteImportState

    data class Finished(val file: PickedPackage, val result: SiteImportResult, val fileDeleted: Boolean? = null) : SiteImportState
}

/** Imports one package file: the session's repository, or the packages-only start (no account yet). */
internal typealias SiteImporter = suspend (file: SitePackageFile, replaceNewerCopy: Boolean) -> SiteImportResult

/**
 * Imports a site package (issue #16). Activity-scoped so the import survives a rotation. The
 * package opens only with this phone's key, in the Keystore: nothing secret passes through here.
 * Everything is dropped when the dialog closes or the session changes.
 */
internal class SiteImportViewModel : ViewModel() {
    var state by mutableStateOf<SiteImportState>(SiteImportState.Choosing())
        private set

    private var owner: Any? = null
    private var importer: SiteImporter? = null
    private var job: Job? = null

    /** Binds to the current session's repository; a new session starts from scratch. */
    fun bind(repository: FieldRepository) = bind(repository) { file, replace -> repository.importSitePackage(file, replace) }

    /**
     * Binds to [importer], owned by [owner] (a session's repository, or the session holder before
     * any session): another owner starts from scratch, the same one keeps the import in progress.
     */
    fun bind(owner: Any, importer: SiteImporter) {
        if (this.owner !== owner) {
            reset()
            this.owner = owner
        }
        this.importer = importer
    }

    /** Reads the picked document's name, size and flags off the main thread. */
    fun picked(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) { describe(resolver, uri) }
            val current = state as? SiteImportState.Choosing ?: return@launch
            state = current.copy(file = file)
        }
    }

    /** Starts the import; [replaceNewerCopy] after the technician confirmed replacing a newer copy. */
    fun import(resolver: ContentResolver, replaceNewerCopy: Boolean = false) {
        val importer = importer ?: return
        val file = when (val current = state) {
            is SiteImportState.Choosing -> current.file
            is SiteImportState.Finished -> current.file.takeIf { replaceNewerCopy && current.result is SiteImportResult.OlderThanCopy }
            is SiteImportState.Importing -> null
        } ?: return
        state = SiteImportState.Importing(file)
        job = viewModelScope.launch {
            val result = try {
                importer(packageFile(resolver, file.uri), replaceNewerCopy)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                SiteImportResult.Refused(SiteImportError.READ_FAILED)
            }
            state = SiteImportState.Finished(file, result)
        }
    }

    /** Stops a running import; the store keeps the previous copy (the staging is aborted). */
    fun cancelImport() {
        job?.cancel()
        job = null
        val current = state as? SiteImportState.Importing ?: return
        state = SiteImportState.Choosing(current.file)
    }

    /** Back to the file after a refusal, to pick another one or try again. */
    fun tryAgain() {
        val current = state as? SiteImportState.Finished ?: return
        state = SiteImportState.Choosing(current.file)
    }

    /** Deletes the package file through its provider, after a successful import. */
    fun deleteFile(resolver: ContentResolver) {
        val current = state as? SiteImportState.Finished ?: return
        if (current.result !is SiteImportResult.Imported || current.fileDeleted == true) return
        viewModelScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                runCatching { DocumentsContract.deleteDocument(resolver, current.file.uri) }.getOrDefault(false)
            }
            (state as? SiteImportState.Finished)?.takeIf { it.file == current.file }?.let { state = it.copy(fileDeleted = deleted) }
        }
    }

    fun reset() {
        job?.cancel()
        job = null
        state = SiteImportState.Choosing()
    }

    override fun onCleared() = reset()

    companion object {
        fun packageFile(resolver: ContentResolver, uri: Uri) = SitePackageFile {
            resolver.openInputStream(uri) ?: throw IOException("The package can't be opened")
        }

        /** Name, size and whether the provider can delete the document; each may be unknown. */
        fun describe(resolver: ContentResolver, uri: Uri): PickedPackage {
            var name: String? = null
            var size: Long? = null
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getString)
                        size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
                    }
                }
            }
            // Only a documents provider answers COLUMN_FLAGS; any other answer means "can't tell": no button.
            val deletable = runCatching {
                resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
                    val column = c.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
                    column >= 0 && c.moveToFirst() && (c.getInt(column) and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
                } == true
            }.getOrDefault(false)
            return PickedPackage(uri, name, size, deletable)
        }
    }
}
