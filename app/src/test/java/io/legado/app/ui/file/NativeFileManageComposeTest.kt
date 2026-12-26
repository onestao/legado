package io.legado.app.ui.file

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import io.legado.app.R
import io.legado.app.constant.AppConst
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.nio.file.Files
import java.time.Duration

/** Actual FileManage Activity/Compose host and disposable real files.
 * No external intent is launched outside Robolectric, no user's local files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-w390dp-h820dp-mdpi", application = Application::class, manifest = Config.NONE,
    shadows = [HostFileManageOs::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeFileManageComposeTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
    }

    @After fun stopHostFileSyscalls() = HostFileManageOs.stop()

    private fun fixtureRoot() = File(app.filesDir.canonicalFile, "file-manager-fixture").apply {
        check(mkdir()) { "native fixture requires an empty private test root" }
        HostFileManageOs.start(this)
        // Verify the test boundary itself, before observing product UI. The
        // original inode remains open when its name is replaced; actual lstat
        // never follows a symlink; directory open and errno are genuine.
        val probe = File(this, "syscall-probe").apply { writeText("old") }
        val moved = File(this, "syscall-probe-moved")
        val link = File(this, "syscall-probe-link")
        val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
            OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC
        val rootStamp = FileManageStamp.at(this)
        assertTrue(rootStamp.directory && rootStamp.supported)
        val parentFd = Os.open(absolutePath, flags, 0)
        try {
            assertTrue(rootStamp.sameDirectory(FileManageStamp.from(Os.fstat(parentFd))))
            val original = FileManageStamp.at(probe)
            assertTrue(original.regular && original.supported)
            val fd = Os.open(probe.absolutePath, flags, 0)
            try {
                assertEquals(original, FileManageStamp.from(Os.fstat(fd)))
                assertTrue(probe.renameTo(moved))
                probe.writeText("new")
                assertEquals(original.inode, Os.fstat(fd).st_ino)
                assertNotEquals(original.inode, Os.lstat(probe.absolutePath).st_ino)
                Files.createSymbolicLink(link.toPath(), moved.toPath())
                assertTrue(OsConstants.S_ISLNK(Os.lstat(link.absolutePath).st_mode))
                try {
                    val unexpected = Os.open(link.absolutePath, flags, 0)
                    Os.close(unexpected)
                    fail("O_NOFOLLOW must reject the fixture symlink")
                } catch (error: ErrnoException) {
                    assertEquals(OsConstants.ELOOP, error.errno)
                }
            } finally {
                Os.close(fd)
            }
        } finally {
            Os.close(parentFd)
            Files.deleteIfExists(link.toPath())
            Files.deleteIfExists(moved.toPath())
            Files.deleteIfExists(probe.toPath())
        }
        try {
            Os.lstat(probe.absolutePath)
            fail("actual missing fixture entry must return ENOENT")
        } catch (error: ErrnoException) {
            assertEquals(OsConstants.ENOENT, error.errno)
        }
    }

    private fun installFileProviderFixture() {
        // Config.NONE deliberately skips manifest registration. Supply only the
        // identical provider metadata and actual app path XML for this private
        // fixture, not a synthetic URI implementation or bypass of FileProvider.
        val provider = ProviderInfo().apply {
            authority = AppConst.authority
            name = FileProvider::class.java.name
            packageName = app.packageName
            exported = false
            grantUriPermissions = true
            metaData = Bundle().apply {
                putInt("android.support.FILE_PROVIDER_PATHS", R.xml.file_paths)
            }
        }
        shadowOf(app.packageManager).addOrUpdateProvider(provider)
    }

    private inner class Host(
        directory: File, private val engine: UiDesignEngine, dark: Boolean,
        private val width: Int, private val height: Int
    ) : AutoCloseable {
        init {
            val mode = if (dark) "2" else "1"
            app.defaultSharedPreferences.edit().putString(PreferKey.themeMode, mode).commit()
            AppConfig.themeMode = mode
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine,
                colorMode = UiDesignColorMode.SEED, seedArgb = 0xff983b42.toInt(), uiFontScale = 10, glass = false))
        }
        private val controller = Robolectric.buildActivity(FileManageActivity::class.java,
            Intent(app, FileManageActivity::class.java).putExtra(FileManageActivity.EXTRA_ROOT_PATH, directory.absolutePath)
                .putExtra(FileManageActivity.EXTRA_TITLE, "Private fixture")).setup()
        val activity get() = controller.get()
        val model get() = ViewModelProvider(activity)[FileManageViewModel::class.java]
        private var modalTransition = false
        private val root get() = activity.findViewById<ViewGroup>(android.R.id.content)
        private val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        private fun views(view: View): List<View> = listOf(view) +
            if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
        private fun nodes(view: View = root, merged: Boolean = false) = views(view).filterIsInstance<ViewRootForTest>()
            .flatMap { it.semanticsOwner.getAllSemanticsNodes(merged) }
        fun tag(tag: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        fun dialogs() = activity.supportFragmentManager.fragments.filterIsInstance<ComposeConfirmDialog>()
            .filter { it.dialog?.window?.decorView?.isAttachedToWindow == true }

        fun settle() {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                val modal = modalTransition || dialogs().isNotEmpty()
                val looper = shadowOf(Looper.getMainLooper())
                if (modal) looper.runOneTask() else looper.idleFor(Duration.ofMillis(16))
                activity.supportFragmentManager.executePendingTransactions()
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)
                frame.eraseColor(0)
                root.draw(Canvas(frame))
                // DialogFragment owns a separate Window. Drawing only the
                // Activity leaves its Compose semantics unmeasured in this
                // paused native Robolectric host.
                dialogs().forEach { dialog ->
                    dialog.dialog?.window?.decorView?.takeIf(View::isAttachedToWindow)?.let { view ->
                        view.measure(View.MeasureSpec.makeMeasureSpec(width - 24, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height - 48, View.MeasureSpec.AT_MOST))
                        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                        view.draw(Canvas(frame))
                    }
                }
                Snapshot.sendApplyNotifications()
            }
        }

        fun await(label: String, predicate: () -> Boolean) {
            repeat(100) {
                settle()
                if (predicate()) return
                Thread.sleep(20)
            }
            fail("missing actual $label; semantics=${nodes().map { it.config }}; dialogs=" +
                dialogs().map { dialog ->
                    val view = checkNotNull(dialog.dialog?.window?.decorView)
                    "size=${view.width}x${view.height}; merged=${nodes(view, true).map { it.config }};" +
                        " unmerged=${nodes(view).map { it.config }}"
                })
        }
        fun row(name: String) = "file-row:$name"
        fun waitRow(name: String) = await("row $name") { tag(row(name)) != null }
        fun click(tag: String) {
            await("click $tag") { this.tag(tag)?.config?.getOrNull(SemanticsActions.OnClick)?.action != null }
            assertTrue(checkNotNull(this.tag(tag)?.config?.getOrNull(SemanticsActions.OnClick)?.action)())
        }
        fun search(text: String) {
            val search = checkNotNull(tag("file-search"))
            assertTrue(checkNotNull(search.config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString(text)))
        }
        fun delete(name: String) {
            modalTransition = true
            click("file-delete:$name")
            await("actual confirm dialog") { dialogs().isNotEmpty() }
            modalTransition = false
        }
        fun confirm(label: Int) {
            fun action(): (() -> Boolean)? {
                val dialog = dialogs().lastOrNull()?.dialog?.window?.decorView ?: return null
                // The actual action's Text is a child of its clickable
                // button in the unmerged tree. Use the accessibility-merged
                // node of the visible, enabled dialog action, not its callback.
                val candidates = nodes(dialog, merged = true).filter { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == activity.getString(label) } == true &&
                        node.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
                        node.config.getOrNull(SemanticsProperties.Disabled) == null &&
                        node.boundsInRoot.width >= 40f && node.boundsInRoot.height >= 40f
                }
                check(candidates.size <= 1) { "Multiple visible dialog actions for label ${activity.getString(label)}" }
                return candidates.singleOrNull()?.config?.getOrNull(SemanticsActions.OnClick)?.action
            }
            await("dialog action") { action() != null }
            modalTransition = true
            assertTrue(checkNotNull(action())())
            await("dialog dismissed") { dialogs().isEmpty() }
            modalTransition = false
        }
        fun notice() = tag("file-operation-notice")?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
        fun screenshot(name: String) {
            System.getProperty("native.qa.preview.dir")?.let { path ->
                settle()
                File(path).mkdirs()
                File(File(path), "$name-$engine-$width.png").outputStream().use {
                    assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        }
        fun recreate() { controller.recreate() }
        override fun close() {
            controller.pause().stop().destroy()
            frame.recycle()
        }
    }

    @Test fun materialBrowseSearchOpenAndExactConfirmedDelete() {
        installFileProviderFixture()
        val root = fixtureRoot()
        val sub = File(root, "chapter").apply { check(mkdir()) }
        val target = File(sub, "keep-name.txt").apply { writeText("private target") }
        val other = File(sub, "other.txt").apply { writeText("private sentinel") }
        val same = File(root, target.name).apply { writeText("other directory") }
        val hidden = File(root, ".backup").apply { check(mkdir()) }
        val backup = File(hidden, "protected.txt").apply { writeText("never enumerate or delete") }
        Host(root, UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820).use { host ->
            host.waitRow("chapter")
            assertNull(host.tag(host.row(".backup")))
            host.click(host.row("chapter"))
            host.waitRow(target.name)
            host.search("keep-name")
            host.await("filtered row only") { host.tag(host.row(target.name)) != null && host.tag(host.row(other.name)) == null }
            host.screenshot("file-manager-search")
            host.click(host.row(target.name))
            host.await("actual ACTION_VIEW") {
                shadowOf(host.activity).peekNextStartedActivity()?.action == Intent.ACTION_VIEW
            }
            val intent = checkNotNull(shadowOf(host.activity).nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(FileProvider.getUriForFile(app, AppConst.authority, target), intent.data)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            host.delete(target.name)
            host.confirm(R.string.cancel)
            assertTrue(target.exists())
            host.delete(target.name)
            host.confirm(R.string.delete)
            host.await("actual selected file removed") { !target.exists() && host.tag(host.row(target.name)) == null }
            assertEquals("private sentinel", other.readText())
            assertEquals("other directory", same.readText())
            assertEquals("never enumerate or delete", backup.readText())
            host.search("")
            host.waitRow(other.name)
            host.click("file-breadcrumb:root")
            host.waitRow(same.name)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun miuixDarkFalseDeleteAndDirectoryFailureRetryStayExplicit() {
        val root = fixtureRoot()
        val occupied = File(root, "occupied").apply { check(mkdir()) }
        val sentinel = File(occupied, "sentinel.txt").apply { writeText("must not recurse") }
        val child = File(root, "recoverable").apply { check(mkdir()) }
        val text = File(child, "back.txt").apply { writeText("restore folder") }
        val away = File(root, "temporarily-absent")
        Host(root, UiDesignEngine.MIUIX, true, 320, 640).use { host ->
            host.waitRow(occupied.name)
            host.delete(occupied.name)
            host.confirm(R.string.delete)
            val expected = app.getString(R.string.file_manage_delete_failed, occupied.name)
            host.await("actual File.delete false and visible error") {
                host.notice() == expected && host.tag(host.row(occupied.name)) != null
            }
            assertEquals("must not recurse", sentinel.readText())
            host.screenshot("file-manager-delete-failed")
            host.click(host.row(child.name))
            host.waitRow(text.name)
            assertTrue(child.renameTo(away))
            host.model.reload()
            host.await("folder listing failure not empty") { host.tag("file-retry") != null }
            assertNull(host.tag(host.row(text.name)))
            host.screenshot("file-manager-retry")
            assertTrue(away.renameTo(child))
            host.click("file-retry")
            host.waitRow(text.name)
            assertEquals("restore folder", text.readText())
        }
    }

    @Test fun samePathReplacementWhileConfirmationOpenCannotDeleteEitherOwner() {
        val root = fixtureRoot()
        val target = File(root, "same.txt").apply { writeText("accepted original") }
        val moved = File(root, "original-renamed.txt")
        Host(root, UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820).use { host ->
            host.waitRow(target.name)
            host.delete(target.name)
            // Actual local inode replacement after the original explicit prompt.
            assertTrue(target.renameTo(moved))
            target.writeText("replacement")
            host.confirm(R.string.delete)
            host.await("replacement rejected visibly") { host.notice() == app.getString(R.string.file_manage_stale_selection) }
            assertEquals("accepted original", moved.readText())
            assertEquals("replacement", target.readText())
            host.click("file-notice-refresh")
            host.waitRow(moved.name)
            host.waitRow(target.name)
        }
    }

    @Test fun recreatedBrowserRetainsScopeAndNeverReusesOldConfirmation() {
        val root = fixtureRoot()
        val one = File(root, "one").apply { check(mkdir()) }
        val file = File(one, "same.txt").apply { writeText("nested accepted") }
        val outside = File(root, "same.txt").apply { writeText("same name different directory") }
        Host(root, UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820).use { host ->
            host.waitRow("one")
            host.click(host.row("one"))
            host.waitRow(file.name)
            host.search("same")
            host.delete(file.name)
            host.recreate()
            host.await("same nested scope and search after activity recreation") {
                host.tag("file-breadcrumb:0") != null && host.tag(host.row(file.name)) != null &&
                    host.tag("file-search")?.config?.getOrNull(SemanticsProperties.EditableText)?.text == "same"
            }
            assertEquals(one.canonicalFile, host.model.lastDir)
            host.await("old transient callback dialog dismissed") { host.dialogs().isEmpty() }
            assertEquals("nested accepted", file.readText())
            // While a real new dialog is open, a folder/generation change
            // invalidates its ticket, even though another row has the same name.
            host.delete(file.name)
            host.model.goRoot()
            host.confirm(R.string.delete)
            host.await("stale generation refused") { host.notice() == app.getString(R.string.file_manage_stale_selection) }
            assertEquals("nested accepted", file.readText())
            assertEquals("same name different directory", outside.readText())
        }
    }

    @Test fun staleListingRowAndSymlinkCannotActOutsideCurrentOwner() {
        val root = fixtureRoot()
        val sub = File(root, "sub").apply { check(mkdir()) }
        val original = File(root, "same.txt").apply { writeText("root row") }
        val second = File(sub, original.name).apply { writeText("nested row") }
        val outside = File(app.filesDir.canonicalFile, "file-manager-outside-fixture.txt").apply { writeText("previously outside") }
        val link = File(root, "linked.txt")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        try {
            Host(root, UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820).use { host ->
                host.waitRow(original.name)
                val stale = checkNotNull(host.tag("file-delete:${original.name}")?.config?.getOrNull(SemanticsActions.OnClick)?.action)
                host.click(host.row("sub"))
                // Old, actually exposed root row action must not retarget new listing.
                stale()
                host.await("stale root row refused") { host.notice() == app.getString(R.string.file_manage_stale_selection) }
                assertTrue(host.dialogs().isEmpty())
                assertEquals("root row", original.readText())
                assertEquals("nested row", second.readText())
                host.click("file-breadcrumb:root")
                host.waitRow(link.name)
                host.click("file-delete:${link.name}")
                host.await("symlink refused") { host.notice() == app.getString(R.string.file_manage_stale_selection) }
                assertTrue(host.dialogs().isEmpty())
                assertTrue(Files.isSymbolicLink(link.toPath()))
                assertEquals("previously outside", outside.readText())
            }
        } finally {
            Files.deleteIfExists(link.toPath())
            outside.delete()
        }
    }
}
