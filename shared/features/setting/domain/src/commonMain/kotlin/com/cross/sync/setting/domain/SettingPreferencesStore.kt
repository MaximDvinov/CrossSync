package com.cross.sync.setting.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.russhwolf.settings.Settings
import com.russhwolf.settings.get
import com.russhwolf.settings.set

enum class ApplicationNotificationRule {
    BANNER_AND_HISTORY, HISTORY_ONLY, OFF;
    companion object {
        fun fromStoredValue(value: String) = entries.firstOrNull { it.name == value } ?: BANNER_AND_HISTORY
    }
}

enum class DesktopNotificationDelivery(
    val label: String,
) {
    BOTH("System + popup"),
    SYSTEM("System"),
    POPUP("Popup"),
    OFF("Off"),
    ;

    val showsSystem: Boolean
        get() = this == BOTH || this == SYSTEM

    val showsPopup: Boolean
        get() = this == BOTH || this == POPUP

    companion object {
        fun fromStoredValue(value: String): DesktopNotificationDelivery =
            entries.firstOrNull { it.name == value } ?: BOTH
    }
}

data class GeneralSettingsPreferences(
    val clipboardImagesEnabled: Boolean = false,
    val automaticSyncPaused: Boolean = false,
    val launchAtSystemStartup: Boolean = false,
    val localization: String = "English",
    val themeMode: String = "SYSTEM",
    val clipboardAutoClearTimeoutDays: Int = 15,
    val quickAccessHistorySize: Int = 50,
    val notificationSyncEnabled: Boolean = true,
    val notificationContentEnabled: Boolean = true,
    val notificationHistoryRetentionDays: Int = 7,
    val desktopNotificationDelivery: DesktopNotificationDelivery = DesktopNotificationDelivery.BOTH,
)

