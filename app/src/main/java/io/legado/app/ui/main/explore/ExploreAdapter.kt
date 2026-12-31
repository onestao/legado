package io.legado.app.ui.main.explore

import android.annotation.SuppressLint
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatSpinner
import androidx.collection.LruCache
import androidx.core.view.children
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.ui.management.RemainingPageUiPolicy
import com.google.android.flexbox.FlexboxLayout
import com.script.rhino.runScriptWithContext
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.BookSourcePart
import io.legado.app.data.entities.rule.ExploreKind
import io.legado.app.data.entities.rule.ExploreKind.Type
import io.legado.app.databinding.ItemFilletTextBinding
import io.legado.app.databinding.ItemFindBookBinding
import io.legado.app.databinding.ItemFilletSelectorSingleBinding
import io.legado.app.databinding.ItemFilletCompleteTextBinding
import io.legado.app.help.source.clearExploreKindsCache
import io.legado.app.help.source.exploreKinds
import io.legado.app.lib.theme.accentColor
import io.legado.app.ui.main.MainPageRenderLease
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.login.SourceLoginJsExtensions
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.widget.dialog.TextDialog
import io.legado.app.ui.widget.text.AccentTextView
import io.legado.app.utils.InfoMap
import io.legado.app.utils.activity
import io.legado.app.utils.dpToPx
import io.legado.app.utils.gone
import io.legado.app.utils.removeLastElement
import io.legado.app.utils.setSelectionSafely
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity
import io.legado.app.utils.visible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.views.onLongClick
import java.util.IdentityHashMap
import kotlin.collections.set
import kotlin.text.isNullOrEmpty

