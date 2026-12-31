package io.legado.app.ui.book.cache

import android.content.Intent
import io.legado.app.R
import io.legado.app.service.WebDavTaskService
import io.legado.app.utils.startForegroundServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import splitties.init.appCtx
import java.util.concurrent.Executors

object WebDavTaskManager {

    private val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "webdav-task-worker").apply {
            priority = Thread.NORM_PRIORITY - 1
        }
    }.asCoroutineDispatcher()
    private val taskScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val queue = WebDavTaskQueue(
        taskScope,
        cancelledMessage = { appCtx.getString(R.string.cache_manage_webdav_task_cancelled) },
        errorMessage = { appCtx.getString(R.string.error) },
        startService = ::startService
    )
    val states: StateFlow<Map<String, WebDavTaskState>> = queue.states

    fun enqueueCacheUpload(
        item: CacheBookItem,
        block: suspend () -> Unit
    ): Boolean {
        return enqueue(
            key = item.cacheKey,
            bookName = item.book.name,
            type = WebDavTaskType.CACHE_UPLOAD,
            pendingMessage = appCtx.getString(R.string.cache_manage_upload_queued),
            runningMessage = appCtx.getString(R.string.cache_manage_uploading),
            successMessage = appCtx.getString(R.string.cache_manage_upload_success),
            block = block
        )
    }

    fun enqueueCacheDownload(
        item: CacheBookItem,
        block: suspend () -> Boolean
    ): Boolean {
        return enqueue(
            key = item.cacheKey,
            bookName = item.book.name,
            type = WebDavTaskType.CACHE_DOWNLOAD,
            pendingMessage = appCtx.getString(R.string.cache_manage_download_queued),
            runningMessage = appCtx.getString(R.string.cache_manage_downloading),
            successMessage = appCtx.getString(R.string.cache_manage_download_success)
        ) {
            if (!block()) {
                throw IllegalStateException(appCtx.getString(R.string.cache_manage_download_failed_simple))
            }
        }
    }

    fun enqueueUpload(
        key: String,
        name: String,
        type: WebDavTaskType,
        runningMessage: String,
        successMessage: String = appCtx.getString(R.string.success),
        block: suspend () -> Unit
    ): Boolean {
        return enqueue(
            key = key,
            bookName = name,
            type = type,
            pendingMessage = appCtx.getString(R.string.cache_manage_upload_queued),
            runningMessage = runningMessage,
            successMessage = successMessage,
            block = block
        )
    }

    fun snapshot(cacheKey: String): WebDavTaskState? = states.value[cacheKey]

    fun cancelAll() {
        queue.cancelAll()
    }

    private fun enqueue(
        key: String,
        bookName: String,
        type: WebDavTaskType,
        pendingMessage: String,
        runningMessage: String,
        successMessage: String,
        block: suspend () -> Unit
    ): Boolean {
        return queue.enqueue(
            WebDavTaskState(
                key = key,
                bookName = bookName,
                type = type,
                status = WebDavTaskStatus.PENDING,
                message = pendingMessage
            ),
            runningMessage,
            successMessage,
            block
        )
    }

    private fun startService() {
        val intent = Intent(appCtx, WebDavTaskService::class.java)
        appCtx.startForegroundServiceCompat(intent)
    }
}
