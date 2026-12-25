package io.legado.app.help.storage

import cn.hutool.crypto.symmetric.AES
import io.legado.app.utils.MD5Utils
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ArchiveTransferCipherTest {
    @Test fun exactLegacyHutoolMd5AndAesInteroperabilityAcrossIndependentDevices() {
        // Use the project's real MD5Utils and actual pinned Hutool AES, not a fake algorithm.
        for(password in listOf("", "ascii synthetic old pass", "旧档案口令🌏𠮷", "e\u0301 and é","  exact spaces  ")) {
            val legacy=AES(MD5Utils.md5Encode(password).encodeToByteArray(0,16))
            val passwordChars=password.toCharArray()
            val payloads=listOf("", "synthetic configuration", "{\"header\":\"假资料🌏𠮷\",\"token\":\"fake\"}")
            ArchiveTransferCipher.fromPassword(passwordChars).use { archive ->
                for(payload in payloads){
                    val cipher=archive.encrypt(payload)
                    assertEquals(legacy.encryptBase64(payload),cipher)
                    assertEquals(payload,legacy.decryptStr(cipher))
                    assertEquals(payload,archive.decrypt(legacy.encryptBase64(payload)))
                }
            }
            assertArrayEquals(password.toCharArray(),passwordChars)
        }
    }

    @Test fun noWrongKeyPlaintextEncodingGuessOrUseAfterClose() {
        val password="separate synthetic archive 🌏 key".toCharArray()
        val localKey="totally different local device key".toCharArray()
        val payload="{\"fixture\":\"archive input 秘密\",\"value\":12345}"
        ArchiveTransferCipher.fromPassword(password).use { archive->
            ArchiveTransferCipher.fromPassword(localKey).use { local->
                val incoming=archive.encrypt(payload)
                assertThrows(IOException::class.java){local.decrypt(incoming)}
                assertEquals(payload,archive.decrypt(incoming))
                val localCipher=local.encrypt("local durable receipt only")
                assertThrows(IOException::class.java){archive.decrypt(localCipher)}
                assertEquals("local durable receipt only",local.decrypt(localCipher))
                for(malformed in listOf(payload, incoming+"\n", incoming.removeSuffix("="), "00", "AAAAAAAAAAAAAAAAAAAAAA==")){
                    if(malformed==incoming)continue
                    assertThrows(IOException::class.java){archive.decrypt(malformed)}
                }
                archive.close()
                assertThrows(IllegalStateException::class.java){archive.decrypt(incoming)}
                assertThrows(IllegalStateException::class.java){archive.encrypt(payload)}
                // Independent durable local consumer still works after archive key release.
                assertEquals("local durable receipt only",local.decrypt(localCipher))
            }
        }
    }
}
