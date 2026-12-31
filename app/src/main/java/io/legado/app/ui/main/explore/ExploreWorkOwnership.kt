package io.legado.app.ui.main.explore

/** Business results have request ownership independently of the view lease.
 * A valid result may be materialized in the model while the page is hidden. */
internal data class ExploreWorkOwnership(
    val epoch: Long,
    val identity: Pair<String, String>,
    val operationSerial: Long,
    val subjectSignature: String? = null,
) {
    fun isCurrent(
        currentEpoch: Long,
        currentIdentity: Pair<String, String>?,
        currentSerial: Long?,
        currentSubjectSignature: String? = null,
    ): Boolean = epoch == currentEpoch && identity == currentIdentity &&
        operationSerial == currentSerial && subjectSignature == currentSubjectSignature
}
