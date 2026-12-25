package io.legado.app.help.storage

import org.junit.Assert.*
import org.junit.Test

class BackupProtectionPolicyTest {
    @Test fun writeAdmissionUsesExactUnicodeCodePointsAndDoesNotMutateCallerPassword(){
        assertFalse(BackupProtection.eligible("short".toCharArray()))
        assertFalse(BackupProtection.eligible("aaaaaaaaaaaaaaa".toCharArray()))
        assertFalse(BackupProtection.eligible("🌏".repeat(15).toCharArray()))
        assertFalse(BackupProtection.eligible(" \t".repeat(10).toCharArray()))
        assertFalse(BackupProtection.eligible("a".repeat(13).plus("🌏").toCharArray()))
        assertTrue(BackupProtection.eligible("a".repeat(14).plus("🌏").toCharArray()))
        assertFalse(BackupProtection.eligible(("a".repeat(16)+"\ud800").toCharArray()))
        val input="  旧密码 🌏 exact spaces  ".toCharArray()
        val original=input.copyOf()
        val full=BackupProtection.Full.authorized(input)
        input.fill('x') // caller mutation cannot change already authorized snapshot
        val snapshot=full.takePassword()
        assertArrayEquals(original,snapshot)
        assertThrows(IllegalStateException::class.java){full.takePassword()}
        snapshot.fill('\u0000')
        full.close()
        assertArrayEquals(CharArray(snapshot.size),snapshot)
        assertThrows(BackupProtectionRequired::class.java){BackupProtection.Full.authorized("weak".toCharArray())}
    }
}
