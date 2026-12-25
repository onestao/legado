package io.legado.app.lib.cloud

import java.net.URI
import java.util.Locale

/** Storage identity, not display name or account id. A snapshot contains no credentials.
 * Compare actual S3Config normalization and object directory components, without
 * performing DNS, probing buckets or extending the user's configured access.
 */
internal object CloudTargetPolicy {
    internal data class Target(
        val scheme: String,
        val host: String,
        val port: Int,
        val amazonPartition: String?,
        val bucket: String,
        val prefix: List<String>
    )

    private fun amazonPartition(host: String): String? {
        val suffix = when {
            host.endsWith(".amazonaws.com.cn") -> ".amazonaws.com.cn"
            host.endsWith(".amazonaws.com") -> ".amazonaws.com"
            else -> return null
        }
        val service = host.removeSuffix(suffix)
        return suffix.takeIf {
            service == "s3" || service.startsWith("s3.") || service.startsWith("s3-")
        }
    }

    /** The production writer uses normalizedEndpoint and normalizedBucket, and
     * splits remoteKey on slash, removing empty segments. Raw dot segments are
     * refused because HttpUrl can normalize those outside the selected prefix.
     */
    fun target(config: S3Config): Target? = runCatching {
        val uri = URI(config.normalizedEndpoint)
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')
        if (scheme !in setOf("http", "https") || host.isNullOrBlank() ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
            !uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return null
        val actualPort = if (uri.port < 0) if (scheme == "http") 80 else 443 else uri.port
        if (actualPort !in 1..65535) return null
        val bucket = config.normalizedBucket
        if (bucket.isBlank() || bucket == "." || bucket == ".." ||
            bucket.any { it == '/' || it == '\\' || it <= '\u0020' || it == '\u007f' }) return null
        val prefix = config.normalizedPrefix.split('/').filter { it.isNotEmpty() }
        if (prefix.any { it == "." || it == ".." || it.any { c -> c < '\u0020' || c == '\u007f' } })
            return null
        Target(checkNotNull(scheme), host, actualPort, amazonPartition(host),
            bucket.lowercase(Locale.ROOT), prefix)
    }.getOrNull()

    /** Normalized AWS regional, accelerate, dualstack and virtual-host-address
     * aliases must not be used as a separate bucket boundary. For generic
     * services, same host+effective port is the same route; HTTP/HTTPS default
     * endpoints on that same host may serve the same namespace. Separate explicit
     * ports, different known services or separate buckets remain independent.
     */
    fun overlaps(a: Target, b: Target): Boolean {
        if (a.bucket != b.bucket) return false
        val sameEndpoint = a.amazonPartition != null && a.amazonPartition == b.amazonPartition ||
            a.host == b.host && (a.port == b.port ||
                a.port == defaultPort(a.scheme) && b.port == defaultPort(b.scheme))
        if (!sameEndpoint) return false
        val common = minOf(a.prefix.size, b.prefix.size)
        return (0 until common).all { a.prefix[it] == b.prefix[it] }
    }

    private fun defaultPort(scheme: String) = if (scheme == "http") 80 else 443

    fun safeRelativeKey(path: String): Boolean {
        val pieces=path.trimStart('/').split('/').filter { it.isNotEmpty() }
        return path.isNotBlank() && pieces.isNotEmpty() &&
            pieces.none { it == "." || it == ".." || it.any { c -> c < '\u0020' || c == '\u007f' } }
    }

    /** Usage counters/labels don't change the authorized destination. Credentials
     * are compared without converting them to messages or exposing them in a snapshot.
     * A changed capacity, endpoint, credential, enabled flag or logical ID stops the operation.
     */
    fun sameRoute(a: S3Container?, b: S3Container?): Boolean =
        a != null && b != null && a.id == b.id && a.enabled == b.enabled &&
            a.capacityMb == b.capacityMb && a.toConfig() == b.toConfig()
}
