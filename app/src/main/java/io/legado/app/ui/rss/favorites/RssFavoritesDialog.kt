package io.legado.app.ui.rss.favorites

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssStar
import io.legado.app.ui.widget.compose.AppDialogFrame
import io.legado.app.ui.widget.compose.AppDialogSize
import io.legado.app.ui.widget.compose.AppRuleFieldSpacer
import io.legado.app.ui.widget.compose.AppRuleTextField
import io.legado.app.ui.widget.compose.ComposeDialogFragment
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.toMiuixPalette

/** Shared real RSS/video favorite options, using the selected native component engine. */
class RssFavoritesDialog() : ComposeDialogFragment() {
    override val dialogSize: AppDialogSize = AppDialogSize.Form

    constructor(rssArticle: RssArticle) : this() {
        arguments = Bundle().apply {
            putString("title", rssArticle.title)
            putString("group", rssArticle.group)
        }
    }

    constructor(rssStar: RssStar) : this() {
        arguments = Bundle().apply {
            putString("title", rssStar.title)
            putString("group", rssStar.group)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val args = arguments ?: return View(requireContext()).apply {
            // Failed/restored arguments must never expose edit or delete actions.
            post { dismissAllowingStateLoss() }
        }
        val originalTitle = args.getString("title")
        val originalGroup = args.getString("group")
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                var title by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(originalTitle.orEmpty())) }
                var group by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(originalGroup.orEmpty())) }
                LegadoComposeTheme {
                    val style = rememberAppDialogStyle()
                    val palette = style.toMiuixPalette()
                    AppDialogFrame(
                        title = stringResource(R.string.favorites),
                        content = {
                            Column {
                                AppRuleTextField(title, { title = it }, stringResource(R.string.title), singleLine = false, minLines = 1, maxLines = 4, style = style)
                                AppRuleFieldSpacer()
                                AppRuleTextField(group, { group = it }, stringResource(R.string.group_name), singleLine = true, style = style)
                            }
                        },
                        actions = {
                            LegadoMiuixActionButton(stringResource(R.string.delete), palette,
                                onClick = { callback?.deleteFavorite(); dismiss() }, danger = true, minHeight = 48.dp)
                            Spacer(Modifier.width(6.dp))
                            LegadoMiuixActionButton(stringResource(R.string.cancel), palette, onClick = { dismiss() }, minHeight = 48.dp)
                            Spacer(Modifier.width(6.dp))
                            LegadoMiuixActionButton(stringResource(R.string.ok), palette, onClick = {
                                callback?.updateFavorite(title.text.takeIf { it.isNotBlank() } ?: originalTitle,
                                    group.text.takeIf { it.isNotBlank() } ?: originalGroup)
                                dismiss()
                            }, primary = true, minHeight = 48.dp)
                        }
                    )
                }
            }
        }
    }

    val callback get() = (parentFragment as? Callback) ?: (activity as? Callback)

    interface Callback {
        fun updateFavorite(title: String?, group: String?)
        fun deleteFavorite()
    }
}
