plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.android.application)
}

val appVersion = providers.gradleProperty("appVersion").orElse("2.0.0").get()
val appVersionCode = providers.gradleProperty("appVersionCode").orElse("20000").get().toInt()
val releaseStoreFile = providers.environmentVariable("ANDROID_KEYSTORE_FILE").orNull

android {
    namespace = "com.cross.sync"
    compileSdk = 37

    defaultConfig {
        minSdk = 24
        targetSdk = 37

        applicationId = "com.cross.sync.androidApp"
        versionCode = appVersionCode
        versionName = appVersion
    }

    if (releaseStoreFile != null) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
            }
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.androidx.activityCompose)
    implementation(libs.ui)
    implementation(libs.ui.tooling)
    implementation(libs.ui.tooling.preview)
    implementation(libs.material3)
    implementation(libs.foundation)
    implementation(libs.runtime)
    implementation(libs.koin.core)
    implementation(libs.koin.android)
    implementation(libs.napier)

    implementation(projects.shared.features.client)
    implementation(projects.shared.features.clipboard.data)
    implementation(projects.shared.features.clipboard.domain)
    implementation(projects.shared.features.syncing.network)
    implementation(projects.shared.features.syncing.data)
    implementation(projects.shared.features.syncing.domain)
    implementation(projects.shared.features.notifications.data)
    implementation(projects.shared.features.notifications.domain)
    implementation(projects.shared.features.setting.domain)
    implementation(projects.shared.core.ui)

}
