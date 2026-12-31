package io.legado.app.ui.config

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Bundle
import android.view.View
import androidx.core.content.edit
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.BuildConfig
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.AppCloudStorage
import io.legado.app.lib.cloud.CloudStorageType
import io.legado.app.lib.cloud.S3ContainerScope
import io.legado.app.lib.cloud.S3CapacityFullException
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.storage.Backup
import io.legado.app.help.storage.BackupConfigurationOwner
import io.legado.app.help.storage.BackupConfig
import io.legado.app.help.storage.BackupProtection
import io.legado.app.help.storage.BackupProtectionState
import io.legado.app.help.storage.BackupProtectionRequired
import io.legado.app.help.storage.BackupRevealRequestGate
import io.legado.app.help.storage.ImportOldData
import io.legado.app.help.storage.Restore
import io.legado.app.lib.permission.Permissions
import io.legado.app.lib.permission.PermissionsCompat
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.config.compose.ComposeSettingFragment
import io.legado.app.ui.config.compose.SettingActionSpec
import io.legado.app.ui.config.compose.SettingChoiceOption
import io.legado.app.ui.config.compose.SettingChoiceSpec
import io.legado.app.ui.config.compose.SettingPageSpec
import io.legado.app.ui.config.compose.SettingSectionSpec
import io.legado.app.ui.config.compose.SettingSwitchSpec
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.ui.widget.compose.showComposeActionListDialog
import io.legado.app.ui.widget.compose.showComposeMultiChoiceDialog
import io.legado.app.ui.widget.compose.showComposeTextFormDialog
import io.legado.app.ui.widget.compose.showComposeTextInputDialog
import io.legado.app.utils.FileDoc
import io.legado.app.utils.checkWrite
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.getPrefString
import io.legado.app.utils.isContentScheme
import io.legado.app.utils.launch
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.showHelp
import io.legado.app.utils.startActivity
import io.legado.app.utils.longToastOnUi
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.init.appCtx

class BackupConfigFragment : ComposeSettingFragment() {

    private companion object {
        const val KEY_WEB_DAV_ACCOUNT_MANAGE = "webDavAccountManage"
        const val KEY_S3_CONTAINER_MANAGE = "s3ContainerManage"
        const val KEY_LIBRARY_CONTAINER_MANAGE = "libraryContainerManage"
        const val KEY_WEB_DAV_BACKUP = "web_dav_backup"
        const val KEY_WEB_DAV_RESTORE = "web_dav_restore"
        const val KEY_IMPORT_OLD = "import_old"
    }

