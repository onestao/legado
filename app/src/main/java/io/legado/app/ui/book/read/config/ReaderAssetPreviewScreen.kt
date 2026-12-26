package io.legado.app.ui.book.read.config

import android.os.Build
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.reader.ReaderAsset
import io.legado.app.help.reader.ReaderAssetReferences
import io.legado.app.help.reader.ReaderAssets
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.themeCardColorOrDefault
import io.legado.app.ui.widget.compose.AppManagementScaffold
import io.legado.app.ui.widget.compose.AppNativeSectionSurface
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.util.Locale

/** Only the shell and metadata become Compose. No pagination, gestures,
 * reading state or asset store mutation. Native WebView owns the content renderer. */
@Composable
internal fun ReaderAssetPreviewScreen(asset: ReaderAsset?, info: String, onBack: () -> Unit) {
    AppManagementScaffold(title = asset?.name ?: stringResource(R.string.reader_assets_preview),
        selectedCount = 0, totalCount = 0, onBack = onBack) { palette ->
        val context = LocalContext.current
        val page = if (!AppConfig.isEInkMode && ThemeConfig.hasUsableBgImage(context))
            Color.Transparent else palette.settings.page
        if (asset == null) {
            Box(
                Modifier.fillMaxSize().background(page)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(Modifier.testTag("reader-asset-preview-loading"), color = palette.settings.accent)
            }
        } else {
            val style = rememberAppDialogStyle()
            val background = context.themeCardColorOrDefault()
            val foreground = context.primaryTextColor
            val sample = stringResource(R.string.reader_assets_font_sample)
            val html = remember(asset, sample, background, foreground) {
                readerAssetPreviewHtml(asset, sample, background, foreground)
            }
            Column(
                Modifier.fillMaxSize().background(page)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AppNativeSectionSurface(palette.settings) {
                    Text(info, Modifier.fillMaxWidth().padding(14.dp).testTag("reader-asset-preview-info"),
                        style = MaterialTheme.typography.bodyMedium, color = palette.settings.secondaryText)
                }
                // A changed identity gets a fresh, separately authorized native
                // renderer; recomposition of the same document does not recreate it.
                key(asset.id) {
                    AndroidView(
                        factory = { previewContext ->
                            WebView(previewContext).apply {
                                id = R.id.preview
                                if (Build.VERSION.SDK_INT >= 26) {
                                    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                                }
                                settings.apply {
                                    javaScriptEnabled = false
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    blockNetworkLoads = true
                                }
                                val exactUrl = ReaderAssetReferences.url(asset.id)
                                webViewClient = object : WebViewClient() {
                                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                                        // The actual local asset reader is unchanged. Never
                                        // serve another asset or external URL from this preview.
                                        val resource = if (request.url.toString() == exactUrl &&
                                            (request.method == "GET" || request.method == "HEAD")) runCatching {
                                            ReaderAssets.resource(exactUrl, request.method == "HEAD")
                                        }.getOrNull() else null
                                        return resource?.let {
                                            WebResourceResponse(it.mimeType, it.encoding, it.statusCode, it.reasonPhrase, it.headers, it.stream)
                                        } ?: WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
                                    }
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                                    @Suppress("DEPRECATION")
                                    override fun shouldOverrideUrlLoading(view: WebView, url: String) = true
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().weight(1f)
                            .clip(RoundedCornerShape(style.panelRadius)).testTag("reader-asset-preview-web"),
                        onRelease = { view -> view.stopLoading(); view.destroy() },
                        update = { view ->
                            view.setBackgroundColor(background)
                            if (view.tag != html) {
                                view.tag = html
                                view.loadDataWithBaseURL("https://reader-assets-preview.epub.local/", html, "text/html", "UTF-8", null)
                            }
                        }
                    )
                }
            }
        }
    }
}

/** The old image/font preview HTML is preserved, with escaped name/sample via Jsoup. */
internal fun readerAssetPreviewHtml(asset: ReaderAsset, fontSample: String, background: Int, foreground: Int): String {
    require(ReaderAssetReferences.validId(asset.id))
    require(asset.kind == "image" || asset.kind == "font")
    val doc = Document.createShell("")
    doc.head().appendElement("meta").attr("name", "viewport").attr("content", "width=device-width,initial-scale=1")
    val family = ReaderAssetReferences.fontFamily(asset.id)
    val bg = String.format(Locale.ROOT, "#%06x", background and 0xffffff)
    val fg = String.format(Locale.ROOT, "#%06x", foreground and 0xffffff)
    doc.head().appendElement("style").appendText(
        "html,body{margin:0;min-height:100%;box-sizing:border-box;}body{padding:24px;background:$bg;color:$fg;}" +
            "img{display:block;max-width:100%;max-height:80vh;margin:auto;object-fit:contain;}" +
            ReaderAssetReferences.fontCss(family) + "p{font-family:'$family',serif;font-size:24px;line-height:1.8;white-space:pre-wrap;}")
    if (asset.kind == "image") doc.body().appendElement("img")
        .attr("src", ReaderAssetReferences.url(asset.id)).attr("alt", asset.name)
    else doc.body().appendElement("p").text(fontSample)
    return doc.outerHtml()
}
