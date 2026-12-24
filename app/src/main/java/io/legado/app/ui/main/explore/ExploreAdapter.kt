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
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.source.clearExploreKindsCache
import io.legado.app.help.source.exploreKinds
import io.legado.app.lib.theme.accentColor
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.views.onLongClick
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.set
import kotlin.text.isNullOrEmpty

class ExploreAdapter(context: Context, val callBack: CallBack) :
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
    private var lastClickTime: Long = 0
    private val sourceKinds = ConcurrentHashMap<String, List<ExploreKind>>()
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
        val sourceUrl = item.bookSourceUrl
        val token = Any()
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
                rotateLoading.visible()
                tvExploreState.setText(R.string.p7_discovery_loading)
                tvExploreState.visible()
                Coroutine.async(callBack.scope) {
                    loadExploreKinds(item)
                }.onSuccess { kindList ->
                    if (!isCurrentBinding(binding, token, sourceUrl)) return@onSuccess
                    if (kindList.isEmpty()) {
                        tvExploreState.setText(R.string.p7_discovery_empty)
                        tvExploreState.visible()
                    } else {
                        tvExploreState.gone()
                        upKindList(binding, item, kindList, token)
                    }
                }.onError {
                    if (!isCurrentBinding(binding, token, sourceUrl)) return@onError
                    tvExploreState.setText(R.string.p7_discovery_error)
                    tvExploreState.visible()
                }.onFinally {
                    if (!isCurrentBinding(binding, token, sourceUrl)) return@onFinally
                    rotateLoading.gone()
                    if (scrollToSourceUrl == sourceUrl) {
                        expandedPosition().takeIf { it >= 0 }?.let(callBack::scrollTo)
                        scrollToSourceUrl = null
                    }
                }
            } else {
                rotateLoading.gone()
                tvExploreState.gone()
            }
        }
    }

    private fun isCurrentBinding(binding: ItemFindBookBinding, token: Any?, sourceUrl: String): Boolean =
        RemainingPageUiPolicy.isCurrentBinding(binding.root.getTag(R.id.p7_classic_bind_token), token, expandedSourceUrl, sourceUrl)

    private fun expandedPosition(): Int = RemainingPageUiPolicy.expandedIndex(getItems().map { it.bookSourceUrl }, expandedSourceUrl)

    override fun onCurrentListChanged() {
        if (expandedPosition() < 0) {
            expandedSourceUrl = null
            scrollToSourceUrl = null
        }
    }

    @SuppressLint("SetTextI18n", "ClickableViewAccessibility")
    private fun upKindList(binding: ItemFindBookBinding, item: BookSourcePart, kinds: List<ExploreKind>, token: Any) {
        if (kinds.isEmpty() || !isCurrentBinding(binding, token, item.bookSourceUrl)) return
        val flexbox = binding.flexbox
        val sourceUrl = item.bookSourceUrl
        kotlin.runCatching {
            recyclerFlexbox(flexbox)
            flexbox.visible()
            val source by lazy { appDb.bookSourceDao.getBookSource(sourceUrl) }
            val infoMap by lazy {
                exploreInfoMapList[sourceUrl] ?:  InfoMap(sourceUrl).also {
                    exploreInfoMapList.put(sourceUrl, it)
                }
            }
            val sourceJsExtensions by lazy {
                SourceLoginJsExtensions(context as? AppCompatActivity, source,
                    callback = object : SourceLoginJsExtensions.Callback {
                        override fun upUiData(data: Map<String, Any?>?) {
                        }

                        override fun reUiView(deltaUp: Boolean) {
                            refreshExplore(item, binding)
                        }
                    })
            }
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
                            Coroutine.async(callBack.scope, IO) {
                                evalUiJs(viewName, source, infoMap)
                            }.onSuccess { n ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onSuccess
                                if (n.isNullOrEmpty()) {
                                    tv.text = "null"
                                } else {
                                    tv.text = n
                                }
                            }.onError { _ ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onError
                                tv.text = "err"
                            }
                        }
                        tv.setOnClickListener {// 辅助触发无障碍功能正常
                            if (!isCurrentBinding(binding, token, sourceUrl)) return@setOnClickListener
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
                            Coroutine.async(callBack.scope, IO) {
                                evalUiJs(viewName, source, infoMap)
                            }.onSuccess { n ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onSuccess
                                if (n.isNullOrEmpty()) {
                                    tv.text = "null"
                                } else {
                                    tv.text = n
                                }
                            }.onError{ _ ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onError
                                tv.text = "err"
                            }
                        }
                        tv.setOnClickListener {
                            if (!isCurrentBinding(binding, token, sourceUrl)) return@setOnClickListener
                            val now = System.currentTimeMillis()
                            if (now - lastClickTime < 200) return@setOnClickListener
                            lastClickTime = now
                            val action = kind.action?.takeIf { it.isNotBlank() } ?: return@setOnClickListener
                            callBack.scope.launch(IO) {
                                evalButtonClick(action, source, infoMap, title, sourceJsExtensions)
                            }
                        }
                        tv.setOnTouchListener { view, event ->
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
                            Coroutine.async(callBack.scope, IO) {
                                evalUiJs(viewName, source, infoMap)
                            }.onSuccess { n ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onSuccess
                                if (n.isNullOrEmpty()) {
                                    ti.hint = "null"
                                } else {
                                    ti.hint = n
                                }
                            }.onError{ _ ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onError
                                ti.hint = "err"
                            }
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
                                if (!isCurrentBinding(binding, token, sourceUrl)) return
                                val reContent = s.toString()
                                infoMap[title] = reContent
                                if (kind.action != null && reContent != content) {
                                    actionJob?.cancel()
                                    actionJob = callBack.scope.launch(IO) {
                                        delay(600) //防抖
                                        evalButtonClick(kind.action, source, infoMap, title, sourceJsExtensions)
                                        content = reContent
                                    }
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
                            Coroutine.async(callBack.scope, IO) {
                                evalUiJs(viewName, source, infoMap)
                            }.onSuccess { n ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onSuccess
                                if (n.isNullOrEmpty()) {
                                    tv.text = char + "null"
                                } else {
                                    newName = n
                                    tv.text = if (left) char + n else n + char
                                }
                            }.onError{ _ ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onError
                                tv.text = char + "err"
                            }
                        }
                        tv.setOnClickListener {
                            if (!isCurrentBinding(binding, token, sourceUrl)) return@setOnClickListener
                            val now = System.currentTimeMillis()
                            if (now - lastClickTime < 200) return@setOnClickListener
                            lastClickTime = now
                            val currentIndex = chars.indexOf(char)
                            val nextIndex = (currentIndex + 1) % chars.size
                            char = chars.getOrNull(nextIndex) ?: ""
                            infoMap[title] = char
                            tv.text = if (left) char + newName else newName + char
                            val action = kind.action?.takeIf { it.isNotBlank() } ?: return@setOnClickListener
                            callBack.scope.launch(IO) {
                                evalButtonClick(action, source, infoMap, title, sourceJsExtensions)
                            }
                        }
                        tv.setOnTouchListener { view, event ->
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
                            Coroutine.async(callBack.scope, IO) {
                                evalUiJs(viewName, source, infoMap)
                            }.onSuccess { n ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onSuccess
                                if (n.isNullOrEmpty()) {
                                    spName.text = "null"
                                } else {
                                    spName.text = n
                                }
                            }.onError{ _ ->
                                if (!isCurrentBinding(binding, token, sourceUrl)) return@onError
                                spName.text = "err"
                            }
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
                                infoMap[title] = chars[position]
                                if (kind.action != null) {
                                    callBack.scope.launch(IO) {
                                        evalButtonClick(kind.action, source, infoMap, title, sourceJsExtensions)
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
        callBack.scope.launch {
            for (child in children) {
                when (child) {
                    is AutoCompleteTextView -> {
                        val watcher = child.getTag(R.id.text_watcher) as? TextWatcher
                        if (watcher != null) {
                            child.removeTextChangedListener(watcher)
                        }
                        textRecycler.add(child)
                    }
                    is TextView -> {
                        child.setOnTouchListener(null)
                        child.setOnClickListener(null)
                        recycler.add(child)
                    }
                    is LinearLayout -> {
                        child.findViewById<AppCompatSpinner>(R.id.sp_type)?.onItemSelectedListener = null
                        selectRecycler.add(child)
                    }
                }
            }
        }
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemFindBookBinding) {
        binding.apply {
            llTitle.setOnClickListener {
                val position = holder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnClickListener
                val source = getItemByLayoutPosition(position) ?: return@setOnClickListener
                val previous = expandedPosition()
                if (expandedSourceUrl == source.bookSourceUrl) {
                    expandedSourceUrl = null
                    scrollToSourceUrl = null
                } else {
                    expandedSourceUrl = source.bookSourceUrl
                    scrollToSourceUrl = source.bookSourceUrl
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
                if (position != RecyclerView.NO_POSITION) showMenu(binding, position)
            }
        }
    }

    fun compressExplore(): Boolean {
        val old = expandedPosition()
        if (old < 0) return false
        expandedSourceUrl = null
        scrollToSourceUrl = null
        notifyItemChanged(old)
        return true
    }

    fun refreshExpandedIfNoKinds(): Boolean {
        val position = expandedPosition()
        if (position < 0) return false
        val source = getItem(position) ?: return false
        if (!sourceKinds[source.bookSourceUrl].isNullOrEmpty()) return false
        refreshExplore(source, null)
        return true
    }

    fun onPause() {
        sourceKinds.clear()
        saveInfoMapJob?.cancel()
        saveInfoMapJob = callBack.scope.launch {
            exploreInfoMapList.snapshot().filter { (_, infoMap) -> infoMap.needSave }.map { (_, infoMap) ->
                launch {
                    infoMap.saveNow()
                }
            }.joinAll()
        }
    }

    private suspend fun loadExploreKinds(source: BookSourcePart): List<ExploreKind> {
        sourceKinds[source.bookSourceUrl]?.takeIf { it.isNotEmpty() }?.let {
            return it
        }
        val kinds = source.exploreKinds()
        if (kinds.isNotEmpty()) {
            sourceKinds[source.bookSourceUrl] = kinds
            return kinds
        }
        source.clearExploreKindsCache()
        return source.exploreKinds().also {
            sourceKinds[source.bookSourceUrl] = it
        }
    }

    private fun refreshExplore(source: BookSourcePart, binding: ItemFindBookBinding?) {
        val sourceUrl = source.bookSourceUrl
        val token = binding?.root?.getTag(R.id.p7_classic_bind_token)
        binding?.let { bound ->
            bound.root.post { if (isCurrentBinding(bound, token, sourceUrl)) bound.rotateLoading.visible() }
        }
        Coroutine.async(callBack.scope) {
            source.clearExploreKindsCache()
            sourceKinds[sourceUrl] = source.exploreKinds()
        }.onSuccess {
            // A source-specific action may finish after filter/reorder; never refresh a different row.
            val position = getItems().indexOfFirst { it.bookSourceUrl == sourceUrl }
            if (position >= 0) notifyItemChanged(position, false)
        }.onFinally {
            binding?.takeIf { isCurrentBinding(it, token, sourceUrl) }?.rotateLoading?.gone()
        }
    }

    private fun showMenu(binding: ItemFindBookBinding, position: Int): Boolean {
        val source = getItem(position) ?: return true
        val actions = buildList {
            add(ModernActionPopup.Action(context.getString(R.string.edit)) {
                callBack.editSource(source.bookSourceUrl)
            })
            add(ModernActionPopup.Action(context.getString(R.string.to_top)) {
                callBack.toTop(source)
            })
            if (source.hasLoginUrl) {
                add(ModernActionPopup.Action(context.getString(R.string.login)) {
                    context.startActivity<SourceLoginActivity> {
                        putExtra("type", "bookSource")
                        putExtra("key", source.bookSourceUrl)
                    }
                })
            }
            add(ModernActionPopup.Action(context.getString(R.string.search)) {
                callBack.searchBook(source)
            })
            add(ModernActionPopup.Action(context.getString(R.string.refresh)) {
                refreshExplore(source, binding)
            })
            add(ModernActionPopup.Action(context.getString(R.string.delete)) {
                callBack.deleteSource(source)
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
