[10:25, 12/14/2026] علي فوزي: plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
[10:27, 12/14/2026] علي فوزي: plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.autodiag.pro"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.autodiag.pro"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
}
