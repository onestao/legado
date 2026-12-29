package io.legado.app.ui.rss.article

import android.content.Context
import android.content.DialogInterface
import androidx.appcompat.app.AlertDialog
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.LinearLayoutManager
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.entities.RssReadRecord
import io.legado.app.databinding.DialogRecyclerViewBinding
import io.legado.app.databinding.ItemRssReadRecordBinding
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.rss.read.ReadRss
import io.legado.app.utils.setLayout
import io.legado.app.utils.viewbindingdelegate.viewBinding

class ReadRecordDialog() : BaseDialogFragment(R.layout.dialog_recycler_view),
    Toolbar.OnMenuItemClickListener {

    constructor(origin: String?) : this() {
        arguments = Bundle().apply {
            putString("record_scope", if (origin == null) "global" else "origin")
            putString("record_origin", origin)
        }
    }

    private var hostOwner: RssOwnerLease? = null
    private var dialogOwner: RssOwnerLease? = null
    private var confirmOwner: RssOwnerLease? = null
    private var confirmation: AlertDialog? = null
    private var started = false
    private var scope: RssRecordScope? = null

    internal fun bindHost(owner: RssOwnerLease) {
        arguments?.putBoolean("record_host_owned", true)
        hostOwner = owner
    }

    private fun valid(owner: RssOwnerLease?) =
        owner != null && owner === dialogOwner && owner.valid()
    private fun interactive(owner: RssOwnerLease?) = started && valid(owner)

    private fun dismissConfirmation() {
        confirmOwner?.revoke()
        confirmOwner = null
        val old = confirmation
        confirmation = null
        old?.dismiss()
    }

    private val viewModel by viewModels<RssSortViewModel>()
    private val binding by viewBinding(DialogRecyclerViewBinding::bind)
    private lateinit var adapter: ReadRecordAdapter

    override fun onStart() {
        super.onStart()
        started = true
        if (!valid(dialogOwner)) { dismissAllowingStateLoss(); return }
        setLayout(0.9f, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val args = arguments
        val rawMode = args?.get("record_scope")
        val rawOrigin = args?.get("record_origin")
        val rawHost = args?.get("record_host_owned")
        scope = if (args?.containsKey("record_origin") == true && rawMode is String && (rawOrigin == null || rawOrigin is String) &&
            (rawHost == null || rawHost is Boolean)) {
            RssRecordScope.decode(rawMode, rawOrigin as? String)
        } else null
        val exactScope = scope ?: run { dismissAllowingStateLoss(); return }
        val host = if (args?.getBoolean("record_host_owned") == true) hostOwner else RssOwnerLease()
        if (host == null || !host.valid()) { dismissAllowingStateLoss(); return }
        val owner = host.child()
        dialogOwner = owner
        adapter = ReadRecordAdapter(requireContext())
        binding.run {
            toolBar.setBackgroundColor(primaryColor)
            toolBar.setTitle(R.string.read_record)
            toolBar.inflateMenu(R.menu.rss_read_record)
            toolBar.setOnMenuItemClickListener(this@ReadRecordDialog)
            recyclerView.layoutManager = LinearLayoutManager(requireContext())
            recyclerView.adapter = adapter
        }
        if (!valid(owner)) return
        adapter.setItems(viewModel.getRecords(exactScope.origin()).filter { exactScope.permits(it.origin) })
        adapter.setOnRecordClickListener(object : OnRecordClickListener {
            override fun onRecordClick(record: RssReadRecord?) {
                if (!interactive(owner)) return
                record?.takeIf { exactScope.permits(it.origin) }?.let {
                    (activity as? AppCompatActivity)?.let { hostActivity -> ReadRss.readRss(hostActivity, it) }
                    dismiss()
                }
            }
        })
    }

    override fun onMenuItemClick(item: MenuItem?): Boolean {
        when (item?.itemId) {
            R.id.menu_clear -> {
                val owner = dialogOwner
                val exactScope = scope ?: return true
                if (!interactive(owner)) return true
                dismissConfirmation()
                val token = owner?.child() ?: return true
                confirmOwner = token
                val countRead = viewModel.countRecords(exactScope.origin())
                if (!interactive(owner) || !token.valid()) return true
                val shown = alert(R.string.draw) {
                    setMessage(getString(R.string.sure_del) + "\n" + countRead + " " + getString(R.string.read_record))
                    noButton()
                    yesButton {
                        // Admission is one-use and tied to the exact dialog/view/route.
                        if (interactive(owner) && confirmOwner === token && token.consume()) {
                            viewModel.deleteAllRecord(exactScope.origin())
                            if (interactive(owner)) adapter.clearItems()
                        }
                    }
                }
                confirmation = shown
                shown.setOnDismissListener {
                    token.revoke()
                    if (confirmOwner === token) {
                        confirmOwner = null
                        confirmation = null
                    }
                }
            }
        }
        return true
    }

    internal fun invalidateHost() {
        hostOwner?.revoke()
        dialogOwner?.revoke()
        dismissConfirmation()
    }

    override fun onStop() {
        started = false
        dismissConfirmation()
        super.onStop()
    }

    override fun onDestroyView() {
        dialogOwner?.revoke()
        dialogOwner = null
        dismissConfirmation()
        super.onDestroyView()
    }

    override fun onDismiss(dialog: DialogInterface) {
        dialogOwner?.revoke()
        dismissConfirmation()
        super.onDismiss(dialog)
    }

    inner class ReadRecordAdapter(context: Context) :
        RecyclerAdapter<RssReadRecord, ItemRssReadRecordBinding>(context) {

        private var recordClickListener: OnRecordClickListener? = null
        fun setOnRecordClickListener(listener: OnRecordClickListener) {
            this.recordClickListener = listener
        }

        override fun getViewBinding(parent: ViewGroup): ItemRssReadRecordBinding {
            return ItemRssReadRecordBinding.inflate(inflater, parent, false)
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemRssReadRecordBinding,
            item: RssReadRecord,
            payloads: MutableList<Any>
        ) {
            binding.textTitle.text = item.title
            binding.textRecord.text = item.record
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemRssReadRecordBinding) {
            binding.textTitle.setOnClickListener {
                recordClickListener?.onRecordClick(getItem(holder.bindingAdapterPosition))
            }
        }

    }

    interface OnRecordClickListener {
        fun onRecordClick(record: RssReadRecord?)
    }

}