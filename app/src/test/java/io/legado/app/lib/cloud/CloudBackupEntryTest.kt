package io.legado.app.lib.cloud

import org.junit.Assert.*
import org.junit.Test

class CloudBackupEntryTest {
    @Test fun onlyHistoricBackupZipNamesAreEligible() {
        listOf("backup.zip","backup2026-12-25-phone.zip","backup2026-12-25.ZIP")
            .forEach { assertTrue(it,isBackupZipName(it)) }
        listOf("backup.json","backup.zip.txt","backup-folder/","backup/a.zip","other.zip","backup")
            .forEach { assertFalse(it,isBackupZipName(it)) }
    }
    @Test fun explicitBasicNamespaceNeverAffectsFullLatestOrLegacySelection() {
        val name="basic-backup-2026-12-25-12345678-1234-1234-1234-123456789abc.zip"
        assertTrue(isBasicBackupZipName(name))
        assertFalse(isBackupZipName(name))
        listOf(name.replace("12-25","02-30"),name.replace(".zip",".ZIP"),
            name.replace("12345678","a"),"basic-backup-.zip","../$name").forEach {
            assertNull(it,backupPurposeForName(it))
        }
        val full=CloudBackupEntry(CloudStorageType.S3,"a","backup.zip","backup.zip",20,1,null,null) {}
        val basic=CloudBackupEntry(CloudStorageType.S3,"a",name,name,20,0,null,null,
            purpose=CloudBackupPurpose.BASIC) {}
        val listing=CloudBackupListing(CloudStorageType.S3,listOf(CloudBackupTargetOutcome.Listed("A",listOf(full,basic))))
        assertEquals(listOf(full),listing.knownFullEntries)
        assertEquals(listOf(basic),listing.knownBasicEntries)
        assertEquals(listOf(full),listing.requireComplete())
        assertSame(full,listing.uniqueLatest())
        assertNull(uniqueBackupEntry(listing.knownEntries,name))
        assertNull(CloudBackupListing(CloudStorageType.S3,listOf(CloudBackupTargetOutcome.Listed("A",listOf(basic)))).uniqueLatest())
    }

    @Test fun incompleteTargetsKeepKnownEntriesButNeverClaimLegacyUniqueOrLatest() {
        val known=CloudBackupEntry(CloudStorageType.S3,"a","backup.zip","backup.zip",20,42,null,null,"A") {}
        val good=CloudBackupTargetOutcome.Listed("A",listOf(known))
        for (problem in listOf(
            CloudBackupTargetOutcome.Protected("B"),
            CloudBackupTargetOutcome.Failed("B",CloudBackupScanFailure.AUTHORIZATION),
            CloudBackupTargetOutcome.Unverifiable("B",CloudBackupScanFailure.INVALID_RESPONSE),
            CloudBackupTargetOutcome.Unverifiable("B",CloudBackupScanFailure.POSSIBLY_TRUNCATED)
        )) {
            val listing=CloudBackupListing(CloudStorageType.S3,listOf(good,problem))
            assertFalse(listing.complete)
            assertSame(known,listing.knownEntries.single())
            assertThrows(IllegalArgumentException::class.java) { listing.requireComplete() }
            assertThrows(IllegalArgumentException::class.java) { listing.uniqueLatest() }
        }
    }

    @Test fun latestRequiresEveryTimestampAndUniqueNewestEvenAcrossDistinctNames() {
        fun entry(name:String,time:Long)=CloudBackupEntry(CloudStorageType.S3,"a",name,name,20,time,null,null) {}
        fun listing(vararg entries:CloudBackupEntry) = CloudBackupListing(
            CloudStorageType.S3,listOf(CloudBackupTargetOutcome.Listed("A",entries.toList())))
        val a=entry("backup-a.zip",100);val b=entry("backup-b.zip",90)
        assertSame(a,listing(a,b).uniqueLatest())
        assertNull(listing().uniqueLatest())
        assertThrows(IllegalArgumentException::class.java) { listing(a,entry("backup-c.zip",100)).uniqueLatest() }
        assertThrows(IllegalArgumentException::class.java) { listing(a,entry("backup-d.zip",0)).uniqueLatest() }
        assertEquals("bucket",safeBackupStorageLabel("https://example.invalid/secret","bucket","id"))
        assertEquals(CloudBackupScanFailure.AUTHORIZATION,backupScanFailure(PrivateBackupHttpException(403)))
    }

    @Test fun identitySelectionNeverResolvesAmbiguousLegacyName() {
        val a=CloudBackupEntry(CloudStorageType.S3,"a","backup.zip","backup.zip",20,0,"opaque",null) {}
        val b=CloudBackupEntry(CloudStorageType.S3,"b","backup.zip","backup.zip",20,0,"opaque",null) {}
        assertSame(a,uniqueBackupEntry(listOf(a),a.displayName))
        assertNull(uniqueBackupEntry(listOf(a),"missing"))
        assertThrows(IllegalArgumentException::class.java) { uniqueBackupEntry(listOf(a,b),a.displayName) }
        assertFalse(a.toString().contains(a.objectPath))
    }
}
