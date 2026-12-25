package io.legado.app.help.ai

import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.AiReadAloudRoleCache
import java.util.concurrent.Callable

/**
 * Compare exact persisted cache rows and an in-memory ownership/context guard under
 * the Room write lock, before creating any character, binding or cache result.
 * Prepare external catalog facts before entering; callback must perform only local DB work.
 */
internal object RoleCacheAtomicCommit {
    private class Invalidated : RuntimeException()

    fun <T : Any> mutate(
        db: AppDatabase,
        expected: Map<String, AiReadAloudRoleCache?>,
        stillAllowed: () -> Boolean,
        write: () -> T
    ): T? = try {
        db.runInTransaction(Callable<T?> {
            if (!stillAllowed() || expected.any { (key, row) -> db.aiReadAloudRoleCacheDao.get(key) != row }) {
                return@Callable null
            }
            val result = write()
            // A context/cancellation change during the write rolls the entire transaction back.
            if (!stillAllowed()) throw Invalidated()
            result
        })
    } catch (_: Invalidated) {
        null
    }
}
