plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
}

kotlin {
    android {
        namespace = "com.cross.sync.syncing.domain"
        compileSdk = 37
        minSdk = 24
        androidResources.enable = true
    }

    jvm()
    macosArm64()

    sourceSets {
        jvmTest.dependencies { implementation(kotlin("test")) }
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
            implementation(projects.shared.features.setting.domain)
            implementation(projects.shared.features.clipboard.domain)
            implementation(projects.shared.features.notifications.domain)
        }

        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
        }

        jvmMain.dependencies {
            implementation(libs.kotlinx.coroutines.swing)
        }
    }
}
