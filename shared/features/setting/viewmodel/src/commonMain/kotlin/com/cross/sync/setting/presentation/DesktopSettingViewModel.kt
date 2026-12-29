package com.cross.sync.setting.presentation

import androidx.lifecycle.viewModelScope
import com.cross.sync.clipboard.domain.entity.Category
import com.cross.sync.clipboard.domain.usecase.AddCategoryUseCase
import com.cross.sync.clipboard.domain.usecase.DeleteCategoryUseCase
import com.cross.sync.clipboard.domain.usecase.GetApplicationsUseCase
import com.cross.sync.clipboard.domain.usecase.ObserveCategoryUseCase
import com.cross.sync.clipboard.domain.usecase.RenameCategoryUseCase
import com.cross.sync.setting.domain.ApplicationNotificationRule
import com.cross.sync.setting.domain.DesktopAutoStartManager
import com.cross.sync.setting.domain.SettingPreferencesStore
import com.cross.sync.syncing.domain.entity.PairingState
import com.cross.sync.syncing.domain.usecases.AddDeviceUseCase
import com.cross.sync.syncing.domain.usecases.DeleteDeviceUseCase
import com.cross.sync.syncing.domain.usecases.ObserveDevicesUseCase
import com.cross.sync.theme.AppThemeMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DesktopSettingViewModel(
    private val observeCategoryUseCase: ObserveCategoryUseCase,
    private val addCategoryUseCase: AddCategoryUseCase,
    private val renameCategoryUseCase: RenameCategoryUseCase,
    private val deleteCategoryUseCase: DeleteCategoryUseCase,
    private val addDeviceUseCase: AddDeviceUseCase,
    private val deleteDeviceUseCase: DeleteDeviceUseCase,
    private val observeDevicesUseCase: ObserveDevicesUseCase,
    private val getApplicationsUseCase: GetApplicationsUseCase,
    private val settingPreferencesStore: SettingPreferencesStore,
    private val desktopAutoStartManager: DesktopAutoStartManager
) : SettingViewModel() {
    init {
        val generalSettings = settingPreferencesStore.getGeneralSettings()
        val launchAtSystemStartup = resolveLaunchAtSystemStartup(generalSettings.launchAtSystemStartup)

        _state.update {
            it.copy(
                clipboardImagesEnabled = generalSettings.clipboardImagesEnabled,
                automaticSyncPaused = generalSettings.automaticSyncPaused,
                notificationRules = settingPreferencesStore.getNotificationRuleIds().associateWith(settingPreferencesStore::getNotificationRule),
                launchAtSystemStartup = launchAtSystemStartup,
                localization = generalSettings.localization,
                themeMode = AppThemeMode.fromStoredValue(generalSettings.themeMode),
                clipboardAutoClearTimeoutDays = generalSettings.clipboardAutoClearTimeoutDays,
                quickAccessHistorySize = generalSettings.quickAccessHistorySize,
                notificationHistoryRetentionDays = generalSettings.notificationHistoryRetentionDays,
                desktopNotificationDelivery = generalSettings.desktopNotificationDelivery,
                excludedApplicationIds = settingPreferencesStore.getExcludedApplicationIds().sorted()
            )
        }

        viewModelScope.launch {
            settingPreferencesStore.observeGeneralSettings().collect { preferences ->
                _state.update { it.copy(
                    clipboardImagesEnabled = preferences.clipboardImagesEnabled,
                    automaticSyncPaused = preferences.automaticSyncPaused,
                    notificationRules = settingPreferencesStore.getNotificationRuleIds().associateWith(settingPreferencesStore::getNotificationRule),
                    launchAtSystemStartup = preferences.launchAtSystemStartup,
                    localization = preferences.localization,
                    themeMode = AppThemeMode.fromStoredValue(preferences.themeMode),
                    clipboardAutoClearTimeoutDays = preferences.clipboardAutoClearTimeoutDays,
                    quickAccessHistorySize = preferences.quickAccessHistorySize,
                    notificationHistoryRetentionDays = preferences.notificationHistoryRetentionDays,
                    desktopNotificationDelivery = preferences.desktopNotificationDelivery,
                ) }
            }
        }
        viewModelScope.launch {
            settingPreferencesStore.observeExcludedApplications().collect { excluded ->
                _state.update { it.copy(excludedApplicationIds = excluded.sorted()) }
            }
        }
        viewModelScope.launch {
            observeCategoryUseCase().collect { categories ->
                _state.update { it.copy(categories = categories) }
            }
        }

        viewModelScope.launch {
            observeDevicesUseCase().collect { devices ->
                _state.update { it.copy(devices = devices) }
            }
        }

        viewModelScope.launch {
            getApplicationsUseCase().collect { applications ->
                _state.update { it.copy(applications = applications) }
            }
        }
    }

    fun setClipboardImagesEnabled(enabled: Boolean) = settingPreferencesStore.setClipboardImagesEnabled(enabled)
    fun setSyncPaused(paused: Boolean) = settingPreferencesStore.setAutomaticSyncPaused(paused)
    fun setNotificationRule(packageName: String, value: String) {
        settingPreferencesStore.setNotificationRule(packageName, ApplicationNotificationRule.fromStoredValue(value))
        _state.update { it.copy(notificationRules = settingPreferencesStore.getNotificationRuleIds().associateWith(settingPreferencesStore::getNotificationRule)) }
    }

    fun isCategorySynced(id: Long): Boolean =
        settingPreferencesStore.getSyncedCategoryIds()?.contains(id) ?: true

    fun setCategorySynced(id: Long, enabled: Boolean) {
        val selected = settingPreferencesStore.getSyncedCategoryIds()
            ?: _state.value.categories.map { it.id }.toSet()
        settingPreferencesStore.setSyncedCategoryIds(if (enabled) selected + id else selected - id)
        _state.update { it.copy() }
    }

    fun addCategory(name: String) {
        viewModelScope.launch {
            addCategoryUseCase.invoke(category = Category(0, name))
        }
    }

    fun renameCategory(categoryId: Long, name: String) {
        viewModelScope.launch {
            renameCategoryUseCase(Category(categoryId, name))
        }
    }

    fun deleteCategory(categoryId: Long) {
        viewModelScope.launch {
            deleteCategoryUseCase(categoryId)
        }
    }

    private var pairingJob: Job? = null

    fun pairingDevice() {
        pairingJob?.cancel()
        _state.update { it.copy(pairingState = PairingState.Idle()) }
        pairingJob = viewModelScope.launch {
            val pairedDevices = observeDevicesUseCase().first().associateBy { it.id }
            addDeviceUseCase().collect { state ->
                // Sync reconnects also publish Connected. Only fresh pairing credentials complete this sheet.
                if (state is PairingState.Connected &&
                    pairedDevices[state.deviceData.id]?.secretKey == state.deviceData.secretKey
                ) return@collect

                _state.update { it.copy(pairingState = state) }
            }
        }
    }

    fun unpairDevice(deviceId: String) {
        viewModelScope.launch {
            deleteDeviceUseCase(deviceId)
        }
    }

    fun qrCodeCancel() {
        pairingJob?.cancel()
        pairingJob = null
        addDeviceUseCase.cancel()
        _state.update {
            it.copy(pairingState = PairingState.Idle())
        }
    }

    fun toggleLaunchAtSystemStartup() {
        setLaunchAtSystemStartup(!_state.value.launchAtSystemStartup)
    }

    fun setLaunchAtSystemStartup(targetValue: Boolean) {
        _state.update { it.copy(platformError = null) }
        val appliedValue = if (desktopAutoStartManager.isSupported()) {
            val result = desktopAutoStartManager.setEnabled(targetValue)
            if (result.isSuccess) {
                desktopAutoStartManager.isEnabled()
            } else {
                _state.update { it.copy(platformError = result.exceptionOrNull()?.message ?: "Cannot change login item") }
                _state.value.launchAtSystemStartup
            }
        } else {
            targetValue
        }

        settingPreferencesStore.setLaunchAtSystemStartup(appliedValue)
        _state.update { it.copy(launchAtSystemStartup = appliedValue) }
    }

    fun cycleClipboardAutoClearTimeout() {
        val newValue = cycleOption(
            current = _state.value.clipboardAutoClearTimeoutDays,
            options = SettingPreferencesStore.AUTO_CLEAR_DAYS_OPTIONS
        )
        settingPreferencesStore.setClipboardAutoClearTimeoutDays(newValue)
        _state.update { it.copy(clipboardAutoClearTimeoutDays = newValue) }
    }

    fun setThemeMode(themeMode: AppThemeMode) {
        settingPreferencesStore.setThemeMode(themeMode.name)
        _state.update { it.copy(themeMode = themeMode) }
    }

    fun cycleQuickAccessHistorySize() {
        val newValue = cycleOption(
            current = _state.value.quickAccessHistorySize,
            options = SettingPreferencesStore.QUICK_ACCESS_SIZE_OPTIONS
        )
        settingPreferencesStore.setQuickAccessHistorySize(newValue)
        _state.update { it.copy(quickAccessHistorySize = newValue) }
    }

    fun cycleNotificationHistoryRetention() {
        val newValue = cycleOption(
            current = _state.value.notificationHistoryRetentionDays,
            options = SettingPreferencesStore.NOTIFICATION_HISTORY_RETENTION_DAYS_OPTIONS,
        )
        settingPreferencesStore.setNotificationHistoryRetentionDays(newValue)
        _state.update { it.copy(notificationHistoryRetentionDays = newValue) }
    }

    fun cycleDesktopNotificationDelivery() {
        val delivery = cycleOption(
            current = _state.value.desktopNotificationDelivery,
            options = SettingPreferencesStore.DESKTOP_NOTIFICATION_DELIVERY_OPTIONS,
        )
        settingPreferencesStore.setDesktopNotificationDelivery(delivery)
        _state.update { it.copy(desktopNotificationDelivery = delivery) }
    }

    fun addExcludedApplication(applicationId: String) {
        viewModelScope.launch(Dispatchers.Default) {
            settingPreferencesStore.addExcludedApplicationId(applicationId)
            _state.update {
                it.copy(excludedApplicationIds = settingPreferencesStore.getExcludedApplicationIds().sorted())
            }
        }
    }

    fun removeExcludedApplication(applicationId: String) {
        viewModelScope.launch(Dispatchers.Default) {
            settingPreferencesStore.removeExcludedApplicationId(applicationId)
            _state.update {
                it.copy(excludedApplicationIds = settingPreferencesStore.getExcludedApplicationIds().sorted())
            }
        }
    }

    fun setClipboardAutoClearTimeout(days: Int) {
        if (days !in SettingPreferencesStore.AUTO_CLEAR_DAYS_OPTIONS) return
        settingPreferencesStore.setClipboardAutoClearTimeoutDays(days)
        _state.update { it.copy(clipboardAutoClearTimeoutDays = days) }
    }

    fun setQuickAccessHistorySize(size: Int) {
        if (size !in SettingPreferencesStore.QUICK_ACCESS_SIZE_OPTIONS) return
        settingPreferencesStore.setQuickAccessHistorySize(size)
        _state.update { it.copy(quickAccessHistorySize = size) }
    }

    fun setNotificationHistoryRetention(days: Int) {
        if (days !in SettingPreferencesStore.NOTIFICATION_HISTORY_RETENTION_DAYS_OPTIONS) return
        settingPreferencesStore.setNotificationHistoryRetentionDays(days)
        _state.update { it.copy(notificationHistoryRetentionDays = days) }
    }

    fun setDesktopNotificationDelivery(delivery: com.cross.sync.setting.domain.DesktopNotificationDelivery) {
        settingPreferencesStore.setDesktopNotificationDelivery(delivery)
        _state.update { it.copy(desktopNotificationDelivery = delivery) }
    }

    private fun <T> cycleOption(current: T, options: List<T>): T {
        if (options.isEmpty()) return current
        val currentIndex = options.indexOf(current)
        return if (currentIndex == -1) options.first() else options[(currentIndex + 1) % options.size]
    }

    private fun resolveLaunchAtSystemStartup(storedValue: Boolean): Boolean {
        val actualValue = if (desktopAutoStartManager.isSupported()) {
            desktopAutoStartManager.isEnabled()
        } else {
            storedValue
        }
        if (actualValue != storedValue) {
            settingPreferencesStore.setLaunchAtSystemStartup(actualValue)
        }
        return actualValue
    }
}
