package io.legado.app.ui.file

import android.app.Application
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import io.legado.app.base.BaseViewModel
import io.legado.app.R
import io.legado.app.ui.management.LatestDirectoryRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal sealed interface FileBrowseState {
    data object Loading : FileBrowseState
    data class Ready(val listing: FileManageListing) : FileBrowseState
    data class Failed(val message: String) : FileBrowseState
}

internal class FileDeleteTicket(val entry: FileManageEntry)

class FileManageViewModel(application: Application) : BaseViewModel(application) {
    private val fileContext = application
    internal val browseState = MutableLiveData<FileBrowseState>(FileBrowseState.Loading)
    internal val deleteBusy = MutableLiveData(false)
    internal val operationNotice = MutableLiveData<String?>(null)
    private val browseRequests = LatestDirectoryRequest()
    private var listJob: Job? = null
    private var initialized = false
    private var pinnedRoot: FileManageDirectory? = null
    private var pending: Pair<FileDeleteTicket, FileManageOwnership.DeleteLease>? = null
    private var rootDoc: File? = null
    private var path = emptyList<File>()
    internal val subDocs: List<File> get() = path
    internal val lastDir: File? get() = path.lastOrNull() ?: rootDoc
    internal val atRoot get() = path.isEmpty()
    internal var searchQuery: String = ""
        private set

    /** A retained ViewModel preserves explicit workspace root, breadcrumb and
     * search on Activity recreation; do not recreate/reset that workspace.
     * Canonicalize the selected root's ancestor aliases once, not a final link. */
    internal fun initializeRoot(explicitPath: String?) {
        if (initialized) return
        initialized = true
        val explicit = explicitPath?.takeIf { it.isNotBlank() }?.let(::File)
        val raw = explicit ?: fileContext.getExternalFilesDir(null)?.parentFile
        if (explicit != null && !explicit.exists()) runCatching { explicit.mkdirs() }
        rootDoc = raw?.absoluteFile?.let { file ->
            runCatching { file.parentFile?.canonicalFile?.let { File(it, file.name) } ?: file }
                .getOrDefault(file)
        }
    }

    internal fun setSearch(value: String) {
        if (deleteBusy.value == true || value == searchQuery) return
        searchQuery = value
        cancelPendingDelete()
    }

    internal fun reload() = upFiles()
    internal fun reloadRetained() = upFiles(keepNotice = true)

    private fun upFiles(keepNotice: Boolean = false) {
        if (deleteBusy.value == true) return
        cancelPendingDelete()
        if (!keepNotice) operationNotice.value = null
        val generation = browseRequests.next()
        val root = rootDoc
        val parent = lastDir
        val rootIdentity = pinnedRoot
        browseState.value = FileBrowseState.Loading
        listJob?.cancel()
        listJob = viewModelScope.launch {
            try {
                val listing = withContext(Dispatchers.IO) {
                    FileManageOwnership.list(checkNotNull(root), checkNotNull(parent), rootIdentity, generation)
                }
                if (browseRequests.accepts(generation) && parent == lastDir) {
                    pinnedRoot = listing.root
                    browseState.value = FileBrowseState.Ready(listing)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (browseRequests.accepts(generation) && parent == lastDir) {
                    browseState.value = FileBrowseState.Failed(fileContext.getString(R.string.p7b_file_read_failed))
                }
            }
        }
    }

    private fun accepted(entry: FileManageEntry): FileManageListing? {
        if (deleteBusy.value == true) return null
        val listing = (browseState.value as? FileBrowseState.Ready)?.listing ?: return null
        if (!browseRequests.accepts(entry.generation) || listing.parent.file != lastDir ||
            entry !in listing.entries || searchQuery.isNotEmpty() && !entry.file.name.contains(searchQuery, true)) return null
        return listing.takeIf { FileManageOwnership.current(it.root, entry) }
    }

    private fun staleNotice() {
        operationNotice.value = fileContext.getString(R.string.file_manage_stale_selection)
    }

    /** Directly bound row only. Folder path and file provider calls remain
     * distinct. Nothing outside the chosen canonical root is opened. */
    internal fun select(entry: FileManageEntry): File? {
        if (accepted(entry) == null) {
            staleNotice()
            return null
        }
        cancelPendingDelete()
        if (entry.directory) {
            path = path + entry.file
            upFiles()
            return null
        }
        return entry.file
    }

    internal fun goBreadcrumb(index: Int) {
        if (deleteBusy.value == true || index !in path.indices) return
        path = path.take(index + 1)
        upFiles()
    }

    internal fun goRoot() {
        if (deleteBusy.value == true) return
        path = emptyList()
        upFiles()
    }

    internal fun goParent() {
        if (deleteBusy.value == true || path.isEmpty()) return
        path = path.dropLast(1)
        upFiles()
    }

    internal fun openFailed() {
        operationNotice.value = fileContext.getString(R.string.file_manage_open_failed)
    }

    internal fun captureDelete(entry: FileManageEntry): FileDeleteTicket? {
        cancelPendingDelete()
        val listing = accepted(entry)
        val lease = listing?.let { FileManageOwnership.acquire(it.root, entry) }
        if (lease == null) {
            staleNotice()
            return null
        }
        operationNotice.value = null
        return FileDeleteTicket(entry).also { pending = it to lease }
    }

    internal fun cancelDelete(ticket: FileDeleteTicket) {
        if (pending?.first === ticket) cancelPendingDelete()
    }

    private fun cancelPendingDelete() {
        pending?.second?.close()
        pending = null
    }

    internal fun confirmDelete(ticket: FileDeleteTicket) {
        val current = pending
        if (current == null || current.first !== ticket || accepted(ticket.entry) == null) {
            cancelDelete(ticket)
            staleNotice()
            return
        }
        val lease = current.second
        pending = null
        deleteBusy.value = true
        operationNotice.value = null
        val job = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { lease.remove() }
                operationNotice.value = when (result) {
                    FileManageOwnership.DeleteResult.REMOVED -> null
                    FileManageOwnership.DeleteResult.FAILED -> fileContext.getString(R.string.file_manage_delete_failed,
                        ticket.entry.file.name)
                    FileManageOwnership.DeleteResult.STALE -> fileContext.getString(R.string.file_manage_stale_selection)
                }
            } finally {
                lease.close()
                deleteBusy.value = false
            }
            // Refresh actual state, retaining failure message instead of
            // treating File.delete()==false as an invisible success.
            upFiles(keepNotice = true)
        }
        job.invokeOnCompletion { lease.close() }
    }

    override fun onCleared() {
        cancelPendingDelete()
        super.onCleared()
    }
}