    private val viewModel by activityViewModels<ConfigViewModel>()
    private var backupJob:Job?=null
    private var restoreJob:Job?=null
    private var automaticCredentialReady:Boolean?=null
    private var credentialCheckEpoch=0L
    private val revealGate=BackupRevealRequestGate()
    private var revealJob:Job?=null
    private val revealLauncher=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        recallTrace(if(result.resultCode==android.app.Activity.RESULT_OK)RecallStage.OS_RESULT_OK else RecallStage.OS_RESULT_OTHER)
        val accepted=revealGate.acceptDeviceResult(result.resultCode)
        recallTrace(if(accepted)RecallStage.GRANT_ACCEPTED else RecallStage.GRANT_REJECTED)
        if(accepted)showAuthenticatedRevealIfResumed()
    }
    private class PendingBackup(val basic:Boolean)
    private var pendingBackup:PendingBackup?=null

    private val selectBackupPath = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            if (uri.isContentScheme()) {
                AppConfig.backupPath = uri.toString()
            } else {
                AppConfig.backupPath = uri.path
            }
        }
    }
    private val backupDir = registerForActivityResult(HandleFileContract()) { result ->
        val request=pendingBackup ?: return@registerForActivityResult
        pendingBackup=null
        if(view==null || !isAdded)return@registerForActivityResult
        result.uri?.let{uri->
            val path=if(uri.isContentScheme())uri.toString() else uri.path
            if(!path.isNullOrBlank()){
                AppConfig.backupPath=path
                chooseBackupDestination(path,request.basic)
            }
        }
    }
    private val restoreDoc = registerForActivityResult(HandleFileContract()) { result ->
        result.uri?.let { uri ->
            if(isAdded&&view!=null&&restoreJob?.isActive!=true)
                restoreJob=BackupRestoreFlow.launch(viewLifecycleOwner,childFragmentManager,requireContext()){
                    Restore.fetchLocal(appCtx,uri)
                }
        }
    }
    private val restoreOld = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            ImportOldData.importUri(appCtx, uri)
        }
    }

    override val titleRes: Int = R.string.backup_restore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        migrateCloudStoragePreferenceTypes()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? ConfigActivity)?.bindBackupHeaderOwner(this)
        refreshAutomaticCredentialStatus()
        if (!LocalConfig.backupHelpVersionIsLast) {
            showHelp("webDavHelp")
        }
    }

    internal fun dispatchBackupHeaderAction(id: Int) {
        // The host checks exact tag and fragment identity. Recheck the actual
        // view lifecycle here before permitting a callback from its header.
        if (!isAdded || view == null ||
            !viewLifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return
        when (id) {
            R.id.menu_help -> showHelp("webDavHelp")
            R.id.menu_log -> showDialogFragment<AppLogDialog>()
        }
    }

    override fun buildPageSpec(): SettingPageSpec {
        val type = CloudStorageType.from(getPrefString(PreferKey.cloudStorageType))
        val webDavVisible = type == CloudStorageType.WEBDAV
        val s3Visible = type == CloudStorageType.S3
        val syncBookProgress = booleanSetting(PreferKey.syncBookProgress, true)
        return SettingPageSpec(
            titleRes = titleRes,
            sections = listOf(
                SettingSectionSpec(
                    title = getString(R.string.web_dav_set),
                    items = listOf(
                        choice(
                            key = PreferKey.cloudStorageType,
                            title = getString(R.string.cloud_storage),
                            entriesRes = R.array.cloud_storage_types,
                            valuesRes = R.array.cloud_storage_type_values,
                            defaultValue = CloudStorageType.WEBDAV.name
                        ),
                        SettingActionSpec(
                            key = KEY_WEB_DAV_ACCOUNT_MANAGE,
                            title = getString(R.string.webdav_account_manage),
                            summary = webDavAccountSummary(),
                            visible = webDavVisible,
                            onClick = ::showWebDavAccountDialog
                        ),
                        SettingActionSpec(
                            key = PreferKey.webDavDir,
                            title = getString(R.string.sub_dir),
                            summary = AppConfig.webDavDir ?: "legado",
                            visible = webDavVisible,
                            onClick = {
                                showTextSettingDialog(
                                    key = PreferKey.webDavDir,
                                    title = getString(R.string.sub_dir),
                                    initialValue = AppConfig.webDavDir ?: "legado"
                                )
                            }
                        ),
                        SettingActionSpec(
                            key = PreferKey.webDavDeviceName,
                            title = getString(R.string.webdav_device_name),
                            summary = getPrefString(PreferKey.webDavDeviceName),
                            visible = webDavVisible,
                            onClick = {
                                showTextSettingDialog(
                                    key = PreferKey.webDavDeviceName,
                                    title = getString(R.string.webdav_device_name),
                                    initialValue = AppConfig.webDavDeviceName ?: ""
                                )
                            }
                        ),
                        SettingActionSpec(
                            key = KEY_S3_CONTAINER_MANAGE,
                            title = getString(R.string.s3_container_manage),
                            summary = getString(R.string.s3_container_manage_summary),
                            visible = s3Visible,
                            onClick = {
                                requireContext().startActivity<S3ContainerManageActivity>()
                            }
                        ),
                        SettingActionSpec(
                            key = KEY_LIBRARY_CONTAINER_MANAGE,
                            title = "书库容器",
                            summary = "管理用于同步阅读章节缓存的独立 S3 容器",
                            onClick = {
                                requireContext().startActivity<LibraryContainerManageActivity>()
                            }
                        ),
                        SettingSwitchSpec(
                            key = PreferKey.autoSwitchS3Container,
                            title = getString(R.string.s3_auto_switch_container),
                            summary = getString(R.string.s3_auto_switch_container_summary),
                            checked = booleanSetting(PreferKey.autoSwitchS3Container, true),
                            visible = s3Visible,
                            onCheckedChange = {
                                BackupConfigurationOwner.editSetting(PreferKey.autoSwitchS3Container){
                                    updateBooleanSetting(PreferKey.autoSwitchS3Container, it)
                                }
                            }
                        ),
                        SettingSwitchSpec(
                            key = PreferKey.syncThemePackages,
                            title = getString(R.string.sync_theme_packages),
                            summary = getString(R.string.sync_theme_packages_summary),
                            checked = booleanSetting(PreferKey.syncThemePackages, false),
                            onCheckedChange = { checked ->
                                if (checked && !hasCloudStorageAccount()) {
                                    toastOnUi(R.string.cloud_storage_config_required)
                                } else {
                                    updateBooleanSetting(PreferKey.syncThemePackages, checked)
                                }
                            }
                        ),
                        switch(
                            key = PreferKey.syncBookProgress,
                            title = getString(R.string.sync_book_progress_t),
                            summary = getString(R.string.sync_book_progress_s),
                            defaultValue = true
                        ),
                        SettingSwitchSpec(
                            key = PreferKey.syncBookProgressPlus,
                            title = getString(R.string.sync_book_progress_plus_t),
                            summary = getString(R.string.sync_book_progress_plus_s),
                            checked = booleanSetting(PreferKey.syncBookProgressPlus, false),
                            enabled = syncBookProgress,
                            onCheckedChange = {
                                BackupConfigurationOwner.editSetting(PreferKey.syncBookProgressPlus) {
                                    updateBooleanSetting(PreferKey.syncBookProgressPlus, it)
                                }
                            }
                        )
                    )
                ),
                SettingSectionSpec(
                    title = getString(R.string.backup_restore),
                    items = listOf(
                        SettingActionSpec(
                            key = PreferKey.backupPath,
                            title = getString(R.string.backup_path),
                            summary = AppConfig.backupPath ?: getString(R.string.select_backup_path),
                            onClick = { selectBackupPath.launch() }
                        ),
                        automaticBackupSwitch(),
                        automaticBackupType(),
                        SettingActionSpec(
                            key="protectedBackupMode",
                            title=getString(R.string.backup_auto_credential),
                            summary=getString(when(automaticCredentialReady){
                                true->R.string.backup_auto_credential_ready
                                false->R.string.backup_auto_credential_missing
                                null->R.string.backup_auto_credential_checking
                            }),
                            onClick=::showProtectionSettings
                        ),
                        SettingActionSpec(
                            key = KEY_WEB_DAV_BACKUP,
                            title = getString(R.string.backup_protection_full),
                            summary = getString(R.string.backup_protection_full_help),
                            onClick = { requestBackup(false) }
                        ),
                        SettingActionSpec(
                            key="basicBackup",
                            title=getString(R.string.backup_protection_basic),
                            summary=getString(R.string.backup_protection_basic_help),
                            onClick={requestBackup(true)}
                        ),
                        SettingActionSpec(
                            key = KEY_WEB_DAV_RESTORE,
                            title = getString(R.string.p9b_restore_cloud),
                            summary = getString(R.string.p9b_restore_cloud_summary),
                            onClick = { restore() },
                            onLongClick = { restoreFromLocal() }
                        ),
                        SettingActionSpec(
                            key = "restoreLocalBackup",
                            title = getString(R.string.p9b_restore_local),
                            summary = getString(R.string.p9b_restore_local_summary),
                            onClick = { restoreFromLocal() }
                        ),
                        SettingActionSpec(
                            key="pendingRestoreArchives",
                            title=getString(R.string.backup_pending_title),
                            summary=getString(R.string.backup_pending_registry_help),
                            onClick=::showPendingArchives
                        ),
                        SettingActionSpec(
                            key = PreferKey.restoreIgnore,
                            title = getString(R.string.restore_ignore),
                            summary = getString(R.string.restore_ignore_summary),
                            onClick = ::backupIgnore
                        ),
                        SettingActionSpec(
                            key = KEY_IMPORT_OLD,
                            title = getString(R.string.menu_import_old_version),
                            summary = getString(R.string.import_old_summary),
                            onClick = { restoreOld.launch() }
                        ),
                        switch(
                            key = PreferKey.onlyLatestBackup,
                            title = getString(R.string.only_latest_backup_t),
                            summary = getString(R.string.only_latest_backup_s),
                            defaultValue = true
                        ),
                        switch(
                            key = PreferKey.autoCheckNewBackup,
                            title = getString(R.string.auto_check_new_backup_t),
                            summary = getString(R.string.auto_check_new_backup_s),
                            defaultValue = true
                        )
                    )
                )
            )
        )
    }

    private fun migrateCloudStoragePreferenceTypes() {
        val preferences = appCtx.defaultSharedPreferences
        val booleanDefaults = mapOf(
            PreferKey.s3PathStyle to true,
            PreferKey.autoSwitchS3Container to true,
            PreferKey.s3FullWebDavFallbackNeverRemind to false
        )
        booleanDefaults.forEach { (key, defaultValue) ->
            BackupConfigurationOwner.withLock {
                val raw = preferences.all[key]
                if (raw != null && raw !is Boolean) {
                    val value = when (raw) {
                        is String -> raw.toBooleanStrictOrNull() ?: (raw == "1")
                        is Number -> raw.toInt() != 0
                        else -> defaultValue
                    }
                    BackupConfigurationOwner.editSetting(key){preferences.edit().putBoolean(key, value).apply()}
                }
            }
        }
    }

    override fun onSettingPreferenceChanged(key: String) {
        when (key) {
            PreferKey.backupPath,
            PreferKey.webDavDeviceName -> refreshSettings()

            PreferKey.cloudStorageType,
            PreferKey.webDavUrl,
            PreferKey.webDavAccount,
            PreferKey.webDavPassword,
            PreferKey.webDavDir -> view?.post {
                refreshSettings()
                viewModel.upCloudStorageConfig()
            }

            PreferKey.s3Containers,
            PreferKey.s3ContainerSelections,
            PreferKey.autoSwitchS3Container -> view?.post {
                refreshSettings()
                viewModel.upCloudStorageConfig()
            }
        }
    }

    private fun switch(
        key: String,
        title: String,
        summary: String,
        defaultValue: Boolean
    ): SettingSwitchSpec {
        return SettingSwitchSpec(
            key = key,
            title = title,
            summary = summary,
            checked = booleanSetting(key, defaultValue),
            onCheckedChange = { BackupConfigurationOwner.editSetting(key){updateBooleanSetting(key,it)} }
        )
    }

    private fun choice(
        key: String,
        title: String,
        entriesRes: Int,
        valuesRes: Int,
        defaultValue: String
    ): SettingChoiceSpec {
        val options = choiceOptions(entriesRes, valuesRes)
        return SettingChoiceSpec(
            key = key,
            title = title,
            summary = choiceLabel(options, stringSetting(key, defaultValue)),
            options = options,
            selectedValue = stringSetting(key, defaultValue),
            onSelected = { BackupConfigurationOwner.editSetting(key){updateStringSetting(key,it)} }
        )
    }

    private fun choiceOptions(
        entriesRes: Int,
        valuesRes: Int
    ): List<SettingChoiceOption> {
        val entries = resources.getStringArray(entriesRes)
        val values = resources.getStringArray(valuesRes)
        return values.mapIndexed { index, value ->
            SettingChoiceOption(
                value = value,
                label = entries.getOrElse(index) { value }
            )
        }
    }

    private fun choiceLabel(
        options: List<SettingChoiceOption>,
        selectedValue: String
    ): String {
        return options.firstOrNull { it.value == selectedValue }
            ?.label
            ?.toString()
            ?: selectedValue
    }

    private fun showTextSettingDialog(
        key: String,
        title: String,
        initialValue: String
    ) {
        showComposeTextInputDialog(
            title = title,
            hint = title,
            initialValue = initialValue,
            onPositive = {
                if(key==PreferKey.webDavDir)DefaultWebDavAuthority.setDirectory(it)
                else BackupConfigurationOwner.editSetting(key){appCtx.defaultSharedPreferences.edit { putString(key,it.trim()) }}
            }
        )
    }

    private fun hasCloudStorageAccount(): Boolean {
        return when (CloudStorageType.from(getPrefString(PreferKey.cloudStorageType))) {
            CloudStorageType.WEBDAV -> hasWebDavAccount()
            CloudStorageType.S3 -> hasS3Account()
        }
    }

    private fun hasWebDavAccount(): Boolean {
        return !getPrefString(PreferKey.webDavAccount).isNullOrBlank()
                && !getPrefString(PreferKey.webDavPassword).isNullOrBlank()
    }

    private fun hasS3Account(): Boolean {
        return AppCloudStorage.listContainers().any {
            it.enabled && it.endpoint.isNotBlank() && it.bucket.isNotBlank()
                    && it.accessKey.isNotBlank() && it.secretKey.isNotBlank()
        }
    }

    private fun webDavAccountSummary(): String {
        val url = getPrefString(PreferKey.webDavUrl).orEmpty()
        val account = getPrefString(PreferKey.webDavAccount).orEmpty()
        val password = getPrefString(PreferKey.webDavPassword).orEmpty()
        return when {
            url.isBlank() && account.isBlank() && password.isBlank() ->
                getString(R.string.webdav_account_manage_summary)
            account.isBlank() ->
                url.ifBlank { getString(R.string.webdav_account_manage_summary) }
            url.isBlank() ->
                account
            else ->
                "$url / $account"
        }
    }

    /**
     * 备份忽略设置
     */
    private fun backupIgnore() {
        val checkedIndices = BackupConfig.ignoreKeys.indices
            .filter { BackupConfig.ignoreConfig[BackupConfig.ignoreKeys[it]] ?: false }
            .toSet()
        showComposeMultiChoiceDialog(
            title = getString(R.string.restore_ignore),
            labels = BackupConfig.ignoreTitle.toList(),
            checkedIndices = checkedIndices,
            negativeText = getString(android.R.string.ok),
            onItemCheckedChange = { which, isChecked ->
                BackupConfig.ignoreKeys.getOrNull(which)?.let { key ->
                    BackupConfig.ignoreConfig[key] = isChecked
                    BackupConfig.saveIgnoreConfig()
                }
            }
        )
    }

    private fun showWebDavAccountDialog() {
        showComposeTextFormDialog(
            title = getString(R.string.webdav_account_manage),
            labels = listOf(
                getString(R.string.web_dav_url),
                getString(R.string.web_dav_account),
                getString(R.string.web_dav_pw)
            ),
            initialValues = listOf(
                getPrefString(PreferKey.webDavUrl).orEmpty(),
                getPrefString(PreferKey.webDavAccount).orEmpty(),
                getPrefString(PreferKey.webDavPassword).orEmpty()
            ),
            passwordFields = setOf(2),
            onPositive = { values ->
                DefaultWebDavAuthority.setAccount(values.getOrNull(0).orEmpty(),
                    values.getOrNull(1).orEmpty(),values.getOrNull(2).orEmpty())
                refreshSettings()
                viewModel.upCloudStorageConfig()
            }
        )
    }


    private fun requestBackup(basic:Boolean) {
        if(backupJob?.isActive==true||pendingBackup!=null){toastOnUi(R.string.backup_protection_busy);return}
        val request=PendingBackup(basic)
        pendingBackup=request
        val path=AppConfig.backupPath
        if(path.isNullOrBlank()){backupDir.launch();return}
        if(path.isContentScheme()){
            backupJob=viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val writable=withContext(IO){FileDoc.fromDir(path).checkWrite()}
                    if(pendingBackup!==request)return@launch
                    if(writable){
                        pendingBackup=null
                        chooseBackupDestination(path,basic)
                    }else backupDir.launch()
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){if(pendingBackup===request)pendingBackup=null;toastOnUi(R.string.backup_protection_failed_safe)}
            }
        }else PermissionsCompat.Builder().addPermissions(*Permissions.Group.STORAGE)
            .rationale(R.string.tip_perm_request_storage)
            .onGranted {
                if(pendingBackup===request&&isAdded&&view!=null){
                    pendingBackup=null;chooseBackupDestination(path,basic)
                }
            }
            .onDenied{if(pendingBackup===request)pendingBackup=null}
            .onError{if(pendingBackup===request)pendingBackup=null}
            .request()
    }

    private fun dialogHost()=BackupDialogHost(requireContext(),viewLifecycleOwner,childFragmentManager)

    private fun refreshAutomaticCredentialStatus(){
        recallTrace(RecallStage.CHECK_STARTED)
        val epoch=++credentialCheckEpoch
        automaticCredentialReady=null
        refreshSettings()
        viewLifecycleOwner.lifecycleScope.launch{
            val ready=withContext(IO){BackupProtectionState.fullCredentialReady(appCtx)}
            if(epoch==credentialCheckEpoch&&isAdded&&view!=null){
                automaticCredentialReady=ready
                recallTrace(if(ready)RecallStage.CHECK_READY else RecallStage.CHECK_MISSING)
                refreshSettings()
            }
        }
    }

    private fun automaticBackupSwitch():SettingSwitchSpec {
        val mode=BackupProtectionState.automaticMode(requireContext())
        val status=when(mode){
            BackupProtectionState.AutomaticMode.PAUSED->R.string.backup_protection_auto_pause
            BackupProtectionState.AutomaticMode.BASIC_ONLY->R.string.backup_protection_auto_basic
            BackupProtectionState.AutomaticMode.FULL->when(automaticCredentialReady){
                false->R.string.backup_auto_full_blocked
                null->R.string.backup_auto_credential_checking
                true->R.string.backup_protection_auto_full
            }
        }
        return SettingSwitchSpec(
            key="automaticBackupEnabled",
            title=getString(R.string.backup_auto_switch),
            checked=mode!=BackupProtectionState.AutomaticMode.PAUSED,
            summary=getString(status)+" · "+getString(R.string.backup_auto_schedule_help),
            onCheckedChange={enabled->
                changeProtection {
                    if(!enabled)withContext(IO){BackupProtectionState.pauseAutomatic(appCtx)}
                    else enableAutomatic(dialogHost(),BackupProtectionState.preferredAutomaticMode(appCtx))
                }
            }
        )
    }

    private fun automaticBackupType():SettingChoiceSpec {
        val selected=BackupProtectionState.preferredAutomaticMode(requireContext())
        return SettingChoiceSpec(
            key="automaticBackupType",
            title=getString(R.string.backup_auto_type),
            selectedValue=selected.name,
            options=listOf(
                SettingChoiceOption(value=BackupProtectionState.AutomaticMode.FULL.name,
                    label=getString(R.string.backup_auto_type_full),description=getString(R.string.backup_protection_full_help)),
                SettingChoiceOption(value=BackupProtectionState.AutomaticMode.BASIC_ONLY.name,
                    label=getString(R.string.backup_auto_type_basic),description=getString(R.string.backup_protection_basic_help))
            ),
            summary=getString(R.string.backup_auto_type_help),
            onSelected={raw->
                val requested=BackupProtectionState.AutomaticMode.entries.firstOrNull{
                    it!=BackupProtectionState.AutomaticMode.PAUSED&&it.name==raw}
                if(requested!=null && requested!=BackupProtectionState.preferredAutomaticMode(requireContext()))
                    changeProtection{
                        if(BackupProtectionState.automaticMode(appCtx)==BackupProtectionState.AutomaticMode.PAUSED)
                            withContext(IO){BackupProtectionState.selectPausedMode(appCtx,requested)}
                        else enableAutomatic(dialogHost(),requested)
                    }
            }
        )
    }

    private fun changeProtection(action:suspend ()->Unit){
        if(!isAdded||view==null)return
        if(backupJob?.isActive==true||restoreJob?.isActive==true||revealJob?.isActive==true||pendingBackup!=null){
            toastOnUi(R.string.backup_protection_busy)
            refreshSettings()
            return
        }
        backupJob=viewLifecycleOwner.lifecycleScope.launch{
            try{action()}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){toastOnUi(R.string.backup_protection_setup_failed)}
            finally{if(isAdded&&view!=null){refreshSettings();refreshAutomaticCredentialStatus()}}
        }
    }

    private suspend fun enableAutomatic(host:BackupDialogHost,mode:BackupProtectionState.AutomaticMode) {
        when(mode){
            BackupProtectionState.AutomaticMode.BASIC_ONLY->{
                if(host.confirm(R.string.backup_protection_auto_basic,R.string.backup_protection_auto_basic_help)==1)
                    withContext(IO){BackupProtectionState.chooseAutomaticBasic(appCtx,true)}
            }
            BackupProtectionState.AutomaticMode.FULL->{
                if(host.confirm(R.string.backup_protection_auto_full,R.string.backup_auto_full_enable_help)!=1)return
                try{
                    withContext(IO){BackupProtectionState.resumeAutomaticFull(appCtx,true)}
                }catch(_:BackupProtectionRequired){
                    configureNew(host,activateAutomatic=true)
                }
            }
            BackupProtectionState.AutomaticMode.PAUSED->Unit
        }
    }

    /** Password configuration and automatic-job opt-in are separate user actions. */
    private fun showProtectionSettings(){
        if(backupJob?.isActive==true||restoreJob?.isActive==true||revealJob?.isActive==true||pendingBackup!=null){
            toastOnUi(R.string.backup_protection_busy);return
        }
        recallTrace(RecallStage.MENU_OPEN)
        showComposeActionListDialog(title=getString(R.string.backup_auto_credential),
            labels=listOf(R.string.backup_protection_new,R.string.backup_protection_reuse,R.string.backup_reveal_title).map{getString(it)},
            descriptions=listOf(R.string.backup_auto_new_help,R.string.backup_auto_reuse_help,R.string.backup_reveal_menu_help).map{getString(it)},
            onSelected={index->
                if(index==2){recallTrace(RecallStage.MENU_RECALL_SELECTED);requestSavedReveal()}
                else changeProtection{
                    val host=dialogHost()
                    when(index){
                        0->configureNew(host,activateAutomatic=false)
                        1->configureReuse(host)
                        else->Unit
                    }
                }
            })
    }


    // Debug-only bounded enum, never include passwords, exceptions, intents or raw package names.
    private enum class RecallStage{
        CHECK_STARTED,CHECK_READY,CHECK_MISSING,MENU_OPEN,MENU_RECALL_SELECTED,
        REQUEST_ENTER,REQUEST_NOT_RESUMED,REQUEST_BUSY,REQUEST_CHECKING,REQUEST_MISSING,
        KEYGUARD_UNAVAILABLE,CHALLENGE_NULL,RESOLVER_NULL,EXPECTED_PACKAGE_NULL,
        RESOLVER_PACKAGE_MISMATCH,RESOLVER_NON_SYSTEM,RESOLVER_VERIFIED,RESOLVER_EXCEPTION,
        GATE_BUSY,LAUNCH_BEGIN,LAUNCH_RETURNED,LAUNCH_EXCEPTION,OS_RESULT_OK,OS_RESULT_OTHER,
        GRANT_ACCEPTED,GRANT_REJECTED,GRANT_NOT_RESUMED,GRANT_TAKEN,GRANT_BUSY,
        REVEAL_SHOWN,REVEAL_FAILED,RESUME,PAUSE,DESTROY_VIEW
    }
    private fun recallTrace(stage:RecallStage){
        if(BuildConfig.DEBUG)android.util.Log.i("LegadoBackupRecall",stage.name)
    }

    /** Only a genuine Android credential activity result can authorize reveal.
     * No device authentication, no reveal; a missing key cannot be regenerated here. */
    @Suppress("DEPRECATION")
    private fun requestSavedReveal(){
        recallTrace(RecallStage.REQUEST_ENTER)
        if(!isAdded||view==null||!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){
            recallTrace(RecallStage.REQUEST_NOT_RESUMED);return
        }
        if(backupJob?.isActive==true||restoreJob?.isActive==true||revealJob?.isActive==true||pendingBackup!=null){
            recallTrace(RecallStage.REQUEST_BUSY)
            toastOnUi(R.string.backup_protection_busy);return
        }
        if(automaticCredentialReady!=true){
            recallTrace(if(automaticCredentialReady==null)RecallStage.REQUEST_CHECKING else RecallStage.REQUEST_MISSING)
            toastOnUi(if(automaticCredentialReady==null)R.string.backup_auto_credential_checking else R.string.backup_auto_credential_missing)
            return
        }
        val context=requireContext()
        val challenge=try{
            val keyguard=context.getSystemService(KeyguardManager::class.java)
            if(keyguard==null||!keyguard.isDeviceSecure){
                recallTrace(RecallStage.KEYGUARD_UNAVAILABLE)
                toastOnUi(R.string.backup_reveal_auth_unavailable);return
            }
            val intent=keyguard.createConfirmDeviceCredentialIntent(
                getString(R.string.backup_reveal_title),getString(R.string.backup_reveal_auth_description))
            if(intent==null){
                recallTrace(RecallStage.CHALLENGE_NULL)
                toastOnUi(R.string.backup_reveal_auth_unavailable);return
            }
            // Pin the resolved system activity; refuse a third-party resolver.
            val resolved=intent.resolveActivityInfo(context.packageManager,PackageManager.MATCH_DEFAULT_ONLY)
            val systemFlags=ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            val expectedPackage=intent.component?.packageName?:intent.`package`
            if(resolved==null||expectedPackage==null||resolved.packageName!=expectedPackage||
                (resolved.applicationInfo.flags and systemFlags)==0){
                recallTrace(when{
                    resolved==null->RecallStage.RESOLVER_NULL
                    expectedPackage==null->RecallStage.EXPECTED_PACKAGE_NULL
                    resolved.packageName!=expectedPackage->RecallStage.RESOLVER_PACKAGE_MISMATCH
                    else->RecallStage.RESOLVER_NON_SYSTEM
                })
                toastOnUi(R.string.backup_reveal_auth_unavailable);return
            }
            recallTrace(RecallStage.RESOLVER_VERIFIED)
            intent.apply{component=ComponentName(resolved.packageName,resolved.name)}
        }catch(_:Exception){
            recallTrace(RecallStage.RESOLVER_EXCEPTION)
            toastOnUi(R.string.backup_reveal_auth_unavailable);return
        }
        if(!revealGate.begin()){
            recallTrace(RecallStage.GATE_BUSY)
            toastOnUi(R.string.backup_protection_busy);return
        }
        try{
            recallTrace(RecallStage.LAUNCH_BEGIN)
            revealLauncher.launch(challenge)
            recallTrace(RecallStage.LAUNCH_RETURNED)
        }
        catch(_:Exception){
            recallTrace(RecallStage.LAUNCH_EXCEPTION)
            revealGate.launchFailed()
            toastOnUi(R.string.backup_reveal_auth_unavailable)
        }
    }

    private fun showAuthenticatedRevealIfResumed(){
        if(!isAdded||view==null||!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){
            recallTrace(RecallStage.GRANT_NOT_RESUMED);return
        }
        val grant=revealGate.takeGrant() ?: return
        recallTrace(RecallStage.GRANT_TAKEN)
        if(backupJob?.isActive==true||restoreJob?.isActive==true||revealJob?.isActive==true||pendingBackup!=null){
            recallTrace(RecallStage.GRANT_BUSY)
            grant.revoke();toastOnUi(R.string.backup_protection_busy);return
        }
        revealJob=viewLifecycleOwner.lifecycleScope.launch{
            val held=java.util.concurrent.atomic.AtomicReference<CharArray?>()
            try{
                withContext(IO){held.set(BackupProtectionState.readForAuthenticatedReveal(appCtx,grant))}
                currentCoroutineContext().ensureActive()
                if(!isAdded||view==null||!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return@launch
                val words=held.getAndSet(null)?:return@launch
                val dialog=SavedBackupPassphraseDialog.create(words)
                try{dialog.showNow(childFragmentManager,"saved-backup-reveal");recallTrace(RecallStage.REVEAL_SHOWN)}
                catch(error:Exception){dialog.clearSecret();throw error}
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){recallTrace(RecallStage.REVEAL_FAILED);toastOnUi(R.string.backup_reveal_failed)}
            finally{grant.revoke();held.getAndSet(null)?.fill('\u0000')}
        }
    }

    override fun onResume(){
        super.onResume()
        recallTrace(RecallStage.RESUME)
        // ActivityResult can be delivered at ON_START, before Fragment ON_RESUME.
        view?.post{showAuthenticatedRevealIfResumed()}
    }

    override fun onPause(){
        recallTrace(RecallStage.PAUSE)
        revealGate.cancelAuthorized()
        revealJob?.cancel()
        (childFragmentManager.findFragmentByTag("saved-backup-reveal") as? SavedBackupPassphraseDialog)
            ?.dismissAllowingStateLoss()
        super.onPause()
    }

    private suspend fun confirmCredentialReplacement(host:BackupDialogHost):Boolean{
        if(!withContext(IO){BackupProtectionState.hasSavedCredential(appCtx)})return true
        return host.confirm(R.string.backup_reveal_replace_title,R.string.backup_reveal_replace_warning)==1
    }

    private suspend fun configureNew(host:BackupDialogHost,activateAutomatic:Boolean):Boolean{
        if(!confirmCredentialReplacement(host))return false
        val input=host.password(BackupPasswordDialog.Mode.NEW) ?: return false
        input.use {
            withContext(IO){BackupProtectionState.configureNewPassword(appCtx,it.password,
                checkNotNull(it.confirmation),activateAutomatic)}
        }
        return true
    }

    private suspend fun configureReuse(host:BackupDialogHost):Boolean{
        if(!confirmCredentialReplacement(host))return false
        if(host.confirm(R.string.backup_protection_reuse,R.string.backup_auto_reuse_help)!=1)return false
        withContext(IO){BackupProtectionState.configureReuseExistingPassword(appCtx,true,activateAutomatic=false)}
        return true
    }

    /** Never turn a missing/full password failure into a Basic choice. */
    private suspend fun fullProtection(host:BackupDialogHost):BackupProtection.Full?{
        var obtained:BackupProtection.Full?=null
        try{
            try{
                return withContext(IO){BackupProtectionState.configuredFull(appCtx).also{obtained=it}}
                    .also{obtained=null}
            }catch(_:BackupProtectionRequired){
                val choice=host.confirm(R.string.backup_protection_full,R.string.backup_protection_once_required,
                    positive=R.string.backup_protection_once,neutral=R.string.backup_protection_once_reuse)
                // Manual authority is separate from the automatic setting.
                return when(choice){
                    1->{
                        val input=host.password(BackupPasswordDialog.Mode.MANUAL) ?: return null
                        input.use{BackupProtection.Full.authorized(it.password)}
                    }
                    2->{
                        if(host.confirm(R.string.backup_protection_once_reuse,R.string.backup_protection_once_reuse_help)!=1)return null
                        val password=LocalConfig.password?.toCharArray() ?: throw BackupProtectionRequired()
                        try{BackupProtection.Full.authorized(password)}finally{password.fill('\u0000')}
                    }
                    else->null
                }
            }
        }finally{obtained?.close()}
    }

    private fun chooseBackupDestination(path:String,basic:Boolean){
        if(!isAdded||view==null)return
        backupJob=viewLifecycleOwner.lifecycleScope.launch{
            val host=dialogHost()
            try {
                val title=if(basic)R.string.backup_protection_basic else R.string.backup_protection_full
                val cloudAvailable=hasCloudStorageAccount()
                val choice=if(cloudAvailable)host.confirm(title,R.string.backup_protection_destination_help,
                    positive=R.string.backup_protection_cloud,neutral=R.string.backup_protection_local)
                else host.confirm(title,R.string.backup_protection_no_configuration,positive=R.string.backup_protection_local)
                if(choice!=1&&choice!=2)return@launch
                val uploadCloud=cloudAvailable&&choice==1
                // Purpose/destination selected before obtaining a one-use password.
                performBackup(host,path,basic,uploadCloud,false)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:BackupProtectionRequired){toastOnUi(R.string.backup_protection_setup_failed)}
            catch(_:Exception){toastOnUi(R.string.backup_protection_failed_safe)}
        }
    }

    private suspend fun performBackup(host:BackupDialogHost,path:String,basic:Boolean,uploadCloud:Boolean,fallback:Boolean){
        val protection=if(basic)BackupProtection.BasicExplicit else fullProtection(host) ?: return
        val localPublished=java.util.concurrent.atomic.AtomicReference<Backup.LocalOutcome?>()
        var capacityFailure=false
        try{
            val wait=WaitDialog(requireContext())
            try{
                val job=currentCoroutineContext()[Job]
                wait.setText(R.string.backup);wait.setOnCancelListener{job?.cancel()};wait.show()
                val local=Backup.backupLocked(appCtx,path,protection,uploadCloud,fallback,onLocalPublished=localPublished::set)
                if(local.retainedPrevious)appCtx.longToastOnUi(local.retainedMessage())
                else appCtx.toastOnUi(if(local.basicOnly)R.string.backup_protection_basic_success else R.string.backup_success)
            }catch(e:S3CapacityFullException){
                currentCoroutineContext().ensureActive()
                capacityFailure=uploadCloud&&!fallback&&AppCloudStorage.type==CloudStorageType.S3
                localPublished.get()?.let{appCtx.longToastOnUi(it.localMessage()+"；"+getString(R.string.backup_protection_failed_safe))}
                    ?: appCtx.toastOnUi(R.string.backup_protection_failed_safe)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                localPublished.get()?.let{appCtx.longToastOnUi(it.localMessage()+"；"+getString(R.string.backup_protection_failed_safe))}
                    ?: appCtx.toastOnUi(R.string.backup_protection_failed_safe)
            }finally{wait.dismiss()}
        }finally{protection.close()}
        // Only after a real capacity failure, and only an explicit same-purpose
        // retry. Never reinterpret full as Basic or change configured backend.
        if(capacityFailure&&hasWebDavAccount()&&
            !appCtx.defaultSharedPreferences.getBoolean(PreferKey.s3FullWebDavFallbackNeverRemind,false)){
            val choice=host.confirm(R.string.s3_full_webdav_fallback_title,R.string.backup_protection_fallback_help,
                positive=R.string.s3_full_webdav_fallback_upload,neutral=R.string.s3_full_webdav_fallback_never)
            if(choice==1)performBackup(host,path,basic,true,true)
            else if(choice==2)appCtx.defaultSharedPreferences.edit{
                putBoolean(PreferKey.s3FullWebDavFallbackNeverRemind,true)
            }
        }
    }

    fun restore() {
        if(restoreJob?.isActive==true){toastOnUi(R.string.backup_protection_busy);return}
        restoreJob=viewLifecycleOwner.lifecycleScope.launch {
            val host=dialogHost()
            try{
                if(!hasCloudStorageAccount()){
                    if(host.confirm(R.string.restore,R.string.backup_protection_no_configuration,
                            positive=R.string.p9b_restore_local)==1)restoreFromLocal()
                    return@launch
                }
                val wait=WaitDialog(requireContext())
                val listing=try{
                    val job=currentCoroutineContext()[Job]
                    wait.setText(R.string.loading);wait.setOnCancelListener{job?.cancel()};wait.show()
                    withContext(IO){AppCloudStorage.scanBackupEntries()}
                }finally{wait.dismiss()}
                // Known entries remain individually selectable for partial lists.
                // No default target is switched because another account exists.
                val selected=host.await<io.legado.app.lib.cloud.CloudBackupEntry>{complete->
                    BackupRestoreChooserDialog.create(listing,complete)
                } ?: return@launch
                restoreJob=BackupRestoreFlow.launch(viewLifecycleOwner,childFragmentManager,requireContext()){
                    AppCloudStorage.fetchRestore(selected)
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                if(host.confirm(R.string.restore,R.string.backup_protection_cloud_scan_failed,
                        positive=R.string.p9b_restore_local)==1)restoreFromLocal()
            }
        }
    }

    private fun showPendingArchives(){
        if(restoreJob?.isActive==true){toastOnUi(R.string.backup_protection_busy);return}
        restoreJob=viewLifecycleOwner.lifecycleScope.launch {
            val host=dialogHost()
            try{
                while(true){
                    val entries=withContext(IO){Restore.pendingArchives(appCtx)}
                    val choice=host.await<BackupPendingArchivesDialog.Choice>{complete->
                        BackupPendingArchivesDialog.create(entries,complete)
                    } ?: return@launch
                    when(choice){
                        is BackupPendingArchivesDialog.Choice.Open->{
                            if(choice.entry.state!=Restore.PendingArchiveState.READY)return@launch
                            val id=choice.entry.id
                            restoreJob=BackupRestoreFlow.launch(viewLifecycleOwner,childFragmentManager,requireContext(),
                                pending=true){Restore.fetchPending(appCtx,id)}
                            return@launch
                        }
                        is BackupPendingArchivesDialog.Choice.Discard->{
                            when(BackupRestoreFlow.confirmDiscardPending(host,choice.entry)){
                                BackupRestoreFlow.PendingDiscardResult.BUSY->toastOnUi(R.string.backup_protection_busy)
                                BackupRestoreFlow.PendingDiscardResult.REMOVED->toastOnUi(R.string.backup_pending_discarded)
                                BackupRestoreFlow.PendingDiscardResult.MISSING->toastOnUi(R.string.backup_pending_missing)
                                null->Unit
                            }
                        }
                    }
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){toastOnUi(R.string.backup_pending_registry_failed)}
        }
    }

    private fun restoreFromLocal() {
        restoreDoc.launch {
            title = getString(R.string.select_restore_file)
            mode = HandleFileContract.FILE
            allowExtensions = arrayOf("zip")
        }
    }

    override fun onDestroyView(){
        (activity as? ConfigActivity)?.unbindBackupHeaderOwner(this)
        recallTrace(RecallStage.DESTROY_VIEW)
        revealGate.invalidateView()
        revealJob?.cancel();revealJob=null
        pendingBackup=null
        backupJob?.cancel();backupJob=null
        restoreJob?.cancel();restoreJob=null
        super.onDestroyView()
    }

}
