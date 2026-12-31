package io.legado.app.ui.widget.compose.menuicon

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Synthetic local decoder witness; never contacts any network or external provider. */
@RunWith(AndroidJUnit4::class)
class MenuIconValidationDeviceTest {
    @Test fun validPngStagingDecodesAndInvalidBytesDoNotPublishOrCache() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val valid = File.createTempFile("menu-icon-valid-", ".part", context.cacheDir)
        val invalid = File.createTempFile("menu-icon-invalid-", ".part", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.RED)
                valid.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            invalid.writeText("not an image")
            assertTrue(validateMenuIconFile(context, valid, "image/png", "synthetic-valid"))
            assertFalse(validateMenuIconFile(context, invalid, "image/png", "synthetic-invalid"))
            assertFalse(validateMenuIconFile(context, valid, "application/octet-stream", "synthetic-unsupported"))
            val keys = requireNotNull(MenuIconDependencies.get(context).memoryCache).keys
            assertTrue(keys.none { it.key.contains(valid.name) || it.key.contains(invalid.name) })
        } finally {
            valid.delete()
            invalid.delete()
        }
    }
}
