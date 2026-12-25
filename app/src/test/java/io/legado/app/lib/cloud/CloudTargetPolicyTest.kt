package io.legado.app.lib.cloud

import org.junit.Assert.*
import org.junit.Test

class CloudTargetPolicyTest {
    private fun config(endpoint: String, bucket: String = "private-test", prefix: String = "legado",
        pathStyle: Boolean? = true) = S3Config(endpoint, "", bucket, prefix,
        "fixture-access", "fixture-secret", null, pathStyle)

    private fun target(endpoint: String, bucket: String = "private-test", prefix: String = "legado",
        pathStyle: Boolean? = true) =
        checkNotNull(CloudTargetPolicy.target(config(endpoint,bucket,prefix,pathStyle)))

    @Test fun actualDirectoryBoundariesAndEquivalentS3Address() {
        val a=target("https://STORE.example.invalid:443",prefix="private//backup")
        assertTrue(CloudTargetPolicy.overlaps(a,target("store.example.invalid",prefix="private/backup/Library")))
        assertTrue(CloudTargetPolicy.overlaps(a,target("https://store.example.invalid",prefix="private")))
        assertTrue(CloudTargetPolicy.overlaps(a,target("https://store.example.invalid",prefix="")))
        assertTrue(CloudTargetPolicy.overlaps(a,target("http://store.example.invalid",prefix="private/backup")))
        assertFalse(CloudTargetPolicy.overlaps(a,target("https://store.example.invalid",prefix="private/backup-2")))
        assertFalse(CloudTargetPolicy.overlaps(a,target("https://store.example.invalid",prefix="private/Backup")))
        assertFalse(CloudTargetPolicy.overlaps(a,target("https://store.example.invalid:8443",prefix="private")))
        assertFalse(CloudTargetPolicy.overlaps(a,target("https://other.example.invalid",prefix="private")))
        assertFalse(CloudTargetPolicy.overlaps(a,target("https://store.example.invalid","another",prefix="private")))
    }

    @Test fun recognizeKnownAwsAndCloudflareAliasesWithoutNameBasedBlocking() {
        val aws=target("https://test-bucket.s3.us-east-1.amazonaws.com","", "private/folder",false)
        val regional=target("https://s3-us-west-2.amazonaws.com","test-bucket","private",true)
        assertTrue(CloudTargetPolicy.overlaps(aws,regional))
        assertFalse(CloudTargetPolicy.overlaps(aws,target("https://s3.cn-north-1.amazonaws.com.cn","test-bucket","private")))
        val catalog=target("https://catalog.cloudflarestorage.com/fixture-account/private-test","", "private")
        val r2=target("https://fixture-account.r2.cloudflarestorage.com","private-test","private/folder")
        assertTrue(CloudTargetPolicy.overlaps(catalog,r2))
        assertFalse(CloudTargetPolicy.overlaps(r2,target("https://other-account.r2.cloudflarestorage.com","private-test","private")))
    }

    @Test fun rejectUnprovableOrEscapingTargetsAndAbsoluteRoot() {
        assertNull(CloudTargetPolicy.target(config("bad address")))
        assertNull(CloudTargetPolicy.target(config("https://store.example.invalid",prefix="shared/../other")))
        assertNull(CloudTargetPolicy.target(config("https://store.example.invalid",bucket="..")))
        assertNull(CloudTargetPolicy.target(config("https://store.example.invalid",prefix="bad\u0001prefix")))
        assertFalse(CloudTargetPolicy.safeRelativeKey("../backup.zip"))
        assertFalse(CloudTargetPolicy.safeRelativeKey("a/./backup.zip"))
        assertFalse(CloudTargetPolicy.safeRelativeKey("a/../backup.zip"))
        assertFalse(CloudTargetPolicy.safeRelativeKey(" "))
        assertFalse(CloudTargetPolicy.safeRelativeKey("/"))
        assertTrue(CloudTargetPolicy.safeRelativeKey("backup2026-12-25.zip"))
        assertTrue(CloudTargetPolicy.safeRelativeKey("folder/backup.zip"))
    }

    @Test fun routeChangeIncludesActualCredentialCapacityAndEndpointButNotMetadata() {
        val original=S3Container(id="a",endpoint="https://store.example.invalid",
            bucket="private-test",accessKey="synthetic",secretKey="synthetic-secret",capacityMb=10)
        assertTrue(CloudTargetPolicy.sameRoute(original,original.copy(name="another label",usedBytes=123,isFull=true,lastRefreshTime=1)))
        assertFalse(CloudTargetPolicy.sameRoute(original,original.copy(secretKey="changed")))
        assertFalse(CloudTargetPolicy.sameRoute(original,original.copy(capacityMb=5)))
        assertFalse(CloudTargetPolicy.sameRoute(original,original.copy(enabled=false)))
        assertFalse(CloudTargetPolicy.sameRoute(original,original.copy(prefix="other")))
        assertFalse(CloudTargetPolicy.sameRoute(original,null))
    }
}
