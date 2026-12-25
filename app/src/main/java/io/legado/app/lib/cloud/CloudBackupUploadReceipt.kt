package io.legado.app.lib.cloud

/**
 * An acknowledged cloud upload, not a proof of server-side digest or durable
 * storage. Local publication is accounted separately by the backup owner.
 */
sealed class CloudBackupUploadReceipt {
    abstract val backend: CloudStorageType
    abstract val objectName: String
    abstract val purpose: CloudBackupPurpose

    /** The actual guarded MAIN S3 PUT acknowledged this sealed local payload
     * at the captured physical target. The ETag remains opaque. */
    class S3Acknowledged internal constructor(
        override val objectName: String,
        val containerId: String,
        val storageLabel: String,
        val size: Long,
        val sealedLocalSha256: String,
        val httpStatus: Int,
        @Transient internal val opaqueETag: String?,
        @Transient internal val targetIdentity: CloudTargetPolicy.Target,
        override val purpose: CloudBackupPurpose = CloudBackupPurpose.FULL
    ) : CloudBackupUploadReceipt() {
        override val backend = CloudStorageType.S3
    }

    /** The bytes handed to the original configured WebDAV destination came
     * from this exact sealed local payload. The response ETag is opaque. */
    class WebDavAcknowledged internal constructor(
        override val objectName: String,
        val size: Long,
        val sealedLocalSha256: String,
        val httpStatus: Int,
        @Transient internal val opaqueETag: String?,
        override val purpose: CloudBackupPurpose = CloudBackupPurpose.FULL
    ) : CloudBackupUploadReceipt() {
        override val backend = CloudStorageType.WEBDAV
    }

    final override fun toString() = "CloudBackupUploadReceipt(${backend.name})"
}
