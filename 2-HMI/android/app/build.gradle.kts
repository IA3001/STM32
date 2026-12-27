plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.miningtruck.experiment.hmi"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.miningtruck.experiment.hmi"
        minSdk = 30
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    androidResources {
        // ONNX 模型必须按原样打包，不能被 AAPT 压缩（运行时按随机偏移直接映射）。
        noCompress += listOf("onnx", "wav")
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.compose.material3:material3")
    implementation("com.huaweicloud.sdk:huaweicloud-sdk-iotda:3.1.228")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.14.0")
    implementation("androidx.camera:camera-core:1.1.0")
    implementation("androidx.camera:camera-camera2:1.1.0")
    implementation("androidx.camera:camera-lifecycle:1.1.0")
    implementation("androidx.camera:camera-view:1.1.0")
    testImplementation("junit:junit:4.13.2")
}
