@file:Suppress("DEPRECATION")

package io.legado.app.ui.rss.article

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.view.inputmethod.InputMethodManager
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeaderAnchor
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentStatePagerAdapter
import androidx.lifecycle.lifecycleScope
import androidx.viewpager.widget.ViewPager
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.RssSource
import io.legado.app.databinding.ActivityRssArtivlesBinding
import io.legado.app.help.source.removeSortCache
import io.legado.app.help.source.sortUrls
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.rss.source.edit.RssSourceEditActivity
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.dialog.VariableDialog
import io.legado.app.utils.*
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val RSS_HEADER_OVERFLOW = 0x52fd

class RssSortActivity : VMBaseActivity<ActivityRssArtivlesBinding, RssSortViewModel>(),
    VariableDialog.Callback {

    // Native predictive root Back is deliberately not opted in without device evidence.
    override val usePlatformRootBack: Boolean get() = false
    override val binding by viewBinding(ActivityRssArtivlesBinding::inflate)
    override val viewModel by viewModels<RssSortViewModel>()

    private val epoch = RssSortEpoch()
    private var routeLease = RssOwnerLease()
    private lateinit var request: RssSortRequest
    private var generation = 0L
    private var published: RssSortRequest? = null
    private var returnRoute: RssSortSelection? = null
    private var desiredSelection: RssSortSelection? = null
    private var loadJob: Job? = null
    private var variableJob: Job? = null
    private var operationJob: Job? = null
    private var needsLoad = true
    private var resumed = false
    private var exiting = false
    private var searchView: SearchView? = null
    private var draft = ""
    private var draftOpen by mutableStateOf(false)
    private var shouldFocusSearch by mutableStateOf(false)
    private var headerTitle by mutableStateOf("")
    private var headerSearchVisible by mutableStateOf(false)
    private var headerOverflowVisible by mutableStateOf(false)
    private var headerPopup: ModernActionPopup.Handle? = null
    private var headerPopupEpoch = 0L
    private var modal: DialogFragment? = null
    private var variableOwner: Pair<Long, String>? = null

    // Dedicated result launcher: only its outstanding owner may reload a route.
    private var editorOwner: RssSortRequest? = null
    private var editorGeneration: Long? = null
    private var editorAbandoned = false
    private val editSourceResult = registerForActivityResult(
        StartActivityContract(RssSourceEditActivity::class.java)
    ) { result ->
        val owner = editorOwner
        val ownerGeneration = editorGeneration
        editorOwner = null
        editorGeneration = null
        editorAbandoned = false
        if (result.resultCode == RESULT_OK && owner != null && ::request.isInitialized && owner == request &&
            ownerGeneration == generation && alive()) {
            rebuild(request, currentSelection() ?: desiredSelection)
        }
    }

    private var visibleSorts by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var selectedTab by mutableIntStateOf(0)

    private fun alive() = !exiting && !isDestroyed && !isFinishing
    private fun canPublish(token: Long) =
        alive() && resumed && !supportFragmentManager.isStateSaved && epoch.owns(token)
    private fun ready() = canPublish(generation) && published == request && !needsLoad

    private fun currentSelection(): RssSortSelection? = published?.let {
        if (it != request) null else RssSortSelection(
            it, binding.viewPager.currentItem, visibleSorts.getOrNull(binding.viewPager.currentItem)
        )
    }

    private fun readRequest(intent: Intent) = RssSortRequest(
        intent.getStringExtra("sourceUrl"), intent.getStringExtra("sortUrl"),
        intent.getStringExtra("key")?.takeIf { it.isNotBlank() },
        intent.getBooleanExtra("pureSearch", false)
    )

    private fun persistRequest() {
        intent.putExtra("sourceUrl", request.source)
        intent.putExtra("sortUrl", request.sort)
        intent.putExtra("key", request.query)
        intent.putExtra("pureSearch", request.pure)
        intent.putExtra("focusSearch", false)
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        request = savedInstanceState?.let { readSelection(it, "REQUEST") }?.request ?: readRequest(intent)
        generation = epoch.next()
        savedInstanceState?.let { state ->
            (readSelection(state, "CURRENT") ?: readLegacySelection(state))?.takeIf { it.request == request }?.let {
                desiredSelection = it
            }
            readSelection(state, "RETURN")?.takeIf {
                !request.pure && it.request == request.clearSearch()
            }?.let { returnRoute = it }
            draft = state.getString("RSS_DRAFT").orEmpty()
            draftOpen = state.getBoolean("RSS_DRAFT_OPEN")
            // The dedicated registry callback has no echo. Only a saved exact
            // request (and a non-abandoned launcher) may reload after recreation.
            if (state.getBoolean("RSS_EDITOR_PENDING")) {
                val savedOwner = readSelection(state, "EDITOR")?.request
                editorOwner = savedOwner ?: request
                editorAbandoned = state.getBoolean("RSS_EDITOR_ABANDONED") || savedOwner != request
                editorGeneration = generation.takeUnless { editorAbandoned }
            }
        }
        shouldFocusSearch = savedInstanceState == null && intent.getBooleanExtra("focusSearch", false)
        persistRequest()
        // Restore route/index ourselves, not old FragmentStatePagerAdapter state.
        binding.viewPager.isSaveFromParentEnabled = false
        closeUnownedDialogs()
        detachArticles()
        binding.viewPager.gone()
        binding.tabsContainer.gone()
        binding.tabsContainer.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.tabsContainer.setContent {
            LegadoComposeTheme {
                RssNativeSortTabs(visibleSorts.map { it.first }, selectedTab) { index ->
                    if (ready() && index in visibleSorts.indices) binding.viewPager.currentItem = index
                }
            }
        }
        binding.viewPager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                if (ready() && visibleSorts.isNotEmpty()) {
                    selectedTab = position.coerceIn(0, visibleSorts.lastIndex)
                }
            }
        })
        onBackPressedDispatcher.addCallback(this) { handleBack() }
        initRouteHeader()
    }

    override fun onPostResume() {
        super.onPostResume()
        resumed = true
        // Restored ReadRecordDialog constructor does not persist origin. Never expose
        // an ownerless restored dialog (which would otherwise allow global deletion).
        closeUnownedDialogs()
        if (needsLoad) launchLoad() else refreshRouteHeader()
        if (draftOpen || shouldFocusSearch) restoreDraft()
    }

    override fun onPause() {
        resumed = false
        closeHeaderPopup()
        refreshRouteHeader()
        if (loadJob?.isActive == true) {
            loadJob?.cancel()
            loadJob = null
            generation = epoch.next()
            needsLoad = true
        }
        variableJob?.cancel()
        variableJob = null
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // An external request is a new visit, even when its source matches. Only
        // this host's local search transition retains the previous category.
        closeOwnedDialogs()
        editorGeneration = null
        editorAbandoned = editorOwner != null
        returnRoute = null
        discardDraft()
        shouldFocusSearch = intent.getBooleanExtra("focusSearch", false)
        rebuild(readRequest(intent), null)
    }

    private fun rebuild(next: RssSortRequest, selection: RssSortSelection?) {
        if (!alive()) return
        loadJob?.cancel()
        loadJob = null
        variableJob?.cancel()
        variableJob = null
        invalidateRoute()
        routeLease = RssOwnerLease()
        generation = epoch.next()
        request = next
        desiredSelection = selection?.takeIf { it.request == next }
        persistRequest()
        needsLoad = true
        published = null
        closeHeaderPopup()
        searchView?.isEnabled = false
        binding.viewPager.gone()
        binding.tabsContainer.gone()
        if (canPublish(generation)) launchLoad()
        refreshRouteHeader()
    }

    private fun invalidateRoute() {
        routeLease.revoke()
        // Cancel actual current child work before a new shared VM can be published.
        supportFragmentManager.fragments.filterIsInstance<RssArticlesFragment>()
            .forEach { it.invalidateOwnedRoute() }
        (modal as? ReadRecordDialog)?.invalidateHost()
    }

    private fun detachArticles() {
        binding.viewPager.adapter = null
        supportFragmentManager.fragments.filter {
            it is RssArticlesFragment && it.id == binding.viewPager.id
        }.takeIf { it.isNotEmpty() }?.let { old ->
            supportFragmentManager.beginTransaction().apply { old.forEach { remove(it) } }.commitNow()
        }
    }

    private fun launchLoad() {
        val token = generation
        val snapshot = request
        if (!needsLoad || !canPublish(token) || loadJob?.isActive == true) return
        // Detach the old articles BEFORE publishing a different source into their shared VM.
        // Remove any restored articles belonging to this pager before installing a fresh adapter.
        detachArticles()
        visibleSorts = emptyList()
        loadJob = lifecycleScope.launch {
            val resolved: Pair<RssSource?, List<Pair<String, String>>> = try {
                val source = withContext(Dispatchers.IO) {
                    snapshot.source?.let { appDb.rssSourceDao.getByKey(it) ?: RssSource(sourceUrl = it) }
                }
                val routes = when {
                    source == null -> emptyList()
                    snapshot.query != null -> source.searchUrl?.takeIf { it.isNotBlank() }
                        ?.let { listOf(getString(R.string.search) to it) }.orEmpty()
                    snapshot.pure -> emptyList()
                    !snapshot.sort.isNullOrBlank() -> parseExplicitSort(snapshot.sort)
                    else -> source.sortUrls()
                }
                source to routes
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (canPublish(token) && request == snapshot) {
                    // No stale source, no partially updated adapter. A further Back or
                    // new visit remains available; do not auto-retry arbitrary JS rules.
                    toastOnUi(R.string.rss_source_empty)
                }
                null to emptyList()
            }
            if (!canPublish(token) || request != snapshot) return@launch
            publish(snapshot, resolved.first, resolved.second)
        }
    }

    private fun parseExplicitSort(url: String): List<Pair<String, String>> = try {
        if (url.isJsonObject()) GSONStrict.fromJsonObject<Map<String, String>>(url)
            .getOrThrow().map { it.key to it.value }
        else listOf("" to url)
    } catch (_: Exception) {
        listOf("" to url)
    }

    private fun publish(snapshot: RssSortRequest, source: RssSource?, routes: List<Pair<String, String>>) {
        // Main thread, exact epoch checked by the caller. VM shared by new child
        // fragments is committed only after the old child set is detached.
        viewModel.url = snapshot.source
        viewModel.sortUrl = snapshot.sort
        viewModel.rssSource = source
        viewModel.sourceName = source?.sourceName
        viewModel.searchKey = snapshot.query
        val index = rssSortRouteIndex(snapshot, routes, desiredSelection)
        desiredSelection = null
        visibleSorts = routes.toList()
        selectedTab = index
        published = snapshot
        needsLoad = false
        headerTitle = snapshot.query ?: if (snapshot.pure) {
            getString(R.string.rss_search_hint)
        } else routes.singleOrNull()?.first?.takeIf { it.isNotEmpty() } ?: source?.sourceName.orEmpty()
        if (!snapshot.pure && routes.size > 1) binding.tabsContainer.visible()
        else binding.tabsContainer.gone()
        binding.viewPager.adapter = TabFragmentPageAdapter(routes.toList(), snapshot, source?.copy(), routeLease)
        binding.viewPager.setCurrentItem(index, false)
        binding.viewPager.visible()
        refreshRouteHeader()
    }

    private fun submitSearch(query: String) {
        if (!ready() || operationJob?.isActive == true || (editorOwner != null && !editorAbandoned) || query.isBlank()) return
        if (viewModel.rssSource?.searchUrl.isNullOrBlank()) return
        returnRoute = rssSortReturnRoute(request, currentSelection(), returnRoute)
        discardDraft()
        rebuild(request.search(query), null)
    }

    private fun handleBack() {
        if (!::request.isInitialized || !alive()) return
        val currentModal = activeModal()
        val imeVisible = ViewCompat.getRootWindowInsets(binding.root)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        when (rssSortBackAction(
            request, currentModal != null, headerPopup != null,
            imeVisible, draftOpen || shouldFocusSearch || searchView?.isIconified == false,
            operationJob?.isActive == true,
            variableJob?.isActive == true || (editorOwner != null && !editorAbandoned)
        )) {
            RssSortBackAction.CLOSE_MODAL -> {
                // Modal windows normally receive their own Back/IME first.
                closeOwnedDialogs()
            }
            RssSortBackAction.CLOSE_OVERFLOW -> closeHeaderPopup()
            RssSortBackAction.HIDE_IME -> currentFocus?.hideSoftInput()
            RssSortBackAction.DISCARD_DRAFT -> discardDraft()
            RssSortBackAction.WAIT_OPERATION -> Unit
            RssSortBackAction.CANCEL_PREPARATION -> {
                variableJob?.cancel()
                variableJob = null
                variableOwner = null
                if (editorOwner != null) {
                    // A non-echoing result may never be delivered after recreation.
                    // Explicitly abandon reload, retain the launcher quarantine until
                    // its callback drains; subsequent Back may leave normally.
                    editorGeneration = null
                    editorAbandoned = true
                }
            }
            RssSortBackAction.CLEAR_SEARCH -> {
                val category = request.clearSearch()
                val selection = returnRoute
                returnRoute = null
                rebuild(category, selection)
            }
            RssSortBackAction.FINISH -> {
                exiting = true
                invalidateRoute()
                epoch.next()
                loadJob?.cancel()
                variableJob?.cancel()
                super.finish()
            }
        }
    }

    override fun finish() {
        if (!::request.isInitialized || exiting || isDestroyed) super.finish() else handleBack()
    }

    override fun finishAfterTransition() {
        if (!::request.isInitialized || exiting || isDestroyed) super.finishAfterTransition() else handleBack()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            currentFocus?.let { if (it.shouldHideSoftInput(ev)) it.hideSoftInput() }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun discardDraft() {
        shouldFocusSearch = false
        draftOpen = false
        draft = ""
        searchView?.let {
            it.clearFocus()
            it.setQuery("", false)
            it.isIconified = true
        }
    }

    private fun restoreDraft() {
        if (!ready()) return
        val current = searchView?.takeIf { it.isAttachedToWindow } ?: return
        if (draftOpen || shouldFocusSearch) {
            val saved = draft
            val focus = shouldFocusSearch
            shouldFocusSearch = false
            current.isIconified = false
            current.setQuery(saved, false)
            draftOpen = true
            if (focus) {
                current.requestFocus()
                current.findFocus()?.let {
                    (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                        ?.showSoftInput(it, InputMethodManager.SHOW_IMPLICIT)
                }
            } else current.clearFocus()
        }
    }

    private fun refreshRouteHeader() {
        val active = ::request.isInitialized && ready()
        headerSearchVisible = active && !viewModel.rssSource?.searchUrl.isNullOrBlank()
        headerOverflowVisible = active && !request.pure
        searchView?.isEnabled = active
        if (!headerOverflowVisible) closeHeaderPopup()
    }

    private fun initRouteHeader() {
        binding.routeHeader.consumeWindowInsets = false
        binding.routeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.routeHeader.setContent {
            LegadoComposeTheme {
                val expanded = headerSearchVisible && (draftOpen || shouldFocusSearch)
                val nativeInput: (@Composable () -> Unit)? = if (expanded) {
                    {
                        AndroidView(
                            factory = { context -> createSearchInputHost(context) },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            onReset = null,
                            onRelease = { host -> host.removeAllViews() },
                        )
                    }
                } else null
                RouteHeader(
                    title = headerTitle,
                    onBack = ::handleBack,
                    titleContentOverride = nativeInput,
                    actions = listOf(
                        RouteHeaderAction(
                            id = R.id.menu_search, label = stringResource(R.string.search),
                            icon = painterResource(R.drawable.ic_search),
                            visible = headerSearchVisible && !expanded,
                            onClick = {
                                if (ready() && !viewModel.rssSource?.searchUrl.isNullOrBlank()) {
                                    draftOpen = true
                                    shouldFocusSearch = true
                                }
                            },
                        ),
                        // The old real overflow affordance had no menu item ID.
                        // Its seven actual items are text-only, not synthetic icons.
                        RouteHeaderAction(
                            id = RSS_HEADER_OVERFLOW, label = stringResource(R.string.more_menu),
                            icon = painterResource(R.drawable.ic_more_vert),
                            visible = headerOverflowVisible,
                            onAnchoredClick = ::openHeaderPopup,
                        ),
                    ),
                )
            }
        }
    }

    private fun createSearchInputHost(context: Context): FrameLayout {
        val input = searchView ?: SearchView(this).also {
            searchView = it
            setupNativeSearch(it)
        }
        val focused = input.hasFocus()
        (input.parent as? FrameLayout)?.removeView(input)
        val token = generation
        return FrameLayout(context).apply {
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT))
            input.post {
                if (searchView === input && input.parent === this && input.isAttachedToWindow &&
                    canPublish(token) && ready()) {
                    input.isEnabled = true
                    if (focused) shouldFocusSearch = true
                    restoreDraft()
                }
            }
        }
    }

    private fun setupNativeSearch(input: SearchView) {
        input.isSubmitButtonEnabled = true
        input.queryHint = getString(R.string.rss_search_hint)
        input.isEnabled = ready()
        input.setOnSearchClickListener {
            if (searchView === input && ready()) draftOpen = true
        }
        input.setOnCloseListener {
            if (searchView === input) {
                shouldFocusSearch = false
                draftOpen = false
                draft = ""
            }
            false
        }
        input.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                if (searchView === input) submitSearch(query)
                return true
            }
            override fun onQueryTextChange(newText: String): Boolean {
                if (searchView === input) draft = newText
                return false
            }
        })
    }

    private fun closeHeaderPopup() {
        headerPopupEpoch++
        headerPopup?.dismiss()
        headerPopup = null
    }

    private fun openHeaderPopup(anchor: RouteHeaderAnchor) {
        if (!ready() || request.pure || !anchor.isCurrent()) return
        closeHeaderPopup()
        val epoch = headerPopupEpoch
        val owner = request
        val token = generation
        fun isCurrent() = epoch == headerPopupEpoch && ready() && request == owner &&
            generation == token && !request.pure && anchor.isCurrent()
        val rows = listOf(
            R.id.menu_login to R.string.login,
            R.id.menu_refresh_sort to R.string.refresh_sort,
            R.id.menu_set_source_variable to R.string.set_source_variable,
            R.id.menu_edit_source to R.string.edit_source,
            R.id.menu_switch_layout to R.string.switchLayout,
            R.id.menu_read_record to R.string.read_record,
            R.id.menu_clear to R.string.clear,
        ).filterNot { (id, _) -> id == R.id.menu_login && viewModel.rssSource?.loginUrl.isNullOrBlank() }
        headerPopup = ModernActionPopup.show(
            anchorHost = anchor.host,
            anchorBoundsInWindow = anchor.boundsInWindow,
            actions = rows.map { (id, label) ->
                ModernActionPopup.Action(getString(label)) {
                    if (isCurrent() && (id != R.id.menu_login || !viewModel.rssSource?.loginUrl.isNullOrBlank())) {
                        dispatchHeaderMenuAction(id)
                    }
                }
            },
            onClosed = { if (headerPopupEpoch == epoch) headerPopup = null },
            canDispatch = ::isCurrent,
        )
    }

    private fun dispatchHeaderMenuAction(id: Int) {
        val source = viewModel.rssSource
        if (!ready() || request.pure || source == null || activeModal() != null ||
            operationJob?.isActive == true || variableJob?.isActive == true || (editorOwner != null && !editorAbandoned)) {
            return
        }
        val owner = request
        val token = generation
        val selection = currentSelection()
        when (id) {
            R.id.menu_login -> startActivity<SourceLoginActivity> {
                putExtra("type", "rssSource")
                putExtra("key", source.sourceUrl)
            }
            R.id.menu_refresh_sort -> runOperation(owner, token, selection, reload = true) {
                source.removeSortCache()
            }
            R.id.menu_set_source_variable -> setSourceVariable(source, token)
            R.id.menu_edit_source -> {
                if (editorOwner != null) return
                editorOwner = owner
                editorGeneration = token
                editorAbandoned = false
                try {
                    editSourceResult.launch { putExtra("sourceUrl", source.sourceUrl) }
                } catch (error: Exception) {
                    editorOwner = null
                    editorGeneration = null
                    editorAbandoned = false
                    toastOnUi(error.localizedMessage.orEmpty())
                }
            }
            R.id.menu_clear -> runOperation(owner, token, selection, reload = false, updateOrder = true) {
                appDb.rssArticleDao.delete(source.sourceUrl)
            }
            R.id.menu_switch_layout -> runOperation(owner, token, selection, reload = true) {
                // Preserve the prior explicit action while capturing an exact source.
                val fresh = appDb.rssSourceDao.getByKey(source.sourceUrl) ?: return@runOperation
                fresh.articleStyle = (fresh.articleStyle + 1) % 5
                appDb.rssSourceDao.update(fresh)
            }
            R.id.menu_read_record -> showOwnedDialog(ReadRecordDialog(source.sourceUrl).also {
                it.bindHost(routeLease.child())
            }, token)
            else -> return
        }
    }

    private fun runOperation(
        owner: RssSortRequest, token: Long, selection: RssSortSelection?,
        reload: Boolean, updateOrder: Boolean = false, work: suspend () -> Unit
    ) {
        operationJob = lifecycleScope.launch {
            try {
                // Only an explicitly selected local mutation is admitted. Capture
                // its target before leaving Main, never read a new route in IO.
                withContext(Dispatchers.IO + NonCancellable) { work() }
                if (alive() && epoch.owns(token) && request == owner) {
                    if (updateOrder) viewModel.order = System.currentTimeMillis()
                    if (reload) rebuild(owner, selection)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (canPublish(token)) toastOnUi(error.localizedMessage.orEmpty())
            }
        }
    }

    private fun setSourceVariable(source: RssSource, token: Long) {
        variableJob = lifecycleScope.launch {
            try {
                val comment = source.getDisplayVariableComment("源变量可在js中通过source.getVariable()获取")
                val variable = withContext(Dispatchers.IO) { source.getVariable() }
                if (!canPublish(token) || request.source != source.sourceUrl) return@launch
                val dialog = VariableDialog(getString(R.string.set_source_variable), source.getKey(), variable, comment)
                variableOwner = token to source.getKey()
                showOwnedDialog(dialog, token)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (canPublish(token)) toastOnUi(error.localizedMessage.orEmpty())
            }
        }
    }

    private fun showOwnedDialog(dialog: DialogFragment, token: Long) {
        if (!canPublish(token)) return
        modal = dialog
        try {
            dialog.showNow(supportFragmentManager, "rss_sort_owned")
        } catch (_: IllegalStateException) {
            modal = null
            variableOwner = null
        }
    }

    private fun activeModal(): DialogFragment? {
        val current = modal ?: return null
        if (current.isAdded && current.dialog?.isShowing == true) return current
        modal = null
        variableOwner = null
        return null
    }

    private fun closeDialog(dialog: DialogFragment) {
        if (!supportFragmentManager.isStateSaved) dialog.dismissNow()
        else dialog.dismissAllowingStateLoss()
    }

    private fun closeOwnedDialogs() {
        variableOwner = null
        (modal as? ReadRecordDialog)?.invalidateHost()
        modal?.let(::closeDialog)
        modal = null
        closeUnownedDialogs()
    }

    private fun closeUnownedDialogs() {
        supportFragmentManager.fragments.filterIsInstance<DialogFragment>()
            .filter { it !== modal && (it is ReadRecordDialog || it is VariableDialog) }
            .forEach(::closeDialog)
    }

    override fun setVariable(key: String, variable: String?) {
        val owner = variableOwner ?: return
        val source = viewModel.rssSource ?: return
        if (activeModal() !is VariableDialog ||
            !canPublish(owner.first) || owner.second != key || source.getKey() != key ||
            request.source != source.sourceUrl) return
        variableOwner = null
        source.setVariable(variable)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        writeSelection(outState, "REQUEST", RssSortSelection(request, 0, null))
        (currentSelection() ?: desiredSelection)?.let { writeSelection(outState, "CURRENT", it) }
        returnRoute?.let { writeSelection(outState, "RETURN", it) }
        outState.putString("RSS_DRAFT", draft)
        outState.putBoolean("RSS_DRAFT_OPEN", draftOpen)
        outState.putBoolean("RSS_EDITOR_PENDING", editorOwner != null)
        editorOwner?.let { writeSelection(outState, "EDITOR", RssSortSelection(it, 0, null)) }
        outState.putBoolean("RSS_EDITOR_ABANDONED", editorAbandoned)
    }

    private fun writeSelection(state: Bundle, prefix: String, selection: RssSortSelection) {
        state.putInt("${prefix}_INDEX", selection.index)
        state.putString("${prefix}_SOURCE", selection.request.source)
        state.putString("${prefix}_SORT", selection.request.sort)
        state.putString("${prefix}_QUERY", selection.request.query)
        state.putBoolean("${prefix}_PURE", selection.request.pure)
        state.putString("${prefix}_LABEL", selection.route?.first)
        state.putString("${prefix}_LINK", selection.route?.second)
    }

    private fun readSelection(state: Bundle, prefix: String): RssSortSelection? {
        if (!state.containsKey("${prefix}_INDEX")) return null
        val label = state.getString("${prefix}_LABEL")
        val link = state.getString("${prefix}_LINK")
        return RssSortSelection(
            RssSortRequest(state.getString("${prefix}_SOURCE"), state.getString("${prefix}_SORT"),
                state.getString("${prefix}_QUERY"), state.getBoolean("${prefix}_PURE")),
            state.getInt("${prefix}_INDEX"), if (label != null && link != null) label to link else null
        )
    }

    private fun readLegacySelection(state: Bundle): RssSortSelection? {
        if (!state.containsKey("CURRENT_POSITION")) return null
        val label = state.getString("CURRENT_SORT_LABEL")
        val link = state.getString("CURRENT_SORT_LINK")
        return RssSortSelection(
            if (state.containsKey("CURRENT_SORT_SOURCE")) RssSortRequest(
                state.getString("CURRENT_SORT_SOURCE"), state.getString("CURRENT_SORT_URL"),
                state.getString("CURRENT_SORT_QUERY"), state.getBoolean("CURRENT_SORT_PURE")
            ) else request,
            state.getInt("CURRENT_POSITION"), if (label != null && link != null) label to link else null
        )
    }

    override fun onDestroy() {
        closeHeaderPopup()
        invalidateRoute()
        epoch.next()
        loadJob?.cancel()
        variableJob?.cancel()
        searchView = null
        variableOwner = null
        modal = null
        super.onDestroy()
    }

    private inner class TabFragmentPageAdapter(
        private val routes: List<Pair<String, String>>,
        private val snapshot: RssSortRequest,
        private val source: RssSource?,
        private val owner: RssOwnerLease
    ) : FragmentStatePagerAdapter(supportFragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {
        override fun getPageTitle(position: Int): CharSequence = routes[position].first
        override fun getItem(position: Int): Fragment = routes[position].let {
            RssArticlesFragment(it.first, it.second, snapshot.query).also { child ->
                child.bindOwnedRoute(RssOwnedRoute(owner.child(), snapshot, position, it.first, it.second, source))
            }
        }
        override fun getCount(): Int = routes.size
    }

    companion object {
        fun start(
            context: Context, sortUrl: String?, sourceUrl: String, key: String? = null,
            focusSearch: Boolean = false, pureSearch: Boolean = false
        ) {
            context.startActivity<RssSortActivity> {
                putExtra("sortUrl", sortUrl)
                putExtra("sourceUrl", sourceUrl)
                putExtra("key", key)
                putExtra("focusSearch", focusSearch)
                putExtra("pureSearch", pureSearch)
            }
        }
    }
}
