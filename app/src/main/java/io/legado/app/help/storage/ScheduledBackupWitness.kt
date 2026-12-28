package io.legado.app.help.storage

/** An in-memory, fail-closed comparison of an exact scheduled operation's
 * current settings. Never serialize or expose captured private values.
 * Real transport still owns its request-specific authority and body guards. */
internal class ScheduledBackupWitness<A>(
    preferenceKeys:List<String>,
    values:Map<String,*>,
    private val authority:A
) {
    private val keys=preferenceKeys.toList()
    private val raw=keys.map { values[it] }
    fun matches(values:Map<String,*>, liveAuthority:A):Boolean =
        authority==liveAuthority&&raw==keys.map { values[it] }
    override fun toString()="ScheduledBackupWitness"
}
