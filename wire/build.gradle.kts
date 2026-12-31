plugins {
    id("com.android.library")
}

android {
    namespace = "com.auradevices.wire"
    compileSdk = 36

    defaultConfig { minSdk = 29 }
}

dependencies {
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    testImplementation("junit:junit:4.13.2")
}
