package io.legado.app.ui.book.read.config

import android.annotation.SuppressLint
import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.widget.SeekBar
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.EventBus
import io.legado.app.databinding.DialogReadAloudBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.GlobalSpeechRateScale
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.lib.theme.applyUiBodyTypefaceDeep
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.widget.compose.showComposeChoiceListDialog
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.*
import io.legado.app.utils.viewbindingdelegate.viewBinding


class ReadAloudDialog : BaseDialogFragment(R.layout.dialog_read_aloud), VoiceSpeedCorrectionDialogFragment.CallBack {
    private val callBack: CallBack? get() = activity as? CallBack
    private val binding by viewBinding(DialogReadAloudBinding::bind)

    override fun onStart() {
        super.onStart()
        dialog?.window?.applyReaderBottomSheetWindow()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as ReadBookActivity).bottomDialog--
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val bottomDialog = (activity as ReadBookActivity).bottomDialog++
        if (bottomDialog > 0) {
            dismiss()
            return
        }
        binding.root.applyUiBodyTypefaceDeep(requireContext().uiTypeface())
        val palette = ReaderSheetStyle.resolve(requireContext())
        val textColor = palette.textColor
        binding.run {
            rootView.background = ReaderSheetStyle.topSheetDrawable(palette)
            panelTransport.background = null
            panelTimer.background = null
            panelTts.background = null
            panelActions.background = null
            tvPre.setTextColor(textColor)
            tvNext.setTextColor(textColor)
            ivPlayPrev.setColorFilter(textColor)
            ivPlayPause.setColorFilter(textColor)
            ivPlayNext.setColorFilter(textColor)
            ivStop.setColorFilter(textColor)
            ivTimer.setColorFilter(textColor)
            tvTimer.setTextColor(textColor)
            ivTtsSpeechReduce.setColorFilter(textColor)
            tvTtsSpeed.setTextColor(palette.secondaryTextColor)
            tvTtsSpeedValue.setTextColor(textColor)
            tvVoiceSpeedCorrection.setTextColor(palette.accentColor)
            ivTtsSpeechAdd.setColorFilter(textColor)
            ivCatalog.setColorFilter(textColor)
            tvCatalog.setTextColor(textColor)
            ivMainMenu.setColorFilter(textColor)
            tvMainMenu.setTextColor(textColor)
            ivToBackstage.setColorFilter(textColor)
            tvToBackstage.setTextColor(textColor)
            ivSetting.setColorFilter(textColor)
            tvSetting.setTextColor(textColor)
            cbTtsFollowSys.setTextColor(textColor)
        }
        initData()
        initEvent()
    }

    private fun initData() = binding.run {
        upPlayState()
        upTimerText(BaseReadAloudService.timeMinute)
        cbTtsFollowSys.isChecked = requireContext().getPrefBoolean("ttsFollowSys", true)
        upTtsSpeechRateEnabled(!cbTtsFollowSys.isChecked)
        upVoiceSpeedCorrectionChip()
        upSeekTimer()
    }

    private fun initEvent() = binding.run {
        llMainMenu.setOnClickListener {
            callBack?.showMenuBar()
            dismissAllowingStateLoss()
        }
        llSetting.setOnClickListener {
            AudioResourceManagementActivity.start(requireContext(), AudioResourceManagementActivity.Section.HOME)
        }
        tvPre.setOnClickListener {
            ReadBook.moveToPrevChapter(
                upContent = true,
                toLast = false,
                fromReadAloud = BaseReadAloudService.isRun
            )
        }
        tvNext.setOnClickListener {
            ReadBook.moveToNextChapter(true, fromReadAloud = BaseReadAloudService.isRun)
        }
        ivStop.setOnClickListener {
            ReadAloud.stop(requireContext())
            dismissAllowingStateLoss()
        }
        ivPlayPause.setOnClickListener { callBack?.onClickReadAloud() }
        ivPlayPrev.setOnClickListener { ReadAloud.prevParagraph(requireContext()) }
        ivPlayNext.setOnClickListener { ReadAloud.nextParagraph(requireContext()) }
        llCatalog.setOnClickListener { callBack?.openChapterList() }
        llToBackstage.setOnClickListener { callBack?.finish() }
        cbTtsFollowSys.setOnCheckedChangeListener { _, isChecked ->
            val changed = AppConfig.ttsFlowSys != isChecked
            if (changed) AppConfig.ttsFlowSys = isChecked
            upTtsSpeechRateEnabled(!isChecked)
            upVoiceSpeedCorrectionChip()
            // A child popup may reflect an already-applied state in this checkbox: no second service command.
            if (changed) upTtsSpeechRate()
        }
        tvVoiceSpeedCorrection.setOnClickListener {
            val route = ReadAloud.speechRoute
            val engineName = when (route.engineType) {
                SpeechRoute.ENGINE_HTTP -> route.engineValue.toLongOrNull()
                    ?.let { io.legado.app.data.appDb.httpTTSDao.getName(it) } ?: "HTTP TTS"
                SpeechRoute.ENGINE_PLUGIN -> io.legado.app.help.readaloud.plugin.TtsPluginManager
                    .findProvider(route.engineValue, includeDisabled = true)?.descriptor?.displayName
                    ?: route.engineValue.ifBlank { "插件引擎" }
                else -> route.speakerName.ifBlank { "系统默认" }
            }
            VoiceSpeedCorrectionDialogFragment.newInstance(
                VoiceSpeedTarget(
                    route = route,
                    engineName = engineName,
                    speakerName = route.speakerName,
                    isDirectSystemTts = route.engineType != SpeechRoute.ENGINE_HTTP &&
                        route.engineType != SpeechRoute.ENGINE_PLUGIN
                )
            ).show(childFragmentManager, "voiceSpeedCorrection")
        }
        ivTtsSpeechReduce.setOnClickListener { commitGlobalRate(GlobalSpeechRateScale.step(AppConfig.ttsSpeechRatePercent,-1)) }
        ivTtsSpeechAdd.setOnClickListener { commitGlobalRate(GlobalSpeechRateScale.step(AppConfig.ttsSpeechRatePercent,1)) }
        tvTtsSpeedValue.contentDescription = "当前语速；点击选择高级档位"
        tvTtsSpeedValue.setOnClickListener {
            if(!AppConfig.ttsFlowSys) {
                val choices=(GlobalSpeechRateScale.advancedLow+GlobalSpeechRateScale.advancedHigh)
                    .filter { GlobalSpeechRateScale.advancedAllowed(ReadAloud.speechRoute,it) }
                if(choices.isNotEmpty()) showComposeChoiceListDialog("高级语速档位",choices.map { GlobalSpeechRateScale.format(it) },
                    selectedIndex=choices.indexOf(AppConfig.ttsSpeechRatePercent)) { index ->
                    commitGlobalRate(choices[index])
                }
            }
        }
        ivTimer.setOnClickListener {
            AppConfig.ttsTimer = seekTimer.progress
            toastOnUi("保存设定时间成功！")
        }
        tvTimer.setOnClickListener {
            val times = intArrayOf(0, 5, 10, 15, 30, 60, 90, 180)
            val timeKeys = times.map { minute ->
                if (minute == 0) getString(R.string.timer_turn_off) else getString(R.string.timer_m, minute)
            }
            showComposeChoiceListDialog(getString(R.string.set_timer), timeKeys) { index ->
                times.getOrNull(index)?.let { time ->
                    ReadAloud.setTimer(requireContext(), time)
                }
            }
        }
        //设置保存的默认值
        seekTtsSpeechRate.max = GlobalSpeechRateScale.main.lastIndex
        seekTtsSpeechRate.progress = GlobalSpeechRateScale.nearestMainIndex(AppConfig.ttsSpeechRatePercent)
        seekTtsSpeechRate.setOnSeekBarChangeListener(object : SeekBarChangeListener {
            private var edited = false
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                super.onProgressChanged(seekBar, progress, fromUser)
                if(fromUser) {edited=true;upTtsSpeechRateText(GlobalSpeechRateScale.main[progress])}
            }
            override fun onStopTrackingTouch(seekBar: SeekBar) {
                if(edited) { edited=false;commitGlobalRate(GlobalSpeechRateScale.main[seekBar.progress]) }
            }
        })
        seekTimer.setOnSeekBarChangeListener(object : SeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                upTimerText(progress)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                ReadAloud.setTimer(requireContext(), seekTimer.progress)
            }
        })
    }

    override fun onVoiceSpeedCorrectionChanged() {
        if (!isAdded || view == null) return
        binding.cbTtsFollowSys.isChecked = AppConfig.ttsFlowSys
        upTtsSpeechRateEnabled(!AppConfig.ttsFlowSys)
        upVoiceSpeedCorrectionChip()
    }

    private fun upTtsSpeechRateEnabled(enabled: Boolean) {
        binding.run {
            upTtsSpeechRateText(AppConfig.ttsSpeechRatePercent)
            tvTtsSpeedValue.visible(enabled)
            seekTtsSpeechRate.isEnabled = enabled
            ivTtsSpeechReduce.isEnabled = enabled
            ivTtsSpeechAdd.isEnabled = enabled
        }
    }

    private fun upPlayState() {
        if (!BaseReadAloudService.pause) {
            binding.ivPlayPause.setImageResource(R.drawable.ic_pause_24dp)
            binding.ivPlayPause.contentDescription = getString(R.string.pause)
        } else {
            binding.ivPlayPause.setImageResource(R.drawable.ic_play_24dp)
            binding.ivPlayPause.contentDescription = getString(R.string.audio_play)
        }
        binding.ivPlayPause.setColorFilter(ReaderSheetStyle.resolve(requireContext()).textColor)
    }

    private fun upSeekTimer() {
        binding.seekTimer.post {
            if (BaseReadAloudService.isRun) {
                binding.seekTimer.progress = BaseReadAloudService.timeMinute.coerceAtLeast(0)
            } else {
                binding.seekTimer.progress = AppConfig.ttsTimer
            }
        }
    }

    private fun upTimerText(timeMinute: Int) {
        binding.tvTimer.text = if (timeMinute <= 0) getString(R.string.timer_off_state)
            else getString(R.string.timer_m, timeMinute)
    }

    @SuppressLint("SetTextI18n")
    private fun upTtsSpeechRateText(value: Int) {
        binding.tvTtsSpeedValue.text = GlobalSpeechRateScale.format(value)
    }

    private fun commitGlobalRate(percent: Int) {
        if(percent==AppConfig.ttsSpeechRatePercent) return
        AppConfig.ttsSpeechRatePercent = percent
        binding.seekTtsSpeechRate.progress = GlobalSpeechRateScale.nearestMainIndex(percent)
        upTtsSpeechRateText(percent)
        upTtsSpeechRate()
    }

    private fun upTtsSpeechRate() {
        ReadAloud.upTtsSpeechRate(requireContext())
    }

    @SuppressLint("SetTextI18n")
    private fun upVoiceSpeedCorrectionChip() {
        val route = ReadAloud.speechRoute
        val isDirectSys = route.engineType != SpeechRoute.ENGINE_HTTP && route.engineType != SpeechRoute.ENGINE_PLUGIN
        val label = if (isDirectSys && AppConfig.ttsFlowSys) {
            "当前引擎 · 跟随系统"
        } else {
            val res = SpeechSpeedManager.resolve(route)
            val prefix = if (route.toneID.isNotBlank()) "当前音色" else "当前引擎"
            "$prefix · ${SpeechSpeedManager.formatMultiplier(res.effectiveMultiplier)}"
        }
        binding.tvVoiceSpeedCorrection.text = label
    }

    override fun observeLiveBus() {
        observeEvent<Int>(EventBus.ALOUD_STATE) { upPlayState() }
        observeEvent<Int>(EventBus.READ_ALOUD_DS) { binding.seekTimer.progress = it }
        observeEvent<android.os.Bundle>(EventBus.READ_ALOUD_CONFIG_CHANGED) {
            upVoiceSpeedCorrectionChip()
        }
    }

    interface CallBack {
        fun showMenuBar()
        fun openChapterList()
        fun onClickReadAloud()
        fun finish()
    }
}
