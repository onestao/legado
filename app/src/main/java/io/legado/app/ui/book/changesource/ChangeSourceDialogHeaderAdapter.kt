package io.legado.app.ui.book.changesource

import android.content.Context
import android.util.TypedValue
import android.util.SparseArray
import android.os.Bundle
import android.os.Parcelable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.SearchView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnAttach
import io.legado.app.R

/** One actual native search input per dialog view, mounted only while expanded.
 * The collapsed control belongs to RouteHeader/MenuIconView, not a hidden native
 * menu. The caller owns the dialog view lifetime and the existing screen() call. */
internal class ChangeSourceDialogHeaderAdapter(
    context: Context,
    private val ownerCurrent: () -> Boolean,
    private val onQueryChanged: (String?) -> Unit,
) {
    private val searchView = SearchView(toolbarContext(context)).apply {
        id = R.id.menu_screen
        // This per-view owner explicitly saves/restores the actual native
        // hierarchy. Prevent AndroidView's parent hierarchy from doing it again.
        isSaveFromParentEnabled = false
    }
    private val activation = ChangeSourceSearchActivationGate()
    private var host: FrameLayout? = null
    private var restoreFocus = false
    private var pendingFocus = false
    private var pendingRestore: Bundle? = null
    private var restoringNativeState = false
    var expanded by mutableStateOf(false)
        private set

    init {
        searchView.setOnCloseListener {
            if (hasAttachedHost()) {
                activation.invalidate()
                host?.visibility = View.INVISIBLE
                restoreFocus = false
                pendingFocus = false
                pendingRestore = null
                expanded = false
            }
            false // Original listener permits native collapse/clear-focus.
        }
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = false

            override fun onQueryTextChange(newText: String?): Boolean {
                if (!restoringNativeState && isCurrentHost() && expanded) onQueryChanged(newText)
                return false
            }
        })
    }

    fun openSearch() {
        if (activation.disposed || !ownerCurrent() || expanded) return
        activation.invalidate()
        expanded = true
        // A close/open in one composition frame may reuse the same host.
        host?.let { scheduleActivation(it, false) }
    }

    /** Same actual search widget state on Fragment saved-instance recreation;
     * never store it in preferences or carry it into a different dialog. */
    fun saveState(): Bundle {
        pendingRestore?.let { return Bundle(it) }
        val nativeState = SparseArray<Parcelable>()
        searchView.saveHierarchyState(nativeState)
        return Bundle().apply {
            putBoolean("expanded", expanded)
            putString("query", searchView.query?.toString().orEmpty())
            putBoolean("focus", pendingFocus || restoreFocus ||
                searchView.findViewById<View>(androidx.appcompat.R.id.search_src_text)?.hasFocus() == true)
            putSparseParcelableArray("native", nativeState)
        }
    }

    fun restoreState(saved: Bundle?) {
        if (activation.disposed || expanded || saved?.getBoolean("expanded") != true) return
        pendingRestore = Bundle(saved).apply { classLoader = searchView.javaClass.classLoader }
        activation.invalidate()
        expanded = true
    }

    /** An activation posted before a lifecycle pause may have been rejected.
     * Retry only an actually pending input/restore, never reopen an already
     * active keyboard just because the dialog regained focus. */
    fun ownerResumed() {
        val current = host ?: return
        if (!activation.disposed && expanded &&
            (searchView.isIconified || current.visibility != View.VISIBLE || pendingFocus || pendingRestore != null)) {
            scheduleActivation(current, pendingFocus)
        }
    }

    @Composable
    fun SearchInput() {
        AndroidView(
            factory = ::createHost,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            onReset = null,
            onRelease = ::releaseHost,
        )
    }

    private fun hasAttachedHost(): Boolean =
        !activation.disposed && host?.let {
            it.isAttachedToWindow && searchView.parent === it
        } == true

    private fun isCurrentHost(): Boolean = ownerCurrent() && hasAttachedHost()

    private fun createHost(context: Context): FrameLayout {
        val old = host
        val focused = searchView.findViewById<View>(androidx.appcompat.R.id.search_src_text)
            ?.hasFocus() == true || restoreFocus || pendingFocus
        restoreFocus = false
        pendingFocus = focused
        // Only our own host may own this actual native business input.
        if (old != null && searchView.parent === old) old.removeView(searchView)
        check(searchView.parent == null)
        val next = FrameLayout(context).apply {
            // A newly mounted iconified SearchView must not draw a second
            // collapsed native glyph before its actual expansion.
            visibility = if (searchView.isIconified) View.INVISIBLE else View.VISIBLE
        }
        host = next
        if (activation.disposed) return next
        next.addView(searchView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        scheduleActivation(next, focused)
        return next
    }

    private fun scheduleActivation(next: FrameLayout, focused: Boolean) {
        if (focused) pendingFocus = true
        val epoch = activation.capture()
        next.doOnAttach {
            searchView.post {
                if (!activation.canActivate(epoch, expanded, ownerCurrent(),
                        host === next && hasAttachedHost())) return@post
                val shouldRestore = pendingFocus
                pendingFocus = false
                next.visibility = View.VISIBLE
                val saved = pendingRestore
                if (saved != null) {
                    pendingRestore = null
                    restoringNativeState = true
                    try {
                        // A platform/variant hierarchy may be incompatible after
                        // recreation. Keep the exact saved string as a fallback.
                        @Suppress("DEPRECATION")
                        val native = try {
                            saved.getSparseParcelableArray<Parcelable>("native")
                        } catch (_: RuntimeException) { null }
                        if (native != null) {
                            try {
                                searchView.restoreHierarchyState(native)
                            } catch (_: RuntimeException) {
                                // Query and expanded state below remain authoritative.
                            }
                        }
                        if (searchView.isIconified) searchView.isIconified = false
                        val query = saved.getString("query").orEmpty()
                        if (searchView.query?.toString() != query) searchView.setQuery(query, false)
                        if (saved.getBoolean("focus")) {
                            searchView.findViewById<View>(androidx.appcompat.R.id.search_src_text)?.requestFocus()
                        } else {
                            searchView.clearFocus()
                        }
                    } finally {
                        restoringNativeState = false
                    }
                    // Refresh the local filter once for the restored string,
                    // including an empty query, after native state is consistent.
                    if (isCurrentHost() && expanded) onQueryChanged(searchView.query?.toString())
                } else if (searchView.isIconified) {
                    // Native onSearchClicked path: update visibility, focus actual
                    // SearchAutoComplete and request its IME via AppCompat.
                    searchView.isIconified = false
                } else if (shouldRestore) {
                    searchView.findViewById<View>(androidx.appcompat.R.id.search_src_text)
                        ?.requestFocus()
                }
            }
        }
    }

    private fun releaseHost(released: FrameLayout) {
        if (host !== released) return
        if (searchView.parent === released) {
            restoreFocus = expanded && (pendingFocus || searchView.findViewById<View>(
                androidx.appcompat.R.id.search_src_text)?.hasFocus() == true)
            pendingFocus = false
            released.removeView(searchView)
        }
        host = null
    }

    fun dispose() {
        if (activation.disposed) return
        activation.dispose()
        searchView.setOnCloseListener(null)
        searchView.setOnQueryTextListener(null)
        searchView.clearFocus()
        host?.let(::releaseHost)
        expanded = false
        restoreFocus = false
        pendingFocus = false
        pendingRestore = null
    }

    companion object {
        // The old XML Toolbar wraps its context with ?attr/actionBarStyle;
        // SupportMenuInflater builds the actionView with that themed context.
        private fun toolbarContext(context: Context): Context {
            val value = TypedValue()
            return if (context.theme.resolveAttribute(androidx.appcompat.R.attr.actionBarStyle,
                    value, true) && value.resourceId != 0)
                ContextThemeWrapper(context, value.resourceId) else context
        }
    }
}
