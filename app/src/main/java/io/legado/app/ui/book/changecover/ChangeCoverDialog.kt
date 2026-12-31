package io.legado.app.ui.book.changecover

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle.State.STARTED
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogChangeCoverBinding
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.titleTextColor
import io.legado.app.ui.widget.compose.menuicon.MenuIcon
import io.legado.app.ui.widget.compose.menuicon.MenuIconColors
import io.legado.app.ui.widget.compose.menuicon.MenuIconView
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.utils.setLayout
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 换封面
 */
class ChangeCoverDialog() : BaseDialogFragment(R.layout.dialog_change_cover),
    CoverAdapter.CallBack {

    constructor(name: String, author: String) : this() {
        arguments = Bundle().apply {
            putString("name", name)
            putString("author", author)
        }
    }

    private val binding by viewBinding(DialogChangeCoverBinding::bind)
    private val callBack: CallBack? get() = activity as? CallBack
    private val viewModel: ChangeCoverViewModel by viewModels()
    private val adapter by lazy { CoverAdapter(requireContext(), this) }

    private var searchHeaderAction by mutableStateOf(CoverSearchHeaderAction.Initial)

    override fun onStart() {
        super.onStart()
        setLayout(1f, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        viewModel.initData(arguments)
        searchHeaderAction = CoverSearchHeaderAction.Initial
        initHeader()
        initView()
        initData()
    }

    private fun initHeader() {
        val owner = viewLifecycleOwner
        val foreground = Color(requireContext().titleTextColor)
        val background = Color(primaryColor)
        binding.composeHeader.apply {
            consumeWindowInsets = false
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setLegadoContent {
                // Full-screen dialog: the existing window owns Back/cancel and
                // insets. There was only one inline toolbar action, not an overflow.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(5.dp)
                        .background(background)
                        .heightIn(min = 56.dp)
                        .padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.change_cover_source),
                        modifier = Modifier.weight(1f),
                        color = foreground,
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val (labelRes, iconRes) = when (searchHeaderAction) {
                        CoverSearchHeaderAction.Initial -> R.string.stop to R.drawable.ic_refresh_white_24dp
                        CoverSearchHeaderAction.Stop -> R.string.stop to R.drawable.ic_stop_black_24dp
                        CoverSearchHeaderAction.Refresh -> R.string.refresh to R.drawable.ic_refresh_black_24dp
                        CoverSearchHeaderAction.Resume -> R.string.resume to R.drawable.ic_play_outline_24dp
                    }
                    val label = stringResource(labelRes)
                    IconButton(
                        modifier = Modifier.size(48.dp).semantics {
                            contentDescription = label
                        },
                        onClick = {
                            if (owner.lifecycle.currentState.isAtLeast(STARTED)) {
                                viewModel.startOrStopSearch()
                            }
                        },
                    ) {
                        MenuIconView(
                            icon = MenuIcon.Painted(painterResource(iconRes)),
                            colors = MenuIconColors(foreground, foreground),
                        )
                    }
                }
            }
        }
    }

    private fun initView() {
        binding.recyclerView.layoutManager = GridLayoutManager(requireContext(), 3)
        binding.recyclerView.adapter = adapter
    }

    private fun initData() {
        lifecycleScope.launch {
            lifecycle.currentStateFlow.first { it.isAtLeast(STARTED) }
            viewModel.dataFlow.conflate().collect {
                adapter.setItems(it)
                delay(1000)
            }
        }
    }

    override fun observeLiveBus() {
        super.observeLiveBus()
        viewModel.searchStateData.observe(viewLifecycleOwner) {
            binding.refreshProgressBar.isAutoLoading = it == 1
            searchHeaderAction = coverSearchHeaderAction(it, searchHeaderAction)
        }
    }

    override fun changeTo(coverUrl: String) {
        callBack?.coverChangeTo(coverUrl)
        dismissAllowingStateLoss()
    }

    interface CallBack {
        fun coverChangeTo(coverUrl: String)
    }
}