package io.legado.app.ui.book.read.config

import io.legado.app.help.readaloud.plugin.FileTtsHostAdapter
import io.legado.app.help.readaloud.plugin.FileTtsHostRegistry
import io.legado.app.help.readaloud.plugin.file.FilePluginId
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginRecordState
import io.legado.app.help.readaloud.plugin.file.android.FileTtsDocumentRef
import io.legado.app.help.readaloud.plugin.file.android.FileTtsManualImportSession
import java.util.concurrent.atomic.AtomicBoolean

/** One view binding, never a second gateway or persistent URI owner. */
internal class FileTtsManagementPortBinding : FileTtsManagementPort {
    private val viewAlive = AtomicBoolean(true)
    fun revoke() { viewAlive.set(false) }
    private fun active(owner: FileTtsManagementOwner): () -> Boolean =
        { viewAlive.get() && owner.active }

    override suspend fun list(owner: FileTtsManagementOwner): List<FileTtsManagementRow> =
        FileTtsHostAdapter.managementList(active(owner)).map { (record, keys) -> FileTtsManagementRow(record, keys) }

    override suspend fun begin(
        owner: FileTtsManagementOwner, uri: String, expectedPluginId: FilePluginId?
    ): FileTtsManualImportSession = FileTtsHostAdapter.beginManualImport(
        owner = owner, active = active(owner), docRef = FileTtsDocumentRef(uri),
        expectedPluginId = expectedPluginId
    )

    override suspend fun confirm(
        owner: FileTtsManagementOwner, token: String, reauthorized: Boolean
    ): FileTtsPluginRecordState = FileTtsHostAdapter.confirmManualImport(
        owner = owner, active = active(owner), token = token, allowReauthorization = reauthorized
    )

    override suspend fun cancel(owner: FileTtsManagementOwner, token: String) {
        // Exact-token cleanup is allowed even after this view is revoked.
        FileTtsHostAdapter.cancelManualImport(owner, token)
    }

    override suspend fun mutate(
        owner: FileTtsManagementOwner, expected: FileTtsPluginRecordState,
        operation: FileTtsManagementOperation, values: Map<String, String>
    ) {
        val hostOperation = when (operation) {
            FileTtsManagementOperation.ENABLE -> FileTtsHostRegistry.Mutation.ENABLE
            FileTtsManagementOperation.DISABLE -> FileTtsHostRegistry.Mutation.DISABLE
            FileTtsManagementOperation.DELETE -> FileTtsHostRegistry.Mutation.DELETE
            FileTtsManagementOperation.ROLLBACK -> FileTtsHostRegistry.Mutation.ROLLBACK
            FileTtsManagementOperation.REPLACE_CONFIG -> FileTtsHostRegistry.Mutation.REPLACE_CONFIG
            FileTtsManagementOperation.REPLACE_SECRETS -> FileTtsHostRegistry.Mutation.REPLACE_SECRETS
            FileTtsManagementOperation.CLEAR_SECRETS -> FileTtsHostRegistry.Mutation.CLEAR_SECRETS
        }
        FileTtsHostAdapter.mutate(active(owner), expected, hostOperation, values)
    }
}
