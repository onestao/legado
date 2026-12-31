package io.legado.app.ui.book.read.config

import android.os.Bundle
import android.os.Build
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import io.legado.app.ui.management.SecondaryListEpoch
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import io.legado.app.R
import io.legado.app.ui.config.installManagementRouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.AiReadAloudUsageRecord
import io.legado.app.databinding.ActivityThemeManageBinding
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.applyUiBodyTypefaceDeep
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.themeCardColorOrDefault
import io.legado.app.lib.theme.themeMutedColorOrDefault
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.model.ReadBook
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.widget.compose.ComposeActionListDialog
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.utils.dpToPx
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AiReadAloudUsageRecordActivity : BaseActivity<ActivityThemeManageBinding>() {

    override val binding by viewBinding(ActivityThemeManageBinding::inflate)
    override val usePlatformRootBack get() = !AppConfig.isEInkMode
    // Quiet history navigation is native; an explicitly confirmed local
    // deletion temporarily owns Back until its existing DAO call returns.
    // Dialogs retain their own window and cancellation behavior.
    private var pendingDeletes = 0
    private var deletionBackCallback: OnBackPressedCallback? = null

    private val adapter = UsageAdapter()
    private val selectedIds = linkedSetOf<Long>()
    private var records: List<AiReadAloudUsageRecord> = emptyList()
    private val listGeneration = SecondaryListEpoch()
    private var typeFilter: String = ""
    private var currentBookOnly = false

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        if (usePlatformRootBack && Build.VERSION.SDK_INT >= 34) {
            deletionBackCallback = onBackPressedDispatcher.addCallback(this, false) {
                toastOnUi("正在处理消耗记录，请稍候")
            }
        }
        initView()
        initRouteHeader()
        load()
    }

    private fun deferCloseForDeletion(): Boolean {
        if (deletionBackCallback == null || pendingDeletes == 0 || isFinishing || isDestroyed ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return false
        toastOnUi("正在处理消耗记录，请稍候")
        return true
    }

    override fun finish() {
        if (!deferCloseForDeletion()) super.finish()
    }

    override fun finishAfterTransition() {
        if (!deferCloseForDeletion()) super.finishAfterTransition()
    }

    override fun onDestroy() {
        // Lifecycle also removes the callback. Clear this exact Activity's
        // owner before cancellation; old completions cannot re-enable it.
        deletionBackCallback?.isEnabled = false
        deletionBackCallback = null
        super.onDestroy()
    }

    private fun runDeletion(write: () -> Unit, after: () -> Unit) {
        val guard = deletionBackCallback
        if (guard == null) {
            // Older Android and E-Ink retain the existing behavior.
            lifecycleScope.launch(Dispatchers.IO) {
                write()
                withContext(Dispatchers.Main) {
                    after()
                    load()
                }
            }
            return
        }
        // Confirm/action callbacks run on Main. Fence before dispatching
        // the existing one local DAO operation; no retries or extra writes.
        if (isFinishing || isDestroyed) return
        pendingDeletes++
        guard.isEnabled = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { write() }
                after()
                load()
            } finally {
                pendingDeletes--
                if (deletionBackCallback === guard) guard.isEnabled = pendingDeletes > 0
            }
        }
    }

    private fun initView() = binding.run {
        tabBar.visibility = View.GONE
        btnAdd.text = "全选"
        btnAdd.background = UiCorner.actionSelector(
            themeCardColorOrDefault(),
            themeMutedColorOrDefault(),
            UiCorner.actionRadius(this@AiReadAloudUsageRecordActivity)
        )
        btnAdd.setOnClickListener { toggleSelectAll() }
        tvSummary.setTextColor(secondaryTextColor)
        recyclerView.layoutManager = LinearLayoutManager(this@AiReadAloudUsageRecordActivity)
        recyclerView.adapter = adapter
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        root.applyUiBodyTypefaceDeep(uiTypeface())
    }

    private fun initRouteHeader() {
        installManagementRouteHeader(binding.titleBar) {
            RouteHeader(
                title = "消耗记录",
                onBack = { supportFinishAfterTransition() },
                actions = listOf(
                    RouteHeaderAction(id = MENU_FILTER_TYPE, label = "类型筛选", placement = RouteHeaderPlacement.NEVER,
                        onClick = { dispatchHeaderAction(MENU_FILTER_TYPE) }),
                    RouteHeaderAction(id = MENU_FILTER_BOOK, label = "当前书/全部", placement = RouteHeaderPlacement.NEVER,
                        onClick = { dispatchHeaderAction(MENU_FILTER_BOOK) }),
                    RouteHeaderAction(id = MENU_DELETE_SELECTED, label = "删除选中", placement = RouteHeaderPlacement.NEVER,
                        onClick = { dispatchHeaderAction(MENU_DELETE_SELECTED) }),
                    RouteHeaderAction(id = MENU_CLEAR_ALL, label = "清空全部", placement = RouteHeaderPlacement.NEVER,
                        onClick = { dispatchHeaderAction(MENU_CLEAR_ALL) }),
                ),
            )
        }
    }

    private fun dispatchHeaderAction(id: Int) {
        when (id) {
            MENU_FILTER_TYPE -> showTypeFilter()
            MENU_FILTER_BOOK -> {
                currentBookOnly = !currentBookOnly
                selectedIds.clear()
                records = emptyList()
                adapter.submit(records)
                updateSummary()
                binding.tvSummary.setText(R.string.loading)
                load()
            }
            MENU_DELETE_SELECTED -> deleteSelected()
            MENU_CLEAR_ALL -> confirmClearAll()
        }
    }

    private fun load() {
        val generation = listGeneration.begin()
        val bookUrl = if (currentBookOnly) ReadBook.book?.bookUrl.orEmpty() else ""
        val requestedType = typeFilter
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                appDb.aiReadAloudUsageRecordDao.list(requestedType, bookUrl)
            }
            if (!listGeneration.accepts(generation)) return@launch
            records = loaded
            selectedIds.retainAll(records.mapTo(hashSetOf()) { it.id })
            adapter.submit(records)
            updateSummary()
        }
    }

    private fun updateSummary() {
        val totalInput = records.sumOf { it.inputTokens }
        val totalCached = records.sumOf { it.cachedInputTokens }
        val totalOutput = records.sumOf { it.outputTokens }
        val total = records.sumOf { it.totalTokens.takeIf { value -> value > 0 } ?: (it.inputTokens + it.outputTokens) }
        val typeText = typeLabel(typeFilter).takeIf { typeFilter.isNotBlank() } ?: "全部类型"
        val bookText = if (currentBookOnly) "当前书" else "全部书籍"
        binding.tvSummary.text = "$typeText · $bookText · ${records.size} 条 · 已选 ${selectedIds.size}\n输入 $totalInput · 缓存 $totalCached · 输出 $totalOutput · 总 $total"
        binding.btnAdd.text = if (records.isNotEmpty() && selectedIds.size == records.size) "取消全选" else "全选"
    }

    private fun showTypeFilter() {
        val types = listOf(
            "" to "全部",
            AiReadAloudUsageRecord.TYPE_ROLE to "多角色",
            AiReadAloudUsageRecord.TYPE_BGM to "配乐",
            AiReadAloudUsageRecord.TYPE_SFX to "音效",
            AiReadAloudUsageRecord.TYPE_AUDIO to "音频分析"
        )
        showDialogFragment(
            ComposeActionListDialog.create(
                title = "类型筛选",
                labels = types.map { if (it.first == typeFilter) "${it.second} ✓" else it.second },
                negativeText = getString(R.string.cancel),
                onSelected = { index ->
                    types.getOrNull(index)?.let { selected ->
                        typeFilter = selected.first
                        selectedIds.clear()
                        records = emptyList()
                        adapter.submit(records)
                        updateSummary()
                        binding.tvSummary.setText(R.string.loading)
                        load()
                    }
                }
            )
        )
    }

    private fun toggleSelectAll() {
        if (records.isEmpty()) return
        if (selectedIds.size == records.size) {
            selectedIds.clear()
        } else {
            selectedIds.clear()
            records.mapTo(selectedIds) { it.id }
        }
        adapter.submit(records)
        updateSummary()
    }

    private fun deleteSelected() {
        val ids = selectedIds.toList()
        if (ids.isEmpty()) {
            toastOnUi("请先长按选择记录")
            return
        }
        showDialogFragment(
            ComposeConfirmDialog.create(
                title = "删除记录",
                message = "确定删除选中的 ${ids.size} 条消耗记录？",
                positiveText = getString(R.string.delete),
                negativeText = getString(R.string.cancel),
                dangerPositive = true,
                onPositive = {
                    runDeletion({ appDb.aiReadAloudUsageRecordDao.deleteByIds(ids) }) {
                        selectedIds.clear()
                    }
                }
            )
        )
    }

    private fun confirmClearAll() {
        showDialogFragment(
            ComposeConfirmDialog.create(
                title = "清空记录",
                message = "确定清空所有朗读 AI 消耗记录？",
                positiveText = getString(R.string.clear),
                negativeText = getString(R.string.cancel),
                dangerPositive = true,
                onPositive = {
                    runDeletion({ appDb.aiReadAloudUsageRecordDao.clear() }) {
                        selectedIds.clear()
                    }
                }
            )
        )
    }

    private fun showRecordActions(record: AiReadAloudUsageRecord) {
        showDialogFragment(
            ComposeActionListDialog.create(
                title = typeLabel(record.type),
                labels = listOf("删除"),
                dangerIndices = setOf(0),
                negativeText = getString(R.string.cancel),
                onSelected = { index ->
                    if (index == 0) {
                        runDeletion({ appDb.aiReadAloudUsageRecordDao.delete(record.id) }) {
                            selectedIds.remove(record.id)
                        }
                    }
                }
            )
        )
    }

    private inner class UsageAdapter : RecyclerView.Adapter<UsageHolder>() {
        private var items: List<AiReadAloudUsageRecord> = emptyList()
        fun submit(value: List<AiReadAloudUsageRecord>) {
            items = value
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): UsageHolder =
            UsageHolder(ComposeView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: UsageHolder, position: Int) {
            val record = items[position]
            val toggle: () -> Unit = {
                if (items.getOrNull(holder.bindingAdapterPosition)?.id == record.id) {
                    if (!selectedIds.add(record.id)) selectedIds.remove(record.id)
                    submit(records)
                    updateSummary()
                }
            }
            holder.content.setContent {
                LegadoComposeTheme {
                    val palette = rememberAppManagementPalette()
                    AppManagementListRow(
                        title = buildString {
                            append(typeLabel(record.type)).append(" · ").append(statusLabel(record.status))
                            if (record.batchName.isNotBlank()) append(" · ").append(record.batchName)
                        },
                        subtitle = buildList {
                            add(record.chapterTitle.ifBlank { record.bookName.ifBlank { "未知章节" } })
                            add(listOfNotNull(formatTime(record.createdAt), record.modelId.takeIf { it.isNotBlank() }).joinToString(" · "))
                            add("输入 ${record.inputTokens} · 缓存 ${record.cachedInputTokens} · 输出 ${record.outputTokens}")
                            add("总 ${record.totalTokens.takeIf { it > 0 } ?: (record.inputTokens + record.outputTokens)}")
                            if (record.error.isNotBlank()) add(record.error)
                        }.joinToString("\n"),
                        palette = palette, modifier = Modifier.padding(bottom = 8.dp),
                        selected = record.id in selectedIds, selectionVisible = selectedIds.isNotEmpty(), onToggleSelection = toggle,
                        titleMaxLines = 3, subtitleMaxLines = Int.MAX_VALUE, minHeight = 64.dp, drawPanelImage = false,
                        onClick = {
                            if (items.getOrNull(holder.bindingAdapterPosition)?.id == record.id) {
                                if (selectedIds.isNotEmpty()) toggle() else showRecordActions(record)
                            }
                        },
                        onLongClick = toggle
                    )
                }
            }
        }
    }
    private class UsageHolder(val content: ComposeView) : RecyclerView.ViewHolder(content)

    companion object {
        private const val MENU_FILTER_TYPE = 1
        private const val MENU_FILTER_BOOK = 2
        private const val MENU_DELETE_SELECTED = 3
        private const val MENU_CLEAR_ALL = 4

        private val timeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

        private fun typeLabel(type: String): String = when (type) {
            AiReadAloudUsageRecord.TYPE_ROLE -> "多角色"
            AiReadAloudUsageRecord.TYPE_BGM -> "配乐"
            AiReadAloudUsageRecord.TYPE_SFX -> "音效"
            AiReadAloudUsageRecord.TYPE_AUDIO -> "音频分析"
            else -> "全部"
        }

        private fun statusLabel(status: String): String = when (status) {
            AiReadAloudUsageRecord.STATUS_SUCCESS -> "成功"
            AiReadAloudUsageRecord.STATUS_FAILED -> "失败"
            AiReadAloudUsageRecord.STATUS_CACHE -> "缓存"
            else -> status.ifBlank { "未知" }
        }

        private fun formatTime(time: Long): String {
            return if (time > 0) timeFormat.format(Date(time)) else "-"
        }
    }
}
