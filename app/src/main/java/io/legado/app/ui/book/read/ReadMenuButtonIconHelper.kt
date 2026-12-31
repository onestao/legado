package io.legado.app.ui.book.read

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import io.legado.app.ui.widget.compose.menuicon.MenuIcon
import io.legado.app.ui.widget.compose.menuicon.MenuIconAssetStore
import io.legado.app.ui.widget.compose.menuicon.MenuIconColors
import io.legado.app.ui.widget.compose.menuicon.MenuIconLocalAsset
import io.legado.app.ui.widget.compose.menuicon.MenuIconScale
import io.legado.app.ui.widget.compose.menuicon.MenuIconView
import io.legado.app.ui.widget.compose.menuicon.validateMenuIconFile
import io.legado.app.utils.externalFiles
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The reader uses the single menu icon loader, including native editor previews.
 * No drawable, bitmap cache or synchronous decoding remains in this adapter. */
object ReadMenuButtonIconHelper {
    internal suspend fun assetStore(context: Context): MenuIconAssetStore = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        assetStore(app, File(app.externalFiles, "readMenuIcons"))
    }

    private fun assetStore(app: Context, directory: File): MenuIconAssetStore =
        MenuIconAssetStore(directory, app.contentResolver,
            validateContent = { file, mime, revision -> validateMenuIconFile(app, file, mime, revision) })

    /** Only a canonical, content-verified app-managed address can be retained
     * between visible mounts. Legacy mutable paths never get a warm receipt.
     * An externally altered managed hash address is invalid, not a new asset. */
    internal suspend fun resolve(context: Context, request: ReaderMenuIconRequest): ReaderMenuAssetResolution? =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val directory = File(app.externalFiles, "readMenuIcons").canonicalFile
            val receipt = assetStore(app, directory).snapshot(request.path) ?: return@withContext null
            val asset = MenuIconLocalAsset(receipt.path, receipt.revision)
            val managedHash = readerMenuManagedHash(directory.path, receipt.path)
            if (managedHash != null && !asset.revision.startsWith("sha256:$managedHash:")) {
                return@withContext null
            }
            ReaderMenuAssetResolution(asset, managedHash != null && request.path == receipt.path)
        }
}

internal data class ReaderMenuAssetResolution(val asset: MenuIconLocalAsset, val verifiedManaged: Boolean)

/** No stat/canonicalization here; both inputs have already been canonicalized
 * on IO by resolve. The digest from the content-addressed filename must match
 * the actual bounded hash receipt before it can be retained. */
internal fun readerMenuManagedHash(canonicalDirectory: String, canonicalPath: String): String? {
    val file = File(canonicalPath)
    if (file.parent != canonicalDirectory) return null
    return MANAGED_READER_ICON_NAME.matchEntire(file.name)?.groupValues?.get(1)
}

private val MANAGED_READER_ICON_NAME =
    Regex("menu-icon-([0-9a-f]{64})\\.(png|jpg|webp|gif|bmp|svg)")

/** Reader-route-owned receipts only; no bitmap/drawable/file object or IO.
 * Called on main by the route and active composition. Known config/reset/detach
 * advances the generation and clears previous addresses before any new draw.
 * Managed addresses are immutable by the app store; external edits are found
 * on each actual active revalidation. Legacy mutable paths cannot reuse. */
internal class ReaderMenuIconReceiptOwner {
    private var generation = 0L
    private val receipts = LinkedHashMap<ReaderMenuIconRequest, MenuIconLocalAsset>()

    fun reset(nextGeneration: Long) {
        generation = nextGeneration
        receipts.clear()
    }

    fun isCurrent(request: ReaderMenuIconRequest) = request.generation == generation

    fun receipt(request: ReaderMenuIconRequest): MenuIconLocalAsset? =
        if (isCurrent(request)) receipts[request] else null

    fun update(request: ReaderMenuIconRequest, resolved: ReaderMenuAssetResolution?) {
        if (!isCurrent(request)) return
        if (resolved?.verifiedManaged != true || resolved.asset.path != request.path) {
            receipts.remove(request)
            return
        }
        receipts[request] = resolved.asset
        while (receipts.size > 32) receipts.remove(receipts.keys.first())
    }
}

private data class ResolvedReaderMenuIcon(
    val request: ReaderMenuIconRequest,
    val asset: MenuIconLocalAsset,
)

/** Fixed slot dimensions, no local IO/effect on inactive prime or builtin.
 * Each actual mount/editor generation resolves a full bounded content digest
 * asynchronously. A replaced request cannot draw a previous receipt, including
 * between a state update and the next execution of produceState. */
@Composable
internal fun ReaderMenuIconContent(
    ref: ReadMenuButtonConfig.ButtonRef,
    @DrawableRes fallbackRes: Int,
    customIconPath: String?,
    customRevision: Long,
    generation: Long,
    isNightTheme: Boolean,
    tint: Color,
    width: Dp,
    height: Dp,
    scale: MenuIconScale,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    receiptOwner: ReaderMenuIconReceiptOwner? = null,
) {
    val fallback = MenuIcon.Painted(painterResource(readerMenuComposeFallbackRes(fallbackRes)))
    val path = readerMenuIconPath(ref, customIconPath, isNightTheme)
    val icon = if (path != null && active) {
        val context = LocalContext.current.applicationContext
        val request = ReaderMenuIconRequest(path, customRevision, generation)
        val retained = receiptOwner?.receipt(request)?.let { ResolvedReaderMenuIcon(request, it) }
        val resolved by produceState<ResolvedReaderMenuIcon?>(retained, request, receiptOwner) {
            // Retain only the already-verified immutable address for this exact
            // route generation and path. Mutable legacy file always starts null.
            value = receiptOwner?.receipt(request)?.let { ResolvedReaderMenuIcon(request, it) }
            val result = try {
                ReadMenuButtonIconHelper.resolve(context, request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Invalid/inaccessible files leave the existing builtin.
                null
            }
            currentCoroutineContext().ensureActive()
            if (receiptOwner == null || receiptOwner.isCurrent(request)) {
                receiptOwner?.update(request, result)
                value = result?.let { ResolvedReaderMenuIcon(request, it.asset) }
            } else value = null
        }
        resolved?.takeIf { it.request == request &&
            (receiptOwner == null || receiptOwner.isCurrent(request)) }
            ?.let { MenuIcon.Local(it.asset, fallback) } ?: fallback
    } else fallback
    MenuIconView(icon, modifier = modifier, colors = MenuIconColors(tint, tint),
        widthDp = width, heightDp = height, scale = scale)
}
