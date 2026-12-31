plugins {
    id("com.android.application")
}

android {
    namespace = "com.auradevices.sender"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.auradevices.sender"
        minSdk = 29
        targetSdk = 36
        versionCode = 12
        versionName = "0.3.2"
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("debug")) { variant ->
        variant.enable = false
    }
}

dependencies {
    implementation(project(":wire"))
}
