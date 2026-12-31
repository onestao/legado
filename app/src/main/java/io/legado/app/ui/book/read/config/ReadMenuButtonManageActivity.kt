package io.legado.app.ui.book.read.config

import android.graphics.Color
import android.content.Intent
import android.app.Activity
import android.animation.ValueAnimator
import android.content.DialogInterface
import android.os.Build
import android.os.Bundle
import io.legado.app.ui.widget.compose.RouteHeaderAnchor
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.config.installManagementRouteHeader
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReadMenuCustomButton
import io.legado.app.databinding.ActivityThemeManageBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.databinding.ItemThemePackageBinding
import io.legado.app.help.http.newCallResponseBody
import io.legado.app.help.http.importHttpClient as okHttpClient
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.AlertBuilder
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.applyUiBodyTypefaceDeep
import io.legado.app.lib.theme.applyUiLabelStyle
import io.legado.app.lib.theme.applyUiSectionTitleStyle
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.themeCardColorOrDefault
import io.legado.app.lib.theme.themeMutedColorOrDefault
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.ui.book.read.ReadMenuButtonIconHelper
import io.legado.app.ui.book.read.ReaderMenuIconContent
import io.legado.app.ui.widget.compose.menuicon.MenuIconScale
import io.legado.app.ui.book.read.ReadMenuButtonConfig
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.postEvent
import io.legado.app.utils.readText
import io.legado.app.utils.sendToClip
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable
import java.util.UUID

class ReadMenuButtonManageActivity : BaseActivity<ActivityThemeManageBinding>() {