class SettingPreferencesStore(
    private val settings: Settings
) {
    private val general by lazy { MutableStateFlow(getGeneralSettings()) }
    private val excluded by lazy { MutableStateFlow(getExcludedApplicationIds()) }
    private val remoteRulesChanged by lazy { MutableStateFlow(settings[KEY_REMOTE_RULES, ""]) }
    fun observeRemoteNotificationRules(): StateFlow<String> = remoteRulesChanged
    fun observeGeneralSettings(): StateFlow<GeneralSettingsPreferences> = general
    fun observeExcludedApplications(): StateFlow<Set<String>> = excluded

    fun getGeneralSettings(): GeneralSettingsPreferences {
        return GeneralSettingsPreferences(
            clipboardImagesEnabled = getClipboardImagesEnabled(),
            automaticSyncPaused = settings[KEY_SYNC_PAUSED, false],
            launchAtSystemStartup = settings[KEY_LAUNCH_AT_SYSTEM_STARTUP, false],
            localization = settings[KEY_LOCALIZATION, DEFAULT_LOCALIZATION],
            themeMode = settings[KEY_THEME_MODE, DEFAULT_THEME_MODE],
            clipboardAutoClearTimeoutDays = settings[KEY_AUTO_CLEAR_DAYS, DEFAULT_AUTO_CLEAR_DAYS],
            quickAccessHistorySize = settings[KEY_QUICK_ACCESS_HISTORY_SIZE, DEFAULT_QUICK_ACCESS_HISTORY_SIZE],
            notificationSyncEnabled = settings[KEY_NOTIFICATION_SYNC_ENABLED, true],
            notificationContentEnabled = settings[KEY_NOTIFICATION_CONTENT_ENABLED, true],
            notificationHistoryRetentionDays = settings[KEY_NOTIFICATION_HISTORY_RETENTION_DAYS, DEFAULT_NOTIFICATION_HISTORY_RETENTION_DAYS],
            desktopNotificationDelivery = DesktopNotificationDelivery.fromStoredValue(
                settings[
                    KEY_DESKTOP_NOTIFICATION_DELIVERY,
                    if (settings[KEY_DESKTOP_NOTIFICATION_BANNERS_ENABLED, true]) {
                        DesktopNotificationDelivery.BOTH.name
                    } else {
                        DesktopNotificationDelivery.OFF.name
                    },
                ],
            ),
        )
    }

    fun getClipboardImagesEnabled(): Boolean = settings[KEY_CLIPBOARD_IMAGES, false]
    fun setClipboardImagesEnabled(enabled: Boolean) {
        settings[KEY_CLIPBOARD_IMAGES] = enabled
        general.value = getGeneralSettings()
    }

    fun setAutomaticSyncPaused(paused: Boolean) {
        settings[KEY_SYNC_PAUSED] = paused
        general.value = getGeneralSettings()
    }

    fun getSyncedCategoryIds(): Set<Long>? {
        if (!settings.hasKey(KEY_SYNC_CATEGORIES)) return null
        return settings[KEY_SYNC_CATEGORIES, ""].split(",").mapNotNull { it.toLongOrNull() }.toSet()
    }

    fun setSyncedCategoryIds(ids: Set<Long>?) {
        if (ids == null) settings.remove(KEY_SYNC_CATEGORIES)
        else settings[KEY_SYNC_CATEGORIES] = ids.sorted().joinToString(",")
        general.value = getGeneralSettings()
    }

    fun getNotificationRule(packageName: String): ApplicationNotificationRule =
        ApplicationNotificationRule.fromStoredValue(settings[KEY_NOTIFICATION_RULE_PREFIX + packageName, ""])

    /** Notification rules are application-wide and apply to every paired Android device. */
    fun notificationRulesForDevice(deviceId: String): Map<String, String> =
        getNotificationRuleIds().associateWith { getNotificationRule(it).name }

    fun setRemoteNotificationRules(rules: Map<String, String>) {
        settings[KEY_REMOTE_RULES] = rules.entries.filter { "|" !in it.key && "=" !in it.key }
            .joinToString("|") { "${it.key}=${ApplicationNotificationRule.fromStoredValue(it.value).name}" }
        remoteRulesChanged.value = settings[KEY_REMOTE_RULES, ""]
    }

    fun remoteNotificationRule(packageName: String): ApplicationNotificationRule? =
        settings[KEY_REMOTE_RULES, ""].split("|").firstOrNull { it.substringBefore("=") == packageName }
            ?.substringAfter("=", "")?.let(ApplicationNotificationRule::fromStoredValue)

    fun getNotificationRuleIds(): Set<String> =
        settings[KEY_NOTIFICATION_RULE_IDS, ""].split("|").filter { it.isNotBlank() }.toSet()

    fun setNotificationRule(packageName: String, rule: ApplicationNotificationRule) {
        require(packageName.isNotBlank() && "|" !in packageName)
        settings[KEY_NOTIFICATION_RULE_PREFIX + packageName] = rule.name
        settings[KEY_NOTIFICATION_RULE_IDS] = (getNotificationRuleIds() + packageName).sorted().joinToString("|")
        general.value = getGeneralSettings()
    }

    fun setLaunchAtSystemStartup(enabled: Boolean) {
        settings[KEY_LAUNCH_AT_SYSTEM_STARTUP] = enabled
        general.value = getGeneralSettings()
    }

    fun setLocalization(localization: String) {
        settings[KEY_LOCALIZATION] = localization
        general.value = getGeneralSettings()
    }

    fun setThemeMode(themeMode: String) {
        settings[KEY_THEME_MODE] = themeMode
        general.value = getGeneralSettings()
    }

    fun setClipboardAutoClearTimeoutDays(days: Int) {
        settings[KEY_AUTO_CLEAR_DAYS] = days
        general.value = getGeneralSettings()
    }

    fun setQuickAccessHistorySize(size: Int) {
        settings[KEY_QUICK_ACCESS_HISTORY_SIZE] = size
        general.value = getGeneralSettings()
    }

    fun setNotificationSyncEnabled(enabled: Boolean) {
        settings[KEY_NOTIFICATION_SYNC_ENABLED] = enabled
        general.value = getGeneralSettings()
    }

    fun setNotificationContentEnabled(enabled: Boolean) {
        settings[KEY_NOTIFICATION_CONTENT_ENABLED] = enabled
        general.value = getGeneralSettings()
    }

    fun setNotificationHistoryRetentionDays(days: Int) {
        settings[KEY_NOTIFICATION_HISTORY_RETENTION_DAYS] = days
        general.value = getGeneralSettings()
    }

    fun setDesktopNotificationDelivery(delivery: DesktopNotificationDelivery) {
        settings[KEY_DESKTOP_NOTIFICATION_DELIVERY] = delivery.name
        // Keep the old flag in sync for installations upgraded from earlier builds.
        settings[KEY_DESKTOP_NOTIFICATION_BANNERS_ENABLED] = delivery != DesktopNotificationDelivery.OFF
        general.value = getGeneralSettings()
    }

    fun getExcludedApplicationIds(): Set<String> {
        val raw = settings[KEY_EXCLUDED_APPLICATION_IDS, ""]
        if (raw.isBlank()) return emptySet()
        return raw.split(EXCLUDED_SEPARATOR).mapNotNull { value ->
            val trimmed = value.trim()
            if (trimmed.isBlank()) null else trimmed
        }.toSet()
    }

    fun setExcludedApplicationIds(ids: Set<String>) {
        settings[KEY_EXCLUDED_APPLICATION_IDS] = ids
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
            .joinToString(EXCLUDED_SEPARATOR)
        excluded.value = getExcludedApplicationIds()
    }

    fun addExcludedApplicationId(applicationId: String) {
        if (applicationId.isBlank()) return
        setExcludedApplicationIds(getExcludedApplicationIds() + applicationId)
    }

    fun removeExcludedApplicationId(applicationId: String) {
        if (applicationId.isBlank()) return
        setExcludedApplicationIds(getExcludedApplicationIds() - applicationId)
    }

    fun isApplicationExcluded(applicationId: String): Boolean {
        if (applicationId.isBlank()) return false
        return getExcludedApplicationIds().contains(applicationId)
    }

    companion object {
        private const val KEY_CLIPBOARD_IMAGES = "setting.clipboardImages"
        private const val KEY_SYNC_PAUSED = "setting.automaticSyncPaused"
        private const val KEY_SYNC_CATEGORIES = "setting.syncedCategoryIds"
        private const val KEY_REMOTE_RULES = "setting.remoteNotificationRules"
        private const val KEY_NOTIFICATION_RULE_IDS = "setting.notificationRuleIds"
        private const val KEY_NOTIFICATION_RULE_PREFIX = "setting.notificationRule."
        private const val KEY_LAUNCH_AT_SYSTEM_STARTUP = "setting.launchAtSystemStartup"
        private const val KEY_LOCALIZATION = "setting.localization"
        private const val KEY_THEME_MODE = "setting.themeMode"
        private const val KEY_AUTO_CLEAR_DAYS = "setting.clipboardAutoClearTimeoutDays"
        private const val KEY_QUICK_ACCESS_HISTORY_SIZE = "setting.quickAccessHistorySize"
        private const val KEY_NOTIFICATION_SYNC_ENABLED = "setting.notificationSyncEnabled"
        private const val KEY_NOTIFICATION_CONTENT_ENABLED = "setting.notificationContentEnabled"
        private const val KEY_NOTIFICATION_HISTORY_RETENTION_DAYS = "setting.notificationHistoryRetentionDays"
        private const val KEY_DESKTOP_NOTIFICATION_BANNERS_ENABLED = "setting.desktopNotificationBannersEnabled"
        private const val KEY_DESKTOP_NOTIFICATION_DELIVERY = "setting.desktopNotificationDelivery"
        private const val KEY_EXCLUDED_APPLICATION_IDS = "setting.excludedApplicationIds"

        private const val EXCLUDED_SEPARATOR = "|"

        const val DEFAULT_LOCALIZATION = "English"
        const val DEFAULT_THEME_MODE = "SYSTEM"
        const val DEFAULT_AUTO_CLEAR_DAYS = 15
        const val DEFAULT_QUICK_ACCESS_HISTORY_SIZE = 50
        const val DEFAULT_NOTIFICATION_HISTORY_RETENTION_DAYS = 7

        val LOCALIZATION_OPTIONS = listOf(DEFAULT_LOCALIZATION)
        val AUTO_CLEAR_DAYS_OPTIONS = listOf(1, 3, 7, 15, 30)
        val QUICK_ACCESS_SIZE_OPTIONS = listOf(10, 20, 50, 100, 200)
        val NOTIFICATION_HISTORY_RETENTION_DAYS_OPTIONS = listOf(1, 3, 7, 15, 30)
        val DESKTOP_NOTIFICATION_DELIVERY_OPTIONS = DesktopNotificationDelivery.entries
    }
}