class ExploreAdapter internal constructor(
    context: Context,
    val callBack: CallBack,
    private val currentRenderLease: () -> MainPageRenderLease?,
    private val isRenderLeaseCurrent: (MainPageRenderLease, Boolean) -> Boolean,
) :
    RecyclerAdapter<BookSourcePart, ItemFindBookBinding>(context) {
    companion object {
        val exploreInfoMapList = LruCache<String, InfoMap>(99)
    }
    private var modernMenuPopup: ModernActionPopup.Handle? = null
    private val recycler = arrayListOf<TextView>()
    private val textRecycler = arrayListOf<AutoCompleteTextView>()
    private val selectRecycler = arrayListOf<LinearLayout>()

    private var expandedSourceUrl: String? = null
    private var scrollToSourceUrl: String? = null
    private var scrollToSourceLease: MainPageRenderLease? = null
    private var lastClickTime: Long = 0
    private sealed interface KindResult {
        data class Success(val kinds: List<ExploreKind>) : KindResult
        data object Failed : KindResult
    }
    private val kindModel = ClassicExploreKindModel<KindResult>()
    private val kindJobs = mutableMapOf<String, Job>()
    private class BoundOwner(val lease: MainPageRenderLease, val source: ClassicExploreSourceRevision) {
        var needsInteractiveRebind = false
        var renderedResult: KindResult? = null
        var refreshing = false
        val jobs = mutableSetOf<Job>()
    }
    private val bound = IdentityHashMap<ItemFindBookBinding, BoundOwner>()
    private var observedLease: MainPageRenderLease? = null
    private var visibleRevisions = emptyMap<String, ClassicExploreSourceRevision>()
    private var saveInfoMapJob: Job? = null

    override fun getViewBinding(parent: ViewGroup): ItemFindBookBinding {
        return ItemFindBookBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemFindBookBinding,
        item: BookSourcePart,
        payloads: MutableList<Any>
    ) {
        val lease = currentRenderLease()?.takeIf { isRenderLeaseCurrent(it, false) } ?: return
        val sourceUrl = item.bookSourceUrl
        retireBinding(binding)
        val token = BoundOwner(lease, item.kindRevision())
        bound[binding] = token
        binding.root.setTag(R.id.p7_classic_bind_token, token)
        binding.run {
            if (holder.layoutPosition == itemCount - 1) {
                root.setPadding(16.dpToPx(), 10.dpToPx(), 16.dpToPx(), 12.dpToPx())
            } else {
                root.setPadding(16.dpToPx(), 10.dpToPx(), 16.dpToPx(), 0)
            }
            tvName.text = item.bookSourceName
            tvName.setTextColor(context.primaryTextColor)
            tvExploreState.setTextColor(context.secondaryTextColor)
            // Do not leave the previous provider's executable controls visible while loading a new one.
            recyclerFlexbox(flexbox)
            flexbox.gone()
            val expanded = expandedSourceUrl == sourceUrl
            bindClassicSourceCard(binding, context, sourceUrl, expanded)
            ViewCompat.setStateDescription(llTitle, context.getString(if (expanded) R.string.p7_expanded else R.string.p7_collapsed))
            if (expanded) {
                rotateLoading.loadingColor = context.accentColor
                renderKindSnapshot(binding, item, token)
                if (kindModel.snapshot(token.source) == null && !kindModel.isLoading(token.source)) {
                    if (isRenderLeaseCurrent(lease, true)) {
                        requestKinds(item, force = false)
                    } else token.needsInteractiveRebind = true
                }
            } else {
                rotateLoading.gone()
                tvExploreState.gone()
            }
        }
    }

    private fun BookSourcePart.kindRevision() = ClassicExploreSourceRevision(bookSourceUrl, lastUpdateTime)

    private fun isCurrentBinding(
        binding: ItemFindBookBinding, token: BoundOwner?, sourceUrl: String,
        interaction: Boolean = false, expandedOnly: Boolean = true,
        actionLease: MainPageRenderLease? = null,
    ): Boolean = token != null && binding.root.getTag(R.id.p7_classic_bind_token) === token &&
        token.source.url == sourceUrl && classicExploreCanPublish(
            current = bound[binding], expected = token,
            source = token.source, latestSource = visibleRevisions[sourceUrl],
            expandedSource = expandedSourceUrl, expandedOnly = expandedOnly,
            leaseCurrent = isRenderLeaseCurrent(token.lease, false) &&
                (!interaction || (actionLease ?: currentRenderLease())?.let {
                    it.generation == token.lease.generation && isRenderLeaseCurrent(it, true)
                } == true),
        )

    private fun retireBinding(binding: ItemFindBookBinding) {
        bound.remove(binding)?.jobs?.toList()?.forEach { it.cancel() }
        binding.root.setTag(R.id.p7_classic_bind_token, null)
    }

    /** Called by the direct page owner after the lease publication. A
     * generation change retires presentation only, never a valid data result. */
    @SuppressLint("NotifyDataSetChanged")
    internal fun onRenderLeaseChanged(lease: MainPageRenderLease?) {
        val previous = observedLease
        observedLease = lease
        if (previous?.generation != lease?.generation) {
            modernMenuPopup?.dismiss()
            modernMenuPopup = null
            bound.keys.toList().forEach { binding ->
                // Bounded retirement at the real viewport transition, not a
                // delayed callback from an offscreen holder.
                binding.ivStatus.animate().cancel()
                binding.rotateLoading.gone()
                retireBinding(binding)
            }
            if (lease == null) {
                scrollToSourceUrl = null
                scrollToSourceLease = null
                saveInfoMaps()
            } else if (isRenderLeaseCurrent(lease, false) && itemCount > 0) {
                notifyDataSetChanged()
            }
        } else if (previous?.interactive == false && lease?.interactive == true &&
            isRenderLeaseCurrent(lease, true)
        ) {
            // Only a row that was first presented without interaction needs
            // its deferred executable control labels/source data. Existing
            // visible holders keep their selection/cursor on overlap changes.
            val deferred = bound.values.any { it.needsInteractiveRebind }
            if (deferred) expandedPosition().takeIf { it >= 0 }?.let { notifyItemChanged(it, false) }
        } else if (previous?.interactive == true && lease?.interactive == false) {
            modernMenuPopup?.dismiss()
            modernMenuPopup = null
        }
    }

    /** Base RecyclerAdapter's asynchronous diff cannot validate a page lease
     * at dispatch. The fragment publishes its immutable list here, once. */
    internal fun replaceVisibleItems(items: List<BookSourcePart>, lease: MainPageRenderLease) {
        if (!isRenderLeaseCurrent(lease, false)) return
        // BookSourcePart.equals compares URL only; the data-class string
        // includes every actual field (not logged), so group/order/login/etc.
        // changes cannot preserve a stale executable source or menu row.
        val nextRevisions = items.associate { it.bookSourceUrl to it.kindRevision() }
        visibleRevisions = nextRevisions
        if (getItems().map { it.toString() } == items.map { it.toString() }) return
        // Revoke old source controls *before* dispatching adapter changes,
        // not at the later RecyclerView rebind.
        bound.entries.toList().forEach { (binding, owner) ->
            if (nextRevisions[owner.source.url] != owner.source) retireBinding(binding)
        }
        setItems(items.map { it.copy() })
    }

    override fun onViewRecycled(holder: ItemViewHolder) {
        (holder.binding as? ItemFindBookBinding)?.let(::retireBinding)
        super.onViewRecycled(holder)
    }

    private fun renderKindSnapshot(binding: ItemFindBookBinding, item: BookSourcePart, token: BoundOwner) {
        if (!isCurrentBinding(binding, token, item.bookSourceUrl)) return
        val result = kindModel.snapshot(token.source)
        if (result != null && token.renderedResult === result && !token.refreshing) return
        val owner = if (token.renderedResult != null && token.renderedResult !== result) {
            // A refresh can replace controls under a still-bound row. Give
            // the new tree its own token before recycling any native children;
            // old label/selection/script UI cannot reach the recycled child.
            retireBinding(binding)
            BoundOwner(token.lease, token.source).also {
                bound[binding] = it
                binding.root.setTag(R.id.p7_classic_bind_token, it)
            }
        } else token
        owner.renderedResult = result
        owner.refreshing = false
        binding.run {
            when (result) {
                null -> {
                    rotateLoading.visible()
                    tvExploreState.setText(R.string.p7_discovery_loading)
                    tvExploreState.visible()
                }
                KindResult.Failed -> {
                    recyclerFlexbox(flexbox)
                    flexbox.gone()
                    rotateLoading.gone()
                    tvExploreState.setText(R.string.p7_discovery_error)
                    tvExploreState.visible()
                }
                is KindResult.Success -> {
                    rotateLoading.gone()
                    if (result.kinds.isEmpty()) {
                        recyclerFlexbox(flexbox)
                        flexbox.gone()
                        tvExploreState.setText(R.string.p7_discovery_empty)
                        tvExploreState.visible()
                    } else {
                        tvExploreState.gone()
                        upKindList(binding, item, result.kinds, owner)
                    }
                }
            }
        }
        if (result != null && scrollToSourceUrl == owner.source.url) {
            if (scrollToSourceLease?.let { isRenderLeaseCurrent(it, true) } == true) {
                expandedPosition().takeIf { it >= 0 }?.let(callBack::scrollTo)
            }
            scrollToSourceUrl = null
            scrollToSourceLease = null
        }
    }

    /** Data completion has no captured View. It publishes its exact source
     * revision to the current renderer only through a newly acquired lease. */
    private fun publishKindSnapshot(source: ClassicExploreSourceRevision) {
        val lease = currentRenderLease()?.takeIf { isRenderLeaseCurrent(it, false) } ?: return
        val item = getItems().firstOrNull { it.kindRevision() == source } ?: return
        bound.entries.toList().forEach { (binding, owner) ->
            if (owner.source == source && owner.lease.generation == lease.generation) {
                if (expandedSourceUrl == source.url) renderKindSnapshot(binding, item, owner)
                else if (owner.refreshing && isCurrentBinding(binding, owner, source.url, expandedOnly = false)) {
                    owner.refreshing = false
                    binding.rotateLoading.gone()
                }
            }
        }
    }

    private fun requestKinds(source: BookSourcePart, force: Boolean) {
        val lease = currentRenderLease()?.takeIf { isRenderLeaseCurrent(it, true) } ?: return
        val revision = source.kindRevision()
        val request = kindModel.begin(revision, force) ?: return
        kindJobs.remove(revision.url)?.cancel()
        val sourceSnapshot = source.copy()
        val job = callBack.scope.launch(Main.immediate, start = CoroutineStart.LAZY) {
            try {
                if (!isRenderLeaseCurrent(lease, true)) return@launch
                val result = try {
                    val loaded = withContext(IO) {
                        val fullSource = sourceSnapshot.getBookSource()
                            ?.takeIf { it.lastUpdateTime == revision.lastUpdateTime }
                            ?: return@withContext null
                        if (force) fullSource.clearExploreKindsCache()
                        val kinds = fullSource.exploreKinds()
                        val resolved = if (force || kinds.isNotEmpty()) kinds else {
                            fullSource.clearExploreKindsCache()
                            fullSource.exploreKinds()
                        }
                        resolved.map { it.copy(chars = it.chars?.copyOf()) }
                    } ?: return@launch
                    KindResult.Success(loaded)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    KindResult.Failed
                }
                if (kindModel.publish(request, result)) publishKindSnapshot(revision)
            } finally {
                kindModel.cancel(request)
                if (kindJobs[revision.url] === coroutineContext[Job]) kindJobs.remove(revision.url)
            }
        }
        kindJobs[revision.url] = job
        // Initial dispatch still requires interaction. Its authorized data
        // completion may continue after navigation, without touching Views.
        if (isRenderLeaseCurrent(lease, true)) job.start() else {
            kindJobs.remove(revision.url)
            kindModel.cancel(request)
            job.cancel()
        }
    }

    private fun launchPresentation(
        binding: ItemFindBookBinding, owner: BoundOwner, sourceUrl: String,
        interaction: Boolean = false, block: suspend CoroutineScope.(MainPageRenderLease) -> Unit,
    ): Job? {
        val actionLease = currentRenderLease()
        if (actionLease == null || !isCurrentBinding(binding, owner, sourceUrl, interaction = true, actionLease = actionLease)) {
            if (!interaction && isCurrentBinding(binding, owner, sourceUrl)) owner.needsInteractiveRebind = true
            return null
        }
        val job = callBack.scope.launch(Main.immediate, start = CoroutineStart.LAZY) {
            try {
                if (isCurrentBinding(binding, owner, sourceUrl, interaction = true, actionLease = actionLease)) block(actionLease)
            } finally {
                coroutineContext[Job]?.let(owner.jobs::remove)
            }
        }
        owner.jobs.add(job)
        job.start()
        return job
    }

    private fun launchLabel(
        binding: ItemFindBookBinding, owner: BoundOwner, sourceUrl: String,
        compute: suspend () -> String?, apply: (String?) -> Unit, error: () -> Unit,
    ) {
        launchPresentation(binding, owner, sourceUrl) {
            try {
                val value = withContext(IO) { compute() }
                if (isCurrentBinding(binding, owner, sourceUrl)) apply(value)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (isCurrentBinding(binding, owner, sourceUrl)) error()
            }
        }
    }

    private fun launchAction(
        binding: ItemFindBookBinding, owner: BoundOwner, sourceUrl: String,
        delayMillis: Long = 0, block: suspend (MainPageRenderLease) -> Unit,
    ): Job? = launchPresentation(binding, owner, sourceUrl, interaction = true) { actionLease ->
        if (delayMillis > 0) delay(delayMillis)
        if (isCurrentBinding(binding, owner, sourceUrl, interaction = true, actionLease = actionLease)) {
            // Debounced, not-yet-dispatched user action is presentation-owned;
            // once actually admitted it may finish its existing business data
            // under the view lifecycle. The bridge separately gates all UI.
            coroutineContext[Job]?.let(owner.jobs::remove)
            withContext(IO) { block(actionLease) }
        }
    }

    private fun expandedPosition(): Int = RemainingPageUiPolicy.expandedIndex(getItems().map { it.bookSourceUrl }, expandedSourceUrl)

    override fun onCurrentListChanged() {
        visibleRevisions = getItems().associate { it.bookSourceUrl to it.kindRevision() }
        if (expandedPosition() < 0) {
            expandedSourceUrl = null
            scrollToSourceUrl = null
            scrollToSourceLease = null
        }
    }

    @SuppressLint("SetTextI18n", "ClickableViewAccessibility")
    private fun upKindList(binding: ItemFindBookBinding, item: BookSourcePart, kinds: List<ExploreKind>, token: BoundOwner) {
        if (kinds.isEmpty() || !isCurrentBinding(binding, token, item.bookSourceUrl)) return
        val flexbox = binding.flexbox
        val sourceUrl = item.bookSourceUrl
        kotlin.runCatching {
            recyclerFlexbox(flexbox)
            flexbox.visible()
            val source by lazy {
                appDb.bookSourceDao.getBookSource(sourceUrl)
                    ?.takeIf { it.lastUpdateTime == token.source.lastUpdateTime }
            }
            val infoMap by lazy {
                exploreInfoMapList[sourceUrl] ?:  InfoMap(sourceUrl).also {
                    exploreInfoMapList.put(sourceUrl, it)
                }
            }
            val bridgeScope = callBack.scope
            fun sourceJsExtensions(actionLease: MainPageRenderLease) =
                SourceLoginJsExtensions(context as? AppCompatActivity, source,
                    callback = object : SourceLoginJsExtensions.Callback {
                        override fun upUiData(data: Map<String, Any?>?) {
                        }

                        override fun reUiView(deltaUp: Boolean) {
                            // Script bridge callback may arrive on an IO thread.
                            bridgeScope.launch(Main.immediate) {
                                if (isCurrentBinding(binding, token, sourceUrl, interaction = true, actionLease = actionLease)) {
                                    refreshExplore(item, binding)
                                }
                            }
                        }
                    },
                    uiAdmission = { isCurrentBinding(binding, token, sourceUrl, interaction = true, actionLease = actionLease) },
                )
            kinds.forEach { kind ->
                val type = kind.type
                val title = kind.title
                val viewName = kind.viewName
                when (type) {
                    Type.url -> {
                        val tv = getFlexboxChild(flexbox).apply { minimumHeight = 48.dpToPx(); minimumWidth = 48.dpToPx() }
                        flexbox.addView(tv)
                        kind.style().apply {
                            when (this.layout_justifySelf) {
                                "flex_start" -> tv.gravity = Gravity.START
                                "flex_end" -> tv.gravity = Gravity.END
                                else -> tv.gravity = Gravity.CENTER
                            }
                            apply(tv)
                        }
                        if (viewName == null) {
                            tv.text = title
                        } else if (viewName.length in 3..19 && viewName.first() == '\'' && viewName.last() == '\'') {
                            val n = viewName.substring(1, viewName.length - 1)
                            tv.text = n
                        } else {
                            tv.text = title
                            launchLabel(binding, token, sourceUrl,
                                compute = { evalUiJs(viewName, source, infoMap) },
                                apply = { n ->
                                if (n.isNullOrEmpty()) {
                                    tv.text = "null"
                                } else {
                                    tv.text = n
                                }
                                },
                                error = {
                                tv.text = "err"
                                },
                            )
                        }
                        tv.setOnClickListener {// 辅助触发无障碍功能正常
                            if (!isCurrentBinding(binding, token, sourceUrl, interaction = true)) return@setOnClickListener
                            val now = System.currentTimeMillis()
                            if (now - lastClickTime < 200) return@setOnClickListener
                            lastClickTime = now
                            val url = kind.url?.takeIf { it.isNotBlank() } ?: return@setOnClickListener
                            if (kind.title.startsWith("ERROR:")) {
                                it.activity?.showDialogFragment(TextDialog("ERROR", url))
                            } else {
                                callBack.openExplore(sourceUrl, kind.title, url)
                            }
                        }
                        tv.setOnTouchListener { view, event ->
                            if (!isCurrentBinding(binding, token, sourceUrl, interaction = true)) return@setOnTouchListener false
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> view.isSelected = true
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.isSelected = false
                            }
                            // Leave event ownership with TextView/RecyclerView: scrolling cancels clicks,
                            // accessibility and keyboard use the same single onClick path.
                            false
                        }
                    }

                    Type.button -> {
                        val tv = getFlexboxChild(flexbox).apply { minimumHeight = 48.dpToPx(); minimumWidth = 48.dpToPx() }
                        flexbox.addView(tv)
                        kind.style().apply {
                            when (this.layout_justifySelf) {
                                "flex_start" -> tv.gravity = Gravity.START
                                "flex_end" -> tv.gravity = Gravity.END
                                else -> tv.gravity = Gravity.CENTER
                            }
                            apply(tv)
                        }
                        if (viewName == null) {
                            tv.text = title
                        } else if (viewName.length in 3..19 && viewName.first() == '\'' && viewName.last() == '\'') {
                            val n = viewName.substring(1, viewName.length - 1)
                            tv.text = n
                        } else {
                            tv.text = title
                            launchLabel(binding, token, sourceUrl,
                                compute = { evalUiJs(viewName, source, infoMap) },
                                apply = { n ->
                                if (n.isNullOrEmpty()) {
                                    tv.text = "null"
                                } else {
                                    tv.text = n
                                }
                                },
                                error = {
                                tv.text = "err"
                                },
                            )
                        }
                        tv.setOnClickListener {
                            if (!isCurrentBinding(binding, token, sourceUrl, interaction = true)) return@setOnClickListener
                            val now = System.currentTimeMillis()
                            if (now - lastClickTime < 200) return@setOnClickListener
                            lastClickTime = now
                            val action = kind.action?.takeIf { it.isNotBlank() } ?: return@setOnClickListener
                            launchAction(binding, token, sourceUrl) {
                                evalButtonClick(action, source, infoMap, title, sourceJsExtensions(it))
                            }
                        }
                        tv.setOnTouchListener { view, event ->
                            if (!isCurrentBinding(binding, token, sourceUrl, interaction = true)) return@setOnTouchListener false
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> view.isSelected = true
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.isSelected = false
                            }
                            // Leave event ownership with TextView/RecyclerView: scrolling cancels clicks,
                            // accessibility and keyboard use the same single onClick path.
                            false
                        }
                    }

                    Type.text -> {
                        val ti = getFlexboxChildText(flexbox).apply { minimumHeight = 48.dpToPx(); minimumWidth = 48.dpToPx() }
                        flexbox.addView(ti)
                        kind.style().apply {
                            when (this.layout_justifySelf) {
                                "center" -> ti.gravity = Gravity.CENTER
                                "flex_end" -> ti.gravity = Gravity.END
                                else -> ti.gravity = Gravity.START
                            }
                            apply(ti)
                        }
                        if (viewName == null) {
                            ti.hint = title
                        } else if (viewName.length in 3..19 && viewName.first() == '\'' && viewName.last() == '\'') {
                            val n = viewName.substring(1, viewName.length - 1)
                            ti.hint = n
                        } else {
                            ti.hint = title
                            launchLabel(binding, token, sourceUrl,
                                compute = { evalUiJs(viewName, source, infoMap) },
                                apply = { n ->
                                if (n.isNullOrEmpty()) {
                                    ti.hint = "null"
                                } else {
                                    ti.hint = n
                                }
                                },
                                error = {
                                ti.hint = "err"
                                },
                            )
                        }
                        ti.setText(infoMap[title])
                        var actionJob: Job? = null
                        val watcher = object : TextWatcher {
                            var content: String? = null
                            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                                content = s.toString()
                            }

                            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

                            override fun afterTextChanged(s: Editable?) {
                                if (!isCurrentBinding(binding, token, sourceUrl, interaction = true)) return
                                val reContent = s.toString()
                                infoMap[title] = reContent
                                if (kind.action != null && reContent != content) {
                                    actionJob?.cancel()
                                    actionJob = launchAction(binding, token, sourceUrl, delayMillis = 600) {
                                        evalButtonClick(kind.action, source, infoMap, title, sourceJsExtensions(it))
                                    }
                                    content = reContent
                                }
                            }
                        }
                        ti.setTag(R.id.text_watcher, watcher)
                        ti.addTextChangedListener(watcher)
                    }

                    Type.toggle -> {
                        var newName = title
                        var left = true
                        val tv = getFlexboxChild(flexbox).apply { minimumHeight = 48.dpToPx(); minimumWidth = 48.dpToPx() }
                        flexbox.addView(tv)
                        kind.style().apply {
                            when (this.layout_justifySelf) {
                                "flex_start" -> tv.gravity = Gravity.START
                                "flex_end" -> tv.gravity = Gravity.END
                                "right" -> left = false
                                else -> tv.gravity = Gravity.CENTER
                            }
                            apply(tv)
                        }
                        val chars = kind.chars?.filterNotNull() ?: listOf("chars","is null")
                        val infoV = infoMap[title]
                        var char = if (infoV.isNullOrEmpty()) {
                            (kind.default ?: chars[0]).also {
                                infoMap[title] = it
                            }
                        } else {
                            infoV
                        }
                        if (viewName == null) {
                            tv.text = if (left) char + title else title + char
                        } else if (viewName.length in 3..19 && viewName.first() == '\'' && viewName.last() == '\'') {
                            val n = viewName.substring(1, viewName.length - 1)
                            newName = n
                            tv.text = if (left) char + n else n + char
                        } else {
                            tv.text = if (left) char + title else title + char
                            launchLabel(binding, token, sourceUrl,
                                compute = { evalUiJs(viewName, source, infoMap) },
                                apply = { n ->
                                if (n.isNullOrEmpty()) {
                                    tv.text = char + "null"
                                } else {
                                    newName = n
                                    tv.text = if (left) char + n else n + char
                                }
                                },
                                error = {
                                tv.text = char + "err"
                                },
                            )
                        }
                        tv.setOnClickListener {
                            if (!isCurrentBinding(binding, token, sourceUrl, interaction = true)) return@setOnClickListener
                            val now = System.currentTimeMillis()
                            if (now - lastClickTime < 200) return@setOnClickListener
                            lastClickTime = now
                            val currentIndex = chars.indexOf(char)
                            val nextIndex = (currentIndex + 1) % chars.size
                            char = chars.getOrNull(nextIndex) ?: ""
                            infoMap[title] = char
                            tv.text = if (left) char + newName else newName + char
                            val action = kind.action?.takeIf { it.isNotBlank() } ?: return@setOnClickListener
                            launchAction(binding, token, sourceUrl) {
                                evalButtonClick(action, source, infoMap, title, sourceJsExtensions(it))
                            }
                        }
                        tv.setOnTouchListener { view, event ->
                            if (!isCurrentBinding(binding, token, sourceUrl, interaction = true)) return@setOnTouchListener false
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> view.isSelected = true
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.isSelected = false
                            }
                            // Leave event ownership with TextView/RecyclerView: scrolling cancels clicks,
                            // accessibility and keyboard use the same single onClick path.
                            false
                        }
                    }

                    Type.select -> {
                        val sl = getFlexboxChildSelect(flexbox).apply { minimumHeight = 48.dpToPx(); minimumWidth = 48.dpToPx() }
                        flexbox.addView(sl)
                        kind.style().apply {
                            when (this.layout_justifySelf) {
                                "flex_start" -> sl.gravity = Gravity.START
                                "flex_end" -> sl.gravity = Gravity.END
                                else -> sl.gravity = Gravity.CENTER
                            }
                            apply(sl)
                        }
                        val spName = sl.findViewById<AccentTextView>(R.id.sp_name)
                        if (viewName == null) {
                            spName.text = title
                        } else if (viewName.length in 3..19 && viewName.first() == '\'' && viewName.last() == '\'') {
                            val n = viewName.substring(1, viewName.length - 1)
                            spName.text = n
                        } else {
                            spName.text = title
                            launchLabel(binding, token, sourceUrl,
                                compute = { evalUiJs(viewName, source, infoMap) },
                                apply = { n ->
                                if (n.isNullOrEmpty()) {
                                    spName.text = "null"
                                } else {
                                    spName.text = n
                                }
                                },
                                error = {
                                spName.text = "err"
                                },
                            )
                        }
                        val chars = kind.chars?.filterNotNull() ?: listOf("chars","is null")
                        val adapter = ArrayAdapter(
                            context,
                            R.layout.item_text_common,
                            chars
                        )
                        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown)
                        val selector = sl.findViewById<AppCompatSpinner>(R.id.sp_type)
                        selector.adapter = adapter
                        val infoV = infoMap[title]
                        val char = if (infoV.isNullOrEmpty()) {
                            (kind.default ?: chars[0]).also {
                                infoMap[title] = it
                            }
                        } else {
                            infoV
                        }
                        val i = chars.indexOf(char)
                        selector.setSelectionSafely(i)
                        selector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                            var isInitializing = true
                            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                                if (!isCurrentBinding(binding, token, sourceUrl) || position !in chars.indices) return
                                if (isInitializing) { //忽略初始化选择
                                    isInitializing = false
                                    return
                                }
                                if (!isCurrentBinding(binding, token, sourceUrl, interaction = true)) return
                                infoMap[title] = chars[position]
                                if (kind.action != null) {
                                    launchAction(binding, token, sourceUrl) {
                                        evalButtonClick(kind.action, source, infoMap, title, sourceJsExtensions(it))
                                    }
                                }
                            }
                            override fun onNothingSelected(parent: AdapterView<*>?) {
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun evalUiJs(jsStr: String, source: BookSource?, infoMap: InfoMap): String? {
        val source = source ?: return null
        return try {
            runScriptWithContext {
                source.evalJS(jsStr) {
                    put("infoMap", infoMap)
                }.toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.put(source.getTag() + " exploreUi err:" + (e.localizedMessage ?: e.toString()), e)
            null
        }
    }

    private suspend fun evalButtonClick(jsStr: String, source: BaseSource?, infoMap: InfoMap, name: String, java: SourceLoginJsExtensions) {
        val source = source ?: return
        try {
            runScriptWithContext {
                source.evalJS(jsStr) {
                    put("java", java)
                    put("infoMap", infoMap)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.put("ExploreUI Button $name JavaScript error", e)
        }
    }

    @Synchronized
    private fun getFlexboxChild(flexbox: FlexboxLayout): TextView {
        return if (recycler.isEmpty()) {
            ItemFilletTextBinding.inflate(inflater, flexbox, false).root
        } else {
            recycler.removeLastElement()
        }
    }

    @Synchronized
    private fun getFlexboxChildText(flexbox: FlexboxLayout): AutoCompleteTextView {
        return if (textRecycler.isEmpty()) {
            ItemFilletCompleteTextBinding.inflate(inflater, flexbox, false).root
        } else {
            textRecycler.removeLastElement()
        }
    }

    @Synchronized
    private fun getFlexboxChildSelect(flexbox: FlexboxLayout): LinearLayout {
        return if (selectRecycler.isEmpty()) {
            ItemFilletSelectorSingleBinding.inflate(inflater, flexbox, false).root
        } else {
            selectRecycler.removeLastElement()
        }
    }

    @Synchronized
    private fun recyclerFlexbox(flexbox: FlexboxLayout) {
        val children = flexbox.children.toList()
        if (children.isEmpty()) return
        flexbox.removeAllViews()
        for (child in children) {
                when (child) {
                    is AutoCompleteTextView -> {
                        val watcher = child.getTag(R.id.text_watcher) as? TextWatcher
                        if (watcher != null) {
                            child.removeTextChangedListener(watcher)
                            child.setTag(R.id.text_watcher, null)
                        }
                        textRecycler.add(child)
                    }
                    is TextView -> {
                        child.setOnTouchListener(null)
                        child.setOnClickListener(null)
                        child.isSelected = false
                        recycler.add(child)
                    }
                    is LinearLayout -> {
                        child.findViewById<AppCompatSpinner>(R.id.sp_type)?.onItemSelectedListener = null
                        selectRecycler.add(child)
                    }
                }
            }
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemFindBookBinding) {
        if (currentRenderLease()?.let { isRenderLeaseCurrent(it, false) } != true) return
        binding.apply {
            llTitle.setOnClickListener {
                val position = holder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnClickListener
                val source = getItemByLayoutPosition(position) ?: return@setOnClickListener
                val owner = bound[binding]
                if (!isCurrentBinding(binding, owner, source.bookSourceUrl, interaction = true, expandedOnly = false) ||
                    owner?.source != source.kindRevision()) return@setOnClickListener
                val previous = expandedPosition()
                if (expandedSourceUrl == source.bookSourceUrl) {
                    expandedSourceUrl = null
                    scrollToSourceUrl = null
                    scrollToSourceLease = null
                } else {
                    expandedSourceUrl = source.bookSourceUrl
                    scrollToSourceUrl = source.bookSourceUrl
                    scrollToSourceLease = currentRenderLease()
                    val cached = kindModel.snapshot(source.kindRevision())
                    if (cached == KindResult.Failed || cached is KindResult.Success && cached.kinds.isEmpty()) {
                        requestKinds(source, force = false)
                    }
                }
                // Notify only valid positions; never -1 when expanding from a collapsed list.
                previous.takeIf { it >= 0 }?.let { notifyItemChanged(it, false) }
                if (expandedSourceUrl != null) {
                    val nextPosition = expandedPosition()
                    if (nextPosition >= 0) {
                        callBack.scrollTo(nextPosition)
                        if (nextPosition != previous) notifyItemChanged(nextPosition, false)
                    }
                }
            }
            llTitle.onLongClick {
                val position = holder.bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    val source = getItemByLayoutPosition(position) ?: return@onLongClick
                    val owner = bound[binding]
                    if (isCurrentBinding(binding, owner, source.bookSourceUrl, interaction = true, expandedOnly = false) &&
                        owner?.source == source.kindRevision()) showMenu(binding, position)
                }
            }
        }
    }

    fun compressExplore(): Boolean {
        if (currentRenderLease()?.let { isRenderLeaseCurrent(it, true) } != true) return false
        val old = expandedPosition()
        if (old < 0) return false
        expandedSourceUrl = null
        scrollToSourceUrl = null
        scrollToSourceLease = null
        notifyItemChanged(old)
        return true
    }

    fun refreshExpandedIfNoKinds(): Boolean {
        if (currentRenderLease()?.let { isRenderLeaseCurrent(it, true) } != true) return false
        val position = expandedPosition()
        if (position < 0) return false
        val source = getItem(position) ?: return false
        if ((kindModel.snapshot(source.kindRevision()) as? KindResult.Success)?.kinds?.isNotEmpty() == true) return false
        refreshExplore(source, null)
        return true
    }

    fun onPause() {
        kindModel.clear()
        kindJobs.values.toList().forEach { it.cancel() }
        kindJobs.clear()
        saveInfoMaps()
    }

    private fun saveInfoMaps() {
        saveInfoMapJob?.cancel()
        saveInfoMapJob = callBack.scope.launch {
            exploreInfoMapList.snapshot().filter { (_, infoMap) -> infoMap.needSave }.map { (_, infoMap) ->
                launch {
                    infoMap.saveNow()
                }
            }.joinAll()
        }
    }

    private fun refreshExplore(source: BookSourcePart, binding: ItemFindBookBinding?) {
        val lease = currentRenderLease()?.takeIf { isRenderLeaseCurrent(it, true) } ?: return
        if (binding != null) {
            val owner = bound[binding]
            if (!isCurrentBinding(binding, owner, source.bookSourceUrl, interaction = true, expandedOnly = false)) return
            owner?.refreshing = true
            binding.rotateLoading.visible()
        }
        if (isRenderLeaseCurrent(lease, true)) requestKinds(source, force = true)
    }

    private fun showMenu(binding: ItemFindBookBinding, position: Int): Boolean {
        val source = getItem(position) ?: return true
        val owner = bound[binding] ?: return true
        val actionLease = currentRenderLease() ?: return true
        fun current() = isCurrentBinding(binding, owner, source.bookSourceUrl,
            interaction = true, expandedOnly = false, actionLease = actionLease) && owner.source == source.kindRevision()
        if (!current()) return true
        val actions = buildList {
            add(ModernActionPopup.Action(context.getString(R.string.edit)) {
                if (current()) callBack.editSource(source.bookSourceUrl)
            })
            add(ModernActionPopup.Action(context.getString(R.string.to_top)) {
                if (current()) callBack.toTop(source)
            })
            if (source.hasLoginUrl) {
                add(ModernActionPopup.Action(context.getString(R.string.login)) {
                    if (current()) context.startActivity<SourceLoginActivity> {
                        putExtra("type", "bookSource")
                        putExtra("key", source.bookSourceUrl)
                    }
                })
            }
            add(ModernActionPopup.Action(context.getString(R.string.search)) {
                if (current()) callBack.searchBook(source)
            })
            add(ModernActionPopup.Action(context.getString(R.string.refresh)) {
                if (current()) refreshExplore(source, binding)
            })
            add(ModernActionPopup.Action(context.getString(R.string.delete)) {
                if (current()) callBack.deleteSource(source)
            })
        }
        modernMenuPopup = ModernActionPopup.show(binding.llTitle, actions, modernMenuPopup)
        return true
    }

    interface CallBack {
        val scope: CoroutineScope
        fun scrollTo(pos: Int)
        fun openExplore(sourceUrl: String, title: String, exploreUrl: String?)
        fun editSource(sourceUrl: String)
        fun toTop(source: BookSourcePart)
        fun deleteSource(source: BookSourcePart)
        fun searchBook(bookSource: BookSourcePart)
    }
}