    override val binding by viewBinding(ActivityThemeManageBinding::inflate)
    private val adapter = ButtonAdapter()
    private var layout = ReadMenuButtonConfig.defaultLayout()
    private var rowIndex = 0
    private var customButtons: Map<Long, ReadMenuCustomButton> = emptyMap()
    private val nativeBackEligible by lazy(LazyThreadSafetyMode.NONE) {
        ENABLE_REVIEWED_NATIVE_BACK && Build.VERSION.SDK_INT >= 34 &&
                !AppConfig.isEInkMode && ValueAnimator.areAnimatorsEnabled()
    }
    override val usePlatformRootBack: Boolean get() = nativeBackEligible
    private val backState = ReadMenuBackState()
    private var resumed = false
    private var destroyed = false
    private var modelReady = false
    private var rendered = false
    // Same protected Back state now follows the actual Compose popup lease.
    private var overflowLease: Any? = null
    private var overflowPopup: ModernActionPopup.Handle? = null
    private val overflowOpen get() = overflowLease != null
    private var backCallback: OnBackPressedCallback? = null
    private var drag: DragSession? = null
    private var touchHelper: ItemTouchHelper? = null
    private val dragEpoch = ReadMenuDragEpoch()
    private val helperRebindPending get() = dragEpoch.rebindPending
    private var deferredLoad = false
    private var workJob: Job? = null
    private var external: ExternalRequest? = null
    private val abandonedRequests = ReadMenuExternalQuarantine<ExternalKind>()
    private val dialogs = linkedMapOf<Any, AlertDialog?>()
    private val loadLater = Runnable {
        deferredLoad = false
        if (uiAlive) load()
    }
    private val rebindHelperLater = Runnable {
        if (uiAlive && resumed && drag == null && helperRebindPending) rebindDragHelper()
    }
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        rendered = modelReady && binding.root.isLaidOut &&
                !binding.recyclerView.isComputingLayout && !binding.recyclerView.hasPendingAdapterUpdates()
        refreshBack()
        true
    }
    private val commitChanged: () -> Unit = {
        if (uiAlive) {
            if (!commitGate.busy && resumed && external == null && !backState.working &&
                drag == null && dialogs.isEmpty()
            ) {
                load()
            }
            refreshBack()
        }
    }
    private val uiAlive get() = !destroyed && !isFinishing && !isDestroyed
    private val canInteract get() = uiAlive && resumed && modelReady && drag == null &&
            !helperRebindPending && external == null && !backState.working && !commitGate.busy && dialogs.isEmpty() && !overflowOpen

    private val editCustomButton = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = acceptExternal(ExternalKind.EDIT) ?: return@registerForActivityResult
        val id = result.data?.getLongExtra("id", 0L)?.takeIf { it > 0 }
        try {
            // Editing an existing library entry is not an instruction to add
            // it to another row. Only a newly created, still-live id is placed.
            if (request.editId == 0L && result.resultCode == Activity.RESULT_OK &&
                id != null && appDb.readMenuCustomButtonDao.get(id) != null
            ) {
                val ref = ReadMenuButtonConfig.ButtonRef(ReadMenuButtonConfig.TYPE_CUSTOM, id.toString())
                appendRefs(request.target, listOf(ref))
            }
            if (uiAlive) load()
        } finally { refreshBack() }
    }

    private val selectIconFile = registerForActivityResult(HandleFileContract()) { result ->
        val request = acceptExternal(ExternalKind.ICON, result.uri != null, result.value)
            ?: return@registerForActivityResult
        val uri = result.uri ?: run { refreshBack(); return@registerForActivityResult }
        val ref = request.ref ?: run { refreshBack(); return@registerForActivityResult }
        runWork { token ->
            if (!targetCurrent(request.target) || ref !in request.target.expected) {
                toastOnUi(R.string.read_menu_guard_layout_changed)
                return@runWork
            }
            // Unique bounded staging and actual Coil decode happen on IO.
            // No old asset is touched while the picker result is cancellable.
            val asset = ReadMenuButtonIconHelper.assetStore(applicationContext).save(uri)
            commitIconRef(token, request.target, ref, ref.withIconPath(request.nightIcon, asset.path))
        }
        refreshBack()
    }

    private val importCustomButton = registerForActivityResult(HandleFileContract()) { result ->
        val request = acceptExternal(ExternalKind.IMPORT, result.uri != null, result.value)
            ?: return@registerForActivityResult
        result.uri?.let { uri ->
            runWork { token ->
                val buttons = withContext(Dispatchers.IO) {
                    parseImportedButtons(uri.readText(this@ReadMenuButtonManageActivity))
                }
                importButtons(token, request.target, buttons)
            }
        }
        refreshBack()
    }

    private val exportCustomButton = registerForActivityResult(HandleFileContract()) { result ->
        acceptExternal(ExternalKind.EXPORT, result.uri != null, result.value)
            ?: return@registerForActivityResult
        result.uri?.let { uri ->
            val url = uri.toString()
            if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                trackedAlert(R.string.upload_url) {
                    setMessage(url)
                    positiveButton(R.string.copy_text) {
                        if (uiAlive) {
                            sendToClip(url)
                            toastOnUi(R.string.copy_complete)
                        }
                    }
                    negativeButton(R.string.cancel)
                }
            } else if (uiAlive) {
                toastOnUi(R.string.export_success)
            }
        }
        refreshBack()
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        rowIndex = savedInstanceState?.getInt(STATE_ROW)?.takeIf { it in 0..1 } ?: 0
        restoreExternalOwners(savedInstanceState)
        backCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { finish() }
        }.also { onBackPressedDispatcher.addCallback(this, it) }
        initView()
        commitGate.addListener(commitChanged)
        if (usePlatformRootBack) binding.root.viewTreeObserver.addOnPreDrawListener(preDraw)
        load()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (touchHelper == null || helperRebindPending) rebindDragHelper()
        if (external == null && !backState.working && drag == null && dialogs.isEmpty()) load()
        refreshBack()
    }

    override fun onPause() {
        resumed = false
        overflowPopup?.dismiss()
        // Persist an explicitly dragged order once, even where the platform
        // omits the usual clearView callback during an outgoing window.
        settleDrag(reconnect = false)
        refreshBack()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        settleDrag(reconnect = resumed)
        outState.putInt(STATE_ROW, rowIndex)
        val quarantined = abandonedRequests.snapshot()
        outState.putBundle(STATE_ABANDONED_NONCES, Bundle().apply {
            quarantined.forEach { (kind, nonce) -> putString(kind.name, nonce) }
        })
        // Preserve kind names as a conservative downgrade/corrupt-value
        // fallback, not as authority to fabricate a missing nonce.
        outState.putStringArrayList(STATE_ABANDONED, ArrayList(quarantined.keys.map { it.name }))
        outState.putStringArrayList(STATE_ABANDONED_LOCKED, ArrayList(abandonedRequests.lockedSnapshot().map { it.name }))
        external?.let { request ->
            outState.putString(STATE_EXTERNAL, request.kind.name)
            outState.putInt(STATE_EXTERNAL_ROW, request.target.row)
            outState.putString(STATE_EXTERNAL_REFS, GSON.toJson(request.target.expected))
            outState.putString(STATE_EXTERNAL_REF, request.ref?.let { GSON.toJson(it) })
            outState.putBoolean(STATE_EXTERNAL_NIGHT, request.nightIcon)
            outState.putString(STATE_EXTERNAL_NONCE, request.nonce)
            outState.putLong(STATE_EXTERNAL_EDIT_ID, request.editId)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        destroyed = true
        overflowPopup?.dismiss()
        overflowLease = null
        overflowPopup = null
        // A committed DAO mutation may be finishing on the shared local
        // gate. Never retain the dead view or launch a new mutation here.
        commitGate.removeListener(commitChanged)
        backCallback?.remove()
        backCallback = null
        binding.root.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        binding.root.removeCallbacks(loadLater)
        binding.root.removeCallbacks(rebindHelperLater)
        detachDragHelper()
        dialogs.values.toList().forEach { it?.dismiss() }
        dialogs.clear()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        refreshBack()
    }

    private fun refreshBack() {
        if (destroyed) return
        val callback = backCallback ?: return
        val insets = ViewCompat.getRootWindowInsets(binding.root)
        callback.isEnabled = !usePlatformRootBack || !backState.quiet(
            ready = modelReady && rendered && resumed && uiAlive && hasWindowFocus() &&
                    insets != null && !AppConfig.isEInkMode && ValueAnimator.areAnimatorsEnabled(),
            imeVisible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true,
            overflow = overflowOpen,
            external = external != null,
            committing = commitGate.busy,
            dialog = dialogs.isNotEmpty(),
            drag = drag != null || helperRebindPending
        )
    }

    private fun allowFinish(): Boolean {
        if (destroyed || isFinishing || backCallback == null) return true
        val ime = ViewCompat.getRootWindowInsets(binding.root)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        return when (backState.exit(
            imeVisible = ime, overflow = overflowOpen, external = external != null,
            committing = commitGate.busy, dialog = dialogs.isNotEmpty(),
            drag = drag != null || helperRebindPending
        )) {
            ReadMenuExit.DISMISS_DIALOG -> {
                dialogs.values.lastOrNull()?.dismiss()
                false
            }
            ReadMenuExit.DISMISS_OVERFLOW -> { overflowPopup?.dismiss(); false }
            ReadMenuExit.HIDE_IME -> {
                ViewCompat.getWindowInsetsController(binding.root)?.hide(WindowInsetsCompat.Type.ime())
                false
            }
            ReadMenuExit.SETTLE_DRAG -> { settleDrag(reconnect = true); false }
            ReadMenuExit.CANCEL_WORK -> { workJob?.cancel(); false }
            ReadMenuExit.WAIT -> {
                if (external != null && resumed && hasWindowFocus() && !commitGate.busy) {
                    confirmAbandonExternal()
                } else toastOnUi(R.string.read_menu_guard_busy)
                false
            }
            ReadMenuExit.FINISH -> true
        }
    }

    override fun finish() {
        if (allowFinish()) super.finish()
    }

    override fun finishAfterTransition() {
        if (allowFinish()) super.finishAfterTransition()
    }

    private fun restoreExternalOwners(state: Bundle?) {
        if (state == null) return
        val stored = runCatching { state.getBundle(STATE_ABANDONED_NONCES) }.getOrNull()
        val names = runCatching { stored?.keySet()?.toList() }.getOrNull()
        val legacy: List<*>? = runCatching { state.getStringArrayList(STATE_ABANDONED)?.toList() }.getOrNull()
        val locked: List<*>? = runCatching { state.getStringArrayList(STATE_ABANDONED_LOCKED)?.toList() }.getOrNull()
        fun savedKey(key: String) = runCatching { state.containsKey(key) }.getOrDefault(true)
        // Unknown/malformed kind information cannot identify a specific
        // launcher or prove how many callbacks remain. Lock until reopening.
        var unknownKind = (savedKey(STATE_ABANDONED_NONCES) && names == null && legacy == null) ||
                (savedKey(STATE_ABANDONED) && legacy == null && names == null) ||
                (savedKey(STATE_ABANDONED_LOCKED) && locked == null)
        (names.orEmpty() + legacy.orEmpty()).distinct().forEach { item ->
            val name = item as? String
            val kind = name?.let { runCatching { ExternalKind.valueOf(it) }.getOrNull() }
            if (kind == null) unknownKind = true
            else abandonedRequests.restore(kind, runCatching { stored?.getString(kind.name) }.getOrNull())
        }
        locked.orEmpty().forEach { item ->
            val kind = (item as? String)?.let { runCatching { ExternalKind.valueOf(it) }.getOrNull() }
            if (kind == null) unknownKind = true
            else abandonedRequests.lockUntilReopen(kind)
        }
        val restored = runCatching { restoreExternal(state) }.getOrNull()
        if (restored != null) {
            if (abandonedRequests.contains(restored.kind)) {
                // Inconsistent snapshot: two owners could still produce a
                // result. Never let one terminal result release this kind.
                abandonedRequests.lockUntilReopen(restored.kind)
            } else external = restored
        } else if (savedKey(STATE_EXTERNAL)) {
            // Saved launcher exists but target or nonce is unusable.
            // Quarantine that kind rather than admitting a new request that
            // could consume a still-outstanding untagged result.
            val kind = runCatching { ExternalKind.valueOf(state.getString(STATE_EXTERNAL).orEmpty()) }.getOrNull()
            if (kind == null) unknownKind = true
            else if (abandonedRequests.contains(kind)) abandonedRequests.lockUntilReopen(kind)
            else abandonedRequests.restore(kind, runCatching { state.getString(STATE_EXTERNAL_NONCE) }.getOrNull())
        }
        if (unknownKind) {
            ExternalKind.entries.forEach { abandonedRequests.lockUntilReopen(it) }
            external = null
        }
    }

    @Suppress("DEPRECATION") // inspect saved primitive type; getLong/getBoolean silently default
    private fun restoreExternal(state: Bundle?): ExternalRequest? {
        val kind = state?.getString(STATE_EXTERNAL)?.let {
            runCatching { ExternalKind.valueOf(it) }.getOrNull()
        } ?: return null
        val row = state.getInt(STATE_EXTERNAL_ROW, -1).takeIf { it in 0..1 } ?: return null
        val refs = state.getString(STATE_EXTERNAL_REFS)?.let {
            GSON.fromJsonArray<ReadMenuButtonConfig.ButtonRef>(it).getOrNull()
        } ?: return null
        val ref = state.getString(STATE_EXTERNAL_REF)?.let {
            GSON.fromJsonObject<ReadMenuButtonConfig.ButtonRef>(it).getOrNull()
        }
        if (kind == ExternalKind.ICON && (ref == null || ref !in refs)) return null
        val nonce = savedReadMenuNonce(state.getString(STATE_EXTERNAL_NONCE)) ?: return null
        val editId = if (kind == ExternalKind.EDIT) {
            savedReadMenuEditId(state.get(STATE_EXTERNAL_EDIT_ID)) ?: return null
        } else 0L
        val nightIcon = if (kind == ExternalKind.ICON) {
            state.get(STATE_EXTERNAL_NIGHT) as? Boolean ?: return null
        } else false
        return ExternalRequest(kind, ReadMenuRowTarget(row, refs.toList()), ref, nightIcon, nonce, editId)
    }

    private fun beginExternal(request: ExternalRequest, launch: () -> Unit) {
        if (!uiAlive || external != null || drag != null || helperRebindPending ||
            backState.working || commitGate.busy
        ) return
        if (abandonedRequests.contains(request.kind)) {
            toastOnUi(R.string.read_menu_guard_reopen)
            return
        }
        external = request
        refreshBack()
        try {
            launch()
        } catch (e: Exception) {
            if (external === request) external = null
            refreshBack()
            toastOnUi(R.string.can_not_open)
        }
    }

    private fun acceptExternal(
        kind: ExternalKind, hasUri: Boolean = false, returnedNonce: String? = null
    ): ExternalRequest? {
        // Quarantined launchers drain only their own terminal result, never
        // hand it on as an active result. URI null does not imply cancellation:
        // HandleFileContract may reject a URI while preserving a foreign echo.
        if (abandonedRequests.contains(kind)) {
            if (abandonedRequests.releaseIfMatches(kind, kind.echoedFile, hasUri, returnedNonce)) {
                refreshBack()
            }
            return null
        }
        val request = external?.takeIf { it.kind == kind } ?: return null
        val matches = if (kind.echoedFile) {
            matchesReadMenuFileResult(hasUri, request.nonce, returnedNonce)
        } else {
            matchesReadMenuExternalResult(false, hasUri, request.nonce, returnedNonce)
        }
        if (!matches) return null
        // Do not refresh native eligibility until the synchronous handoff to
        // work/dialog is complete (or the correlated cancellation refreshes).
        external = null
        return request.takeIf { uiAlive }
    }

    private fun confirmAbandonExternal() {
        val request = external ?: return
        trackedAlert(getString(R.string.cancel), allowExternal = true) {
            setMessage(R.string.read_menu_guard_abandon)
            yesButton {
                if (uiAlive && external === request &&
                    abandonedRequests.abandon(request.kind, request.nonce)
                ) {
                    external = null
                    load()
                    refreshBack()
                }
            }
            noButton()
        }
    }

    private fun runWork(action: suspend (Any) -> Unit) {
        if (!uiAlive || external != null || drag != null || helperRebindPending || commitGate.busy) return
        val token = backState.beginWork() ?: return
        refreshBack()
        workJob = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                action(token)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (uiAlive) toastOnUi(R.string.read_menu_guard_operation_failed)
            } finally {
                if (backState.endWork(token)) {
                    workJob = null
                    if (uiAlive) { load(); refreshBack() }
                }
            }
        }
        workJob?.start()
    }

    // A real, explicitly confirmed local DAO mutation is admitted before
    // starting IO; retain only that bounded write across Activity replacement.
    // Parsing and network requests remain cancellable. No UI accesses after destroy.
    private suspend fun commitLocal(token: Any, action: suspend () -> Unit) {
        if (!uiAlive || !backState.ownsWork(token) || !commitGate.acquire(token)) return
        withContext(NonCancellable) {
            try {
                action()
            } finally {
                commitGate.release(token)
            }
        }
    }

    private fun trackedAlert(title: Int, body: AlertBuilder<DialogInterface>.() -> Unit) =
        trackedAlert(getString(title), body = body)

    private fun trackedAlert(
        title: CharSequence, allowExternal: Boolean = false, body: AlertBuilder<DialogInterface>.() -> Unit
    ) {
        if (!uiAlive || (external != null && !allowExternal) || drag != null ||
            helperRebindPending || commitGate.busy
        ) return
        val token = Any()
        dialogs[token] = null
        refreshBack()
        try {
            val dialog = alert(title) {
                body()
                onDismiss {
                    dialogs.remove(token)
                    refreshBack()
                }
            }
            if (dialogs.containsKey(token)) dialogs[token] = dialog
        } catch (e: Exception) {
            dialogs.remove(token)
            refreshBack()
            throw e
        }
    }

    private fun trackedSelector(
        title: CharSequence, items: List<CharSequence>, onClick: (DialogInterface, Int) -> Unit
    ) = trackedAlert(title) {
        items(items) { dialog, index ->
            if (uiAlive && !backState.working && external == null && !commitGate.busy) onClick(dialog, index)
        }
    }

    private fun initView() = binding.run {
        installManagementRouteHeader(titleBar) {
            RouteHeader(
                title = stringResource(R.string.read_menu_button_manage),
                onBack = { finish() },
                actions = listOf(RouteHeaderAction(
                    id = MENU_RESET,
                    label = stringResource(R.string.more_menu),
                    icon = painterResource(R.drawable.ic_more_vert),
                    onAnchoredClick = ::showResetOverflow,
                )),
            )
        }
        tabBar.background = UiCorner.opaqueRounded(
            themeMutedColorOrDefault(),
            UiCorner.panelRadius(this@ReadMenuButtonManageActivity)
        )
        listOf(btnDay, btnNight).forEach {
            it.background = UiCorner.actionSelector(
                Color.TRANSPARENT,
                themeCardColorOrDefault(),
                UiCorner.actionRadius(this@ReadMenuButtonManageActivity)
            )
        }
        btnDay.text = getString(R.string.read_menu_first_row)
        btnNight.text = getString(R.string.read_menu_second_row)
        btnAdd.text = getString(R.string.read_menu_add_button)
        btnAdd.background = UiCorner.actionSelector(
            themeCardColorOrDefault(),
            themeMutedColorOrDefault(),
            UiCorner.actionRadius(this@ReadMenuButtonManageActivity)
        )
        btnAdd.setOnClickListener { if (canInteract) showAddButtonDialog() }
        tvSummary.applyUiLabelStyle(this@ReadMenuButtonManageActivity)
        tvSummary.setTextColor(secondaryTextColor)
        recyclerView.layoutManager = LinearLayoutManager(this@ReadMenuButtonManageActivity)
        recyclerView.adapter = adapter
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        attachDragHelper()
        btnDay.setOnClickListener {
            if (canInteract && rowIndex != 0) {
                rowIndex = 0
                load()
            }
        }
        btnNight.setOnClickListener {
            if (canInteract && rowIndex != 1) {
                rowIndex = 1
                load()
            }
        }
        root.applyUiBodyTypefaceDeep(this@ReadMenuButtonManageActivity.uiTypeface())
        updateTabs()
    }

    private fun showResetOverflow(anchor: RouteHeaderAnchor) {
        if (!uiAlive || !resumed || overflowOpen || !anchor.isCurrent()) return
        val lease = Any()
        overflowLease = lease
        refreshBack()
        fun current(): Boolean = overflowLease === lease && uiAlive && resumed && anchor.isCurrent()
        val handle = ModernActionPopup.show(
            anchorHost = anchor.host,
            anchorBoundsInWindow = anchor.boundsInWindow,
            actions = listOf(ModernActionPopup.Action(getString(R.string.reset)) {
                // Preserve every original reset guard and the existing
                // tracked confirmation/expected-layout commit gate.
                if (current() && modelReady && drag == null && external == null &&
                    !helperRebindPending && !backState.working && !commitGate.busy && dialogs.isEmpty()
                ) resetLayout()
            }),
            canDispatch = ::current,
            onClosed = {
                if (overflowLease === lease) {
                    overflowLease = null
                    overflowPopup = null
                    refreshBack()
                }
            },
        )
        if (handle == null) {
            if (overflowLease === lease) {
                overflowLease = null
                refreshBack()
            }
        } else if (overflowLease === lease) {
            overflowPopup = handle
        } else {
            handle.dismiss()
        }
    }

    private fun load() {
        if (!uiAlive || drag != null || backState.working || commitGate.busy) return
        modelReady = false
        rendered = false
        refreshBack()
        if (binding.recyclerView.isComputingLayout) {
            if (!deferredLoad) { deferredLoad = true; binding.root.post(loadLater) }
            return
        }
        layout = ReadMenuButtonConfig.load(this)
        customButtons = appDb.readMenuCustomButtonDao.all().associateBy { it.id }
        adapter.items = currentRow()
        binding.tvSummary.text = getString(R.string.read_menu_button_summary)
        updateTabs()
        modelReady = true
        binding.root.invalidate()
        refreshBack()
    }

    private fun updateTabs() = binding.run {
        btnDay.isSelected = rowIndex == 0
        btnNight.isSelected = rowIndex == 1
        btnDay.setTextColor(if (rowIndex == 0) accentColor else primaryTextColor)
        btnNight.setTextColor(if (rowIndex == 1) accentColor else primaryTextColor)
    }

    private fun currentRow(): List<ReadMenuButtonConfig.ButtonRef> {
        return if (rowIndex == 0) layout.firstRow else layout.secondRow
    }

    private fun snapshotRow(): ReadMenuRowTarget<ReadMenuButtonConfig.ButtonRef> =
        ReadMenuRowTarget(rowIndex, currentRow().toList())

    private fun targetCurrent(target: ReadMenuRowTarget<ReadMenuButtonConfig.ButtonRef>): Boolean {
        val latest = ReadMenuButtonConfig.load(applicationContext)
        return target.matches(latest.firstRow, latest.secondRow)
    }

    // A local optimistic comparison, not a cross-process/restore CAS.
    // Preserve the *latest* other row instead of overwriting it with a stale copy.
    private fun commitRow(
        target: ReadMenuRowTarget<ReadMenuButtonConfig.ButtonRef>,
        row: List<ReadMenuButtonConfig.ButtonRef>,
        notifyConflict: Boolean = true
    ): Boolean {
        val latest = ReadMenuButtonConfig.load(applicationContext)
        val merged = target.merge(latest.firstRow, latest.secondRow, row)
        if (merged == null) {
            if (notifyConflict && uiAlive) toastOnUi(R.string.read_menu_guard_layout_changed)
            return false
        }
        val proposed = ReadMenuButtonConfig.ButtonLayout(merged.first, merged.second)
        if (proposed != latest) {
            ReadMenuButtonConfig.save(applicationContext, proposed)
            notifyReadMenuChanged()
        }
        if (uiAlive && !backState.working && !commitGate.busy) load()
        return true
    }

    private fun saveLayout(
        newLayout: ReadMenuButtonConfig.ButtonLayout,
        expected: ReadMenuButtonConfig.ButtonLayout = layout
    ): Boolean {
        val latest = ReadMenuButtonConfig.load(applicationContext)
        if (expected != latest) {
            if (uiAlive) {
                toastOnUi(R.string.read_menu_guard_layout_changed)
                load()
            }
            return false
        }
        if (newLayout != latest) {
            ReadMenuButtonConfig.save(applicationContext, newLayout)
            notifyReadMenuChanged()
        }
        load()
        return true
    }

    private fun appendRefs(
        target: ReadMenuRowTarget<ReadMenuButtonConfig.ButtonRef>,
        refs: List<ReadMenuButtonConfig.ButtonRef>,
        notifyConflict: Boolean = true
    ): Boolean {
        val row = target.expected.toMutableList()
        refs.forEach { ref ->
            if (row.none { it.type == ref.type && it.id == ref.id }) row.add(ref)
        }
        return commitRow(target, row, notifyConflict)
    }

    private fun notifyReadMenuChanged() {
        postEvent(EventBus.READ_MENU_BUTTON_CHANGED, true)
    }

    private fun showAddButtonDialog() {
        val usedIds = (layout.firstRow + layout.secondRow)
            .filter { it.type == ReadMenuButtonConfig.TYPE_BUILTIN }
            .map { it.id }
            .toSet()
        val candidates = buildList {
            builtinCandidates()
                .filterNot { it.id in usedIds }
                .forEach { add(AddCandidate(buttonTitle(it), AddAction.AddRef(it))) }
            val usedCustomIds = (layout.firstRow + layout.secondRow)
                .filter { it.type == ReadMenuButtonConfig.TYPE_CUSTOM }
                .mapNotNull { it.id.toLongOrNull() }
                .toSet()
            customButtons.values
                .forEach { button ->
                    val usedMark = if (button.id in usedCustomIds) " (${getString(R.string.theme_source_using)})" else ""
                    add(
                        AddCandidate(
                            "${getString(R.string.read_menu_existing_custom_button)}：${button.displayName()}$usedMark  \u22EE",
                            AddAction.ExistingCustom(button)
                        )
                    )
                }
            add(AddCandidate(getString(R.string.read_menu_create_custom_button), AddAction.CreateCustom))
            add(AddCandidate(getString(R.string.import_str), AddAction.ImportCustom))
        }
        if (candidates.isEmpty()) {
            toastOnUi(R.string.read_menu_no_available_button)
            return
        }
        trackedSelector(
            getString(R.string.read_menu_add_button),
            candidates.map { it.title }
        ) { _, index ->
            when (val action = candidates[index].action) {
                is AddAction.AddRef -> addButton(action.ref)
                is AddAction.ExistingCustom -> showExistingCustomButtonActions(action.button)
                AddAction.CreateCustom -> openCustomButtonEdit()
                AddAction.ImportCustom -> showImportButtonActions()
            }
        }
    }

    private fun customButtonRef(button: ReadMenuCustomButton): ReadMenuButtonConfig.ButtonRef {
        return ReadMenuButtonConfig.ButtonRef(
            ReadMenuButtonConfig.TYPE_CUSTOM,
            button.id.toString()
        )
    }

    private fun addButton(ref: ReadMenuButtonConfig.ButtonRef) {
        if (!uiAlive) return
        appendRefs(snapshotRow(), listOf(ref))
    }

    private fun builtinCandidates(): List<ReadMenuButtonConfig.ButtonRef> {
        return buildList {
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.SEARCH))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.AUTO_PAGE))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.REPLACE_RULE))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.NIGHT_THEME))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.CATALOG))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.READ_ALOUD))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.READ_STYLE))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.SETTING))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.READ_ASSISTANT))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.AI_SUMMARY))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.PARAGRAPH_RULES))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.BUBBLE))
            add(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.CHARACTERS))
        }
    }

    private fun moveToOtherRow(ref: ReadMenuButtonConfig.ButtonRef) {
        val first = layout.firstRow.toMutableList()
        val second = layout.secondRow.toMutableList()
        val source = if (rowIndex == 0) first else second
        val destination = if (rowIndex == 0) second else first
        if (destination.any { it.type == ref.type && it.id == ref.id }) {
            toastOnUi(R.string.read_menu_guard_layout_changed)
            return
        }
        if (!source.remove(ref)) return
        destination.add(ref)
        saveLayout(ReadMenuButtonConfig.ButtonLayout(first, second))
    }

    private fun openCustomButtonEdit(id: Long = 0L) {
        beginExternal(ExternalRequest(ExternalKind.EDIT, snapshotRow(), editId = id)) {
            editCustomButton.launch(Intent(this, ReadMenuCustomButtonEditActivity::class.java).apply {
                if (id > 0) putExtra("id", id)
            })
        }
    }

    private fun showImportButtonActions() {
        trackedSelector(
            getString(R.string.import_str),
            listOf(getString(R.string.import_str), getString(R.string.import_on_line))
        ) { _, index ->
            when (index) {
                0 -> launchImportButtonFile()
                1 -> showImportButtonUrlDialog()
            }
        }
    }

    private fun launchImportButtonFile() {
        val request = ExternalRequest(ExternalKind.IMPORT, snapshotRow())
        beginExternal(request) {
            importCustomButton.launch {
                value = request.nonce
                mode = HandleFileContract.FILE
                title = getString(R.string.import_str)
                allowExtensions = arrayOf("json")
            }
        }
    }

    private fun showImportButtonUrlDialog() {
        trackedAlert(R.string.import_on_line) {
            val dialogBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "https://..."
            }
            customView { dialogBinding.root }
            okButton {
                val url = dialogBinding.editView.text?.toString().orEmpty().trim()
                if (url.isNotEmpty()) importButtonsFromUrl(url)
            }
            cancelButton()
        }
    }

    private fun importButtonsFromUrl(url: String) {
        val target = snapshotRow()
        runWork { token ->
            val text = withContext(Dispatchers.IO) {
                okHttpClient.newCallResponseBody { url(url) }.use { it.string() }
            }
            importButtons(token, target, parseImportedButtons(text))
        }
    }

    private fun parseImportedButtons(raw: String): List<ReadMenuCustomButton> {
        val text = raw.trim()
        if (text.isBlank()) return emptyList()
        GSON.fromJsonArray<ReadMenuCustomButton>(text).getOrNull()?.let { return it }
        GSON.fromJsonObject<ReadMenuCustomButton>(text).getOrNull()?.let { return listOf(it) }
        return emptyList()
    }

    private suspend fun importButtons(
        token: Any, target: ReadMenuRowTarget<ReadMenuButtonConfig.ButtonRef>,
        buttons: List<ReadMenuCustomButton>
    ) {
        if (buttons.isEmpty()) {
            if (uiAlive) toastOnUi(R.string.wrong_format)
            return
        }
        if (!targetCurrent(target)) {
            if (uiAlive) toastOnUi(R.string.read_menu_guard_layout_changed)
            return
        }
        commitLocal(token) {
            val importedIds = withContext(Dispatchers.IO) {
                appDb.runInTransaction(Callable {
                    var order = (appDb.readMenuCustomButtonDao.maxOrder() ?: 0) + 1
                    buttons.mapNotNull { imported ->
                        val normalized = imported.copy(
                            id = 0L, name = imported.name.trim(), order = order++,
                            updateTime = System.currentTimeMillis()
                        )
                        if (normalized.name.isBlank() || normalized.script.isBlank()) null
                        else appDb.readMenuCustomButtonDao.insert(normalized)
                    }
                })
            }
            if (importedIds.isEmpty()) {
                if (uiAlive) toastOnUi(R.string.wrong_format)
            } else {
                val refs = importedIds.map { id ->
                    ReadMenuButtonConfig.ButtonRef(ReadMenuButtonConfig.TYPE_CUSTOM, id.toString())
                }
                // A confirmed import is retained in the custom-button library
                // even if a concurrent layout change invalidates auto-placement.
                val placed = appendRefs(target, refs, notifyConflict = false)
                if (!placed) notifyReadMenuChanged()
                if (uiAlive) toastOnUi(
                    if (placed) R.string.success else R.string.read_menu_guard_import_unplaced
                )
            }
        }
    }

    private fun exportButton(button: ReadMenuCustomButton) {
        beginExternal(ExternalRequest(ExternalKind.EXPORT, snapshotRow())) {
            exportCustomButton.launch {
                mode = HandleFileContract.EXPORT
                fileData = HandleFileContract.FileData(
                    "${sanitizeFileName(button.displayName())}.json",
                    GSON.toJson(button).toByteArray(),
                    "application/json"
                )
            }
        }
    }

    private fun sanitizeFileName(name: String): String {
        return name.trim().ifBlank { "read_menu_custom_button" }
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
    }

    private fun deleteButton(ref: ReadMenuButtonConfig.ButtonRef) {
        val target = snapshotRow()
        trackedAlert(R.string.delete) {
            setMessage(R.string.del_msg)
            yesButton {
                if (uiAlive && ref in target.expected) {
                    val row = target.expected.toMutableList()
                    row.remove(ref)
                    commitRow(target, row)
                }
            }
            noButton()
        }
    }

    private fun deleteCustomButton(button: ReadMenuCustomButton) {
        val expected = button.copy()
        val ref = customButtonRef(expected)
        trackedAlert(R.string.delete) {
            setMessage(expected.displayName())
            yesButton {
                runWork { token ->
                    commitLocal(token) {
                        val deleted = withContext(Dispatchers.IO) {
                            appDb.runInTransaction(Callable {
                                // Never delete a newly edited/replaced same-id row.
                                if (appDb.readMenuCustomButtonDao.get(expected.id) != expected) false
                                else { appDb.readMenuCustomButtonDao.delete(expected); true }
                            })
                        }
                        if (!deleted) {
                            if (uiAlive) toastOnUi(R.string.read_menu_guard_layout_changed)
                        } else {
                            // Deleting a definition explicitly removes its refs
                            // from both latest rows, not a stale captured layout.
                            val latest = ReadMenuButtonConfig.load(applicationContext)
                            fun remove(row: List<ReadMenuButtonConfig.ButtonRef>) =
                                row.filterNot { it.type == ref.type && it.id == ref.id }
                            val next = ReadMenuButtonConfig.ButtonLayout(remove(latest.firstRow), remove(latest.secondRow))
                            if (next != latest) ReadMenuButtonConfig.save(applicationContext, next)
                            notifyReadMenuChanged()
                            if (uiAlive) toastOnUi(R.string.delete_success)
                        }
                    }
                }
            }
            noButton()
        }
    }

    private fun showExistingCustomButtonActions(button: ReadMenuCustomButton) {
        val ref = customButtonRef(button)
        val alreadyAdded = (layout.firstRow + layout.secondRow).any {
            it.type == ref.type && it.id == ref.id
        }
        val actions = buildList<Pair<String, () -> Unit>> {
            if (!alreadyAdded) {
                add(getString(R.string.add) to { addButton(ref) })
            }
            add(getString(R.string.edit) to { openCustomButtonEdit(button.id) })
            add(getString(R.string.delete) to { deleteCustomButton(button) })
            add(getString(R.string.export) to { exportButton(button) })
        }
        trackedSelector(
            button.displayName(),
            actions.map { it.first }
        ) { _, index ->
            actions[index].second.invoke()
        }
    }

    private fun resetLayout() {
        val expected = layout
        trackedAlert(R.string.reset) {
            setMessage(R.string.del_msg)
            yesButton {
                if (uiAlive) saveLayout(ReadMenuButtonConfig.defaultLayout(), expected)
            }
            noButton()
        }
    }

    private data class DragSession(
        val holder: RecyclerView.ViewHolder,
        val target: ReadMenuRowTarget<ReadMenuButtonConfig.ButtonRef>
    )

    private fun attachDragHelper() {
        val generation = dragEpoch.beginHelper()
        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun isLongPressDragEnabled() = canInteract
            override fun isItemViewSwipeEnabled() = false
            override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                return if (dragEpoch.owns(generation) && (canInteract || drag != null)) {
                    super.getMovementFlags(recyclerView, viewHolder)
                } else 0
            }
            override fun onSelectedChanged(holder: RecyclerView.ViewHolder?, actionState: Int) {
                if (!dragEpoch.owns(generation)) return
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG &&
                    holder != null && drag == null && canInteract
                ) {
                    drag = DragSession(holder, snapshotRow())
                    refreshBack() // even before the first movement
                }
                super.onSelectedChanged(holder, actionState)
                // IDLE can precede clearView/recovery; keep the owner fenced.
            }
            override fun onMove(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
            ): Boolean {
                val session = drag ?: return false
                if (!dragEpoch.owns(generation) || session.holder !== viewHolder) return false
                return adapter.moveItem(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            }
            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                if (!dragEpoch.owns(generation)) return
                super.clearView(recyclerView, viewHolder)
                val session = drag ?: return
                if (dragEpoch.owns(generation) && session.holder === viewHolder) {
                    // Natural completion consumes this entire helper epoch;
                    // late recovery for the same holder cannot finish a later
                    // drag. Detach only after this callback stack returns.
                    dragEpoch.invalidate()
                    completeDrag(session)
                    if (uiAlive && resumed) binding.root.post(rebindHelperLater)
                }
            }
        }).also { it.attachToRecyclerView(binding.recyclerView) }
    }

    private fun completeDrag(session: DragSession) {
        if (drag !== session) return
        val proposed = adapter.items.toList()
        drag = null // exactly once, before notifications or adapter replacement
        val saved = proposed != session.target.expected && session.target.isReordering(proposed) &&
                commitRow(session.target, proposed)
        if (uiAlive) {
            if (!saved) load()
            refreshBack()
        }
    }

    private fun settleDrag(reconnect: Boolean) {
        val session = drag ?: return
        // Detach before explicit settlement, invalidate generated/late
        // callbacks, and install a fresh helper after the owner is consumed.
        detachDragHelper()
        ItemTouchHelper.Callback.getDefaultUIUtil().clearView(session.holder.itemView)
        completeDrag(session)
        // State-save can happen without a later onResume on the same instance.
        // Rebind after the current frame; a paused instance waits for resume.
        if (reconnect && uiAlive && resumed) binding.root.post(rebindHelperLater)
    }

    private fun detachDragHelper() {
        dragEpoch.invalidate()
        if (touchHelper == null) return
        // RecyclerView 1.4.0 forwards this request to ItemTouchHelper,
        // whose listener selects IDLE synchronously. Clear selection before
        // attachToRecyclerView(null): its destroyCallbacks does not do so,
        // and an old edge-scroll runnable may otherwise use a null RecyclerView.
        binding.recyclerView.requestDisallowInterceptTouchEvent(true)
        binding.recyclerView.requestDisallowInterceptTouchEvent(false)
        touchHelper?.attachToRecyclerView(null)
        touchHelper = null
    }

    private fun rebindDragHelper() {
        if (!uiAlive || !resumed || drag != null) return
        binding.root.removeCallbacks(rebindHelperLater)
        detachDragHelper()
        attachDragHelper()
        refreshBack()
    }

    private fun showIconOptions(ref: ReadMenuButtonConfig.ButtonRef) {
        val isNightButton = ref.type == ReadMenuButtonConfig.TYPE_BUILTIN &&
                ref.id == ReadMenuButtonConfig.Builtin.NIGHT_THEME
        if (isNightButton) {
            trackedSelector(
                getString(R.string.change_icon),
                listOf(
                    getString(R.string.read_menu_icon_set_day),
                    getString(R.string.read_menu_icon_set_night),
                    getString(R.string.read_menu_icon_clear_day),
                    getString(R.string.read_menu_icon_clear_night)
                )
            ) { _, index ->
                when (index) {
                    0 -> selectIcon(ref, nightIcon = false)
                    1 -> selectIcon(ref, nightIcon = true)
                    2 -> clearIcon(ref, nightIcon = false)
                    3 -> clearIcon(ref, nightIcon = true)
                }
            }
        } else {
            trackedSelector(
                getString(R.string.change_icon),
                listOf(getString(R.string.change_icon), getString(R.string.clear))
            ) { _, index ->
                if (index == 0) selectIcon(ref, nightIcon = false) else clearIcon(ref, nightIcon = false)
            }
        }
    }

    private fun selectIcon(ref: ReadMenuButtonConfig.ButtonRef, nightIcon: Boolean) {
        val target = snapshotRow()
        if (ref !in target.expected) return
        val request = ExternalRequest(ExternalKind.ICON, target, ref, nightIcon)
        beginExternal(request) {
            selectIconFile.launch {
                value = request.nonce
                mode = HandleFileContract.FILE
                title = getString(R.string.read_menu_icon_select_file)
                allowExtensions = arrayOf("png", "jpg", "jpeg", "webp", "bmp", "svg", "gif")
            }
        }
    }

    private fun clearIcon(ref: ReadMenuButtonConfig.ButtonRef, nightIcon: Boolean) {
        val target = snapshotRow()
        runWork { token -> commitIconRef(token, target, ref, ref.withIconPath(nightIcon, "")) }
    }

    /** Cross-instance confirmed local mutation; disk commit and latest-row CAS
     * occur on IO under the existing layout/restore writerLock. EventBus only
     * follows the persisted outcome. Other custom-definition writers/restore
     * can still refer to any old path, so this lane cannot prove exclusive
     * ownership and intentionally keeps all old and abandoned assets. */
    private suspend fun commitIconRef(
        token: Any,
        target: ReadMenuRowTarget<ReadMenuButtonConfig.ButtonRef>,
        oldRef: ReadMenuButtonConfig.ButtonRef,
        newRef: ReadMenuButtonConfig.ButtonRef,
    ) {
        commitLocal(token) {
            val result = withContext(Dispatchers.IO) {
                ReadMenuButtonConfig.commitIconReplacement(
                    applicationContext, target.row, target.expected, oldRef, newRef,
                )
            }
            when (result) {
                ReadMenuButtonConfig.IconCommit.COMMITTED -> {
                    notifyReadMenuChanged()
                    if (uiAlive) toastOnUi(R.string.success)
                }
                ReadMenuButtonConfig.IconCommit.UNCHANGED -> if (uiAlive) toastOnUi(R.string.success)
                ReadMenuButtonConfig.IconCommit.CONFLICT -> if (uiAlive) toastOnUi(R.string.read_menu_guard_layout_changed)
                ReadMenuButtonConfig.IconCommit.FAILED,
                ReadMenuButtonConfig.IconCommit.FAILED_ROLLBACK_UNCERTAIN ->
                    if (uiAlive) toastOnUi(R.string.read_menu_guard_operation_failed)
            }
        }
    }

    private fun buttonTitle(ref: ReadMenuButtonConfig.ButtonRef): String {
        ref.titleOverride.trim().takeIf { it.isNotBlank() }?.let { return it }
        if (ref.type == ReadMenuButtonConfig.TYPE_CUSTOM) {
            return ref.id.toLongOrNull()?.let { customButtons[it]?.displayName() } ?: ref.id
        }
        return when (ref.id) {
            ReadMenuButtonConfig.Builtin.SEARCH -> getString(R.string.search_content)
            ReadMenuButtonConfig.Builtin.AUTO_PAGE -> getString(R.string.auto_next_page)
            ReadMenuButtonConfig.Builtin.REPLACE_RULE -> getString(R.string.replace_rule_title)
            ReadMenuButtonConfig.Builtin.NIGHT_THEME -> getString(R.string.dark_theme)
            ReadMenuButtonConfig.Builtin.CATALOG -> getString(R.string.chapter_list)
            ReadMenuButtonConfig.Builtin.READ_ALOUD -> getString(R.string.read_aloud)
            ReadMenuButtonConfig.Builtin.READ_STYLE -> getString(R.string.interface_setting)
            ReadMenuButtonConfig.Builtin.SETTING -> getString(R.string.setting)
            ReadMenuButtonConfig.Builtin.READ_ASSISTANT -> getString(R.string.ai_assistant)
            ReadMenuButtonConfig.Builtin.AI_SUMMARY -> "AI总结"
            ReadMenuButtonConfig.Builtin.PARAGRAPH_RULES -> getString(R.string.paragraph_rule)
            ReadMenuButtonConfig.Builtin.BUBBLE -> "气泡"
            ReadMenuButtonConfig.Builtin.CHARACTERS -> "角色"
            else -> ref.id
        }
    }

    private fun buttonIconRes(ref: ReadMenuButtonConfig.ButtonRef): Int {
        if (ref.type == ReadMenuButtonConfig.TYPE_CUSTOM) return R.drawable.ic_custom
        return when (ref.id) {
            ReadMenuButtonConfig.Builtin.SEARCH -> R.drawable.ic_search
            ReadMenuButtonConfig.Builtin.AUTO_PAGE -> R.drawable.ic_auto_page
            ReadMenuButtonConfig.Builtin.REPLACE_RULE -> R.drawable.ic_find_replace
            ReadMenuButtonConfig.Builtin.NIGHT_THEME -> R.drawable.ic_brightness
            ReadMenuButtonConfig.Builtin.CATALOG -> R.drawable.ic_toc
            ReadMenuButtonConfig.Builtin.READ_ALOUD -> R.drawable.ic_read_aloud
            ReadMenuButtonConfig.Builtin.READ_STYLE -> R.drawable.ic_interface_setting
            ReadMenuButtonConfig.Builtin.SETTING -> R.drawable.ic_settings
            ReadMenuButtonConfig.Builtin.READ_ASSISTANT -> R.drawable.ic_bottom_ai_assistant
            ReadMenuButtonConfig.Builtin.AI_SUMMARY -> R.drawable.ic_bottom_ai
            ReadMenuButtonConfig.Builtin.PARAGRAPH_RULES -> R.drawable.ic_code
            ReadMenuButtonConfig.Builtin.BUBBLE -> R.drawable.ic_bubble_chart
            ReadMenuButtonConfig.Builtin.CHARACTERS -> R.drawable.ic_bottom_person
            else -> R.drawable.ic_custom
        }
    }

    private inner class ButtonAdapter : RecyclerView.Adapter<ButtonViewHolder>() {
        private var itemList: List<ReadMenuButtonConfig.ButtonRef> = emptyList()

        var items: List<ReadMenuButtonConfig.ButtonRef>
            get() = itemList
            set(value) {
                itemList = value
                notifyDataSetChanged()
            }

        fun moveItem(srcPosition: Int, targetPosition: Int): Boolean {
            if (srcPosition !in itemList.indices || targetPosition !in itemList.indices) return false
            if (srcPosition == targetPosition) return true
            val mutable = itemList.toMutableList()
            val item = mutable.removeAt(srcPosition)
            mutable.add(targetPosition, item)
            itemList = mutable
            notifyItemMoved(srcPosition, targetPosition)
            return true
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ButtonViewHolder {
            return ButtonViewHolder(
                ItemThemePackageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
        }

        override fun getItemCount(): Int = itemList.size

        override fun onBindViewHolder(holder: ButtonViewHolder, position: Int) {
            holder.bind(itemList[position])
        }

        override fun onViewRecycled(holder: ButtonViewHolder) {
            holder.recyclePreview()
            super.onViewRecycled(holder)
        }
    }

    private data class PreviewIcon(
        val ref: ReadMenuButtonConfig.ButtonRef,
        val fallbackRes: Int,
        val customPath: String?,
        val customRevision: Long,
        val generation: Long,
        val nightTheme: Boolean,
        val tint: Int,
    )

    private inner class ButtonViewHolder(
        private val itemBinding: ItemThemePackageBinding
    ) : RecyclerView.ViewHolder(itemBinding.root) {
        private var preview by mutableStateOf<PreviewIcon?>(null)
        private var previewGeneration = 0L

        init {
            // This shared XML is also used by unrelated theme-package cards.
            // Replace only this holder's preview, retaining its exact 74x102
            // CardView, clipping and content description. No native ImageView
            // decoder, tint or bitmap ownership remains in this reader editor.
            val oldView = itemBinding.ivPreview
            val parent = oldView.parent as ViewGroup
            val index = parent.indexOfChild(oldView)
            val params = oldView.layoutParams
            val description = oldView.contentDescription.toString()
            val compose = ComposeView(oldView.context).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
                setContent {
                    preview?.let { current ->
                        ReaderMenuIconContent(current.ref, current.fallbackRes, current.customPath,
                            current.customRevision, current.generation, current.nightTheme,
                            ComposeColor(current.tint), 74.dp, 102.dp, MenuIconScale.Crop,
                            Modifier.semantics { contentDescription = description }
                                .clickable(role = Role.Button) {
                                    if (canInteract && preview == current) showIconOptions(current.ref)
                                })
                    }
                }
            }
            parent.removeViewAt(index)
            parent.addView(compose, index, params)
        }

        fun recyclePreview() {
            // Cancel the old composition producer; a rebinding receives a new generation.
            preview = null
        }

        fun bind(ref: ReadMenuButtonConfig.ButtonRef) = itemBinding.run {
            root.background = UiCorner.opaqueRounded(
                themeCardColorOrDefault(),
                UiCorner.panelRadius(this@ReadMenuButtonManageActivity)
            )
            val custom = if (ref.type == ReadMenuButtonConfig.TYPE_CUSTOM) {
                ref.id.toLongOrNull()?.let { customButtons[it] }
            } else null
            preview = PreviewIcon(ref, buttonIconRes(ref), custom?.iconPath, custom?.updateTime ?: 0L,
                ++previewGeneration, AppConfig.isNightTheme, primaryTextColor)
            tvName.text = buttonTitle(ref)
            tvSource.text = if (ref.type == ReadMenuButtonConfig.TYPE_CUSTOM) {
                getString(R.string.read_menu_custom_button)
            } else {
                getString(R.string.read_menu_builtin_button)
            }
            tvInfo.text = getString(
                if (rowIndex == 0) R.string.read_menu_first_row else R.string.read_menu_second_row
            )
            tvName.applyUiSectionTitleStyle(this@ReadMenuButtonManageActivity)
            tvInfo.applyUiLabelStyle(this@ReadMenuButtonManageActivity)
            tvSource.setTextColor(secondaryTextColor)
            btnApply.text = getString(
                if (rowIndex == 0) R.string.read_menu_move_to_second
                else R.string.read_menu_move_to_first
            )
            btnEdit.visibility = if (ref.type == ReadMenuButtonConfig.TYPE_CUSTOM) {
                View.VISIBLE
            } else {
                View.GONE
            }
            btnEdit.text = getString(R.string.edit)
            btnMore.text = getString(R.string.delete)
            btnMore.contentDescription = getString(R.string.delete)
            listOf(btnApply, btnEdit, btnMore).forEach {
                it.background = UiCorner.actionSelector(
                    themeMutedColorOrDefault(),
                    themeCardColorOrDefault(),
                    UiCorner.actionRadius(this@ReadMenuButtonManageActivity)
                )
                it.typeface = this@ReadMenuButtonManageActivity.uiTypeface()
            }
            btnApply.setOnClickListener { if (canInteract) moveToOtherRow(ref) }
            btnEdit.setOnClickListener {
                if (canInteract) ref.id.toLongOrNull()?.let { openCustomButtonEdit(it) }
            }
            btnMore.setOnClickListener { if (canInteract) deleteButton(ref) }
        }
    }

    private data class AddCandidate(
        val title: String,
        val action: AddAction
    )

    private sealed interface AddAction {
        data class AddRef(val ref: ReadMenuButtonConfig.ButtonRef) : AddAction
        data class ExistingCustom(val button: ReadMenuCustomButton) : AddAction
        data object CreateCustom : AddAction
        data object ImportCustom : AddAction
    }

    private enum class ExternalKind(val echoedFile: Boolean) {
        EDIT(false), ICON(true), IMPORT(true), EXPORT(false)
    }

    private data class ExternalRequest(
        val kind: ExternalKind,
        val target: ReadMenuRowTarget<ReadMenuButtonConfig.ButtonRef>,
        val ref: ReadMenuButtonConfig.ButtonRef? = null,
        val nightIcon: Boolean = false,
        val nonce: String = UUID.randomUUID().toString(),
        val editId: Long = 0L
    )

    companion object {
        // Deliberately keep the historical protected Back until the exact
        // candidate + manifest opt-in passes Android gesture/device gates.
        private const val ENABLE_REVIEWED_NATIVE_BACK = false
        private const val MENU_RESET = 1
        private const val STATE_ABANDONED = "readMenu.external.abandoned"
        private const val STATE_ABANDONED_NONCES = "readMenu.external.abandoned.nonces"
        private const val STATE_ABANDONED_LOCKED = "readMenu.external.abandoned.locked"
        private const val STATE_EXTERNAL_NONCE = "readMenu.external.nonce"
        private const val STATE_EXTERNAL_EDIT_ID = "readMenu.external.editId"
        private const val STATE_ROW = "readMenu.row"
        private const val STATE_EXTERNAL = "readMenu.external.kind"
        private const val STATE_EXTERNAL_ROW = "readMenu.external.row"
        private const val STATE_EXTERNAL_REFS = "readMenu.external.refs"
        private const val STATE_EXTERNAL_REF = "readMenu.external.ref"
        private const val STATE_EXTERNAL_NIGHT = "readMenu.external.night"
        // One explicitly confirmed local mutation across replacement instances.
        // Main-thread admission only; independent restore/other writers do not use this.
        private val commitGate = ReadMenuCommitGate()
    }

}

private fun ReadMenuButtonConfig.ButtonRef.withIconPath(
    nightIcon: Boolean,
    path: String
): ReadMenuButtonConfig.ButtonRef {
    return if (nightIcon) copy(nightIconPath = path) else copy(iconPath = path)
}
