package io.legado.app.ui.file

import android.app.Application
import androidx.lifecycle.MutableLiveData
import io.legado.app.base.BaseViewModel
import io.legado.app.R
import io.legado.app.ui.management.LatestDirectoryRequest
import io.legado.app.ui.management.RemainingToolsUiPolicy
import java.io.IOException
import io.legado.app.utils.toastOnUi
import java.io.File

sealed interface FileBrowseState {
    data object Loading : FileBrowseState
    data class Ready(val files: List<File>) : FileBrowseState
    data class Failed(val message: String) : FileBrowseState
}

class FileManageViewModel(application: Application) : BaseViewModel(application) {

    var rootDoc: File? = context.getExternalFilesDir(null)?.parentFile
        private set
    var subDocs = mutableListOf<File>()
    val browseState = MutableLiveData<FileBrowseState>(FileBrowseState.Loading)
    private val browseRequests = LatestDirectoryRequest()

    val lastDir: File? get() = subDocs.lastOrNull() ?: rootDoc

    fun setRoot(file: File?) {
        rootDoc = file ?: context.getExternalFilesDir(null)?.parentFile
        subDocs.clear()
    }

    fun upFiles(parentFile: File?) {
        val generation = browseRequests.next()
        // Mark loading immediately: a previous folder's rows must not remain actionable.
        browseState.value = FileBrowseState.Loading
        execute {
            val parent = parentFile ?: throw IOException(context.getString(R.string.p7b_file_read_failed))
            val files = parent.listFiles() ?: throw IOException(context.getString(R.string.p7b_file_read_failed))
            files.filterNot { it.isHiddenWorkspaceBackupDir() }.sortedWith(compareBy({ it.isFile }, { it.name }))
        }.onSuccess {
            if (browseRequests.accepts(generation)) browseState.value = FileBrowseState.Ready(it)
        }.onError {
            if (browseRequests.accepts(generation)) browseState.value = FileBrowseState.Failed(
                it.localizedMessage ?: context.getString(R.string.p7b_file_read_failed)
            )
        }
    }

    /** Both entry clicks and confirmed deletes must still refer to the accepted current directory. */
    fun isCurrentVisibleFile(file: File): Boolean {
        val ready = browseState.value as? FileBrowseState.Ready ?: return false
        return RemainingToolsUiPolicy.isVisibleFile(file.absolutePath, ready.files.map { it.absolutePath }, false)
    }

    fun delFile(file: File) {
        if (!isCurrentVisibleFile(file)) return
        execute {
            file.delete()
        }.onSuccess {
            upFiles(lastDir)
        }.onError {
            context.toastOnUi(it.localizedMessage)
        }
    }

}

private fun File.isHiddenWorkspaceBackupDir(): Boolean {
    return isDirectory && name.lowercase() in setOf(".backup", ".backups")
}
