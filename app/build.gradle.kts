import com.android.build.api.variant.HostTestBuilder

plugins {
    id("com.android.application")
}

android {
    namespace = "com.auradevices.mirror"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.auradevices.mirror"
        minSdk = 34
        targetSdk = 36
        versionCode = 16
        versionName = "0.3.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging.resources.merges += setOf("META-INF/LICENSE", "META-INF/NOTICE", "META-INF/io.netty.versions.properties")
    packaging.resources.excludes += "META-INF/INDEX.LIST"
}

androidComponents {
    beforeVariants(selector().withBuildType("debug")) { variant ->
        variant.enable = false
    }
    beforeVariants(selector().withBuildType("release")) { variant ->
        variant.hostTests.getValue(HostTestBuilder.UNIT_TEST_TYPE).enable = true
    }
}

dependencies {
    implementation(project(":wire"))
    implementation("androidx.xr.scenecore:scenecore:1.0.0") {
        // AURA uses OpenXR for its XR session and spatial window.
        exclude(group = "androidx.xr.arcore", module = "arcore-play-services")
    }
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime:2.9.4")
    implementation("io.netty:netty-codec-http:4.2.20.Final")
    implementation("io.netty:netty-handler:4.2.20.Final")
    implementation("com.googlecode.plist:dd-plist:1.30")
    implementation("org.slf4j:slf4j-api:2.0.20")
    implementation("net.i2p.crypto:eddsa:0.3.0")
    implementation("io.lindstrom:m3u8-parser:0.30")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testImplementation("junit:junit:4.13.2")
}
