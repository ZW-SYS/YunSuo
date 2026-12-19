import java.util.Properties
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val ks = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
android {
    namespace = "com.cranecloud.yunsuo"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.cranecloud.yunsuo"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "0.4.1"
        // BT 原生库只打 64 位 ARM，控制体积
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    signingConfigs {
        if (ks.isNotEmpty()) create("rel") {
            storeFile = rootProject.file(ks.getProperty("storeFile"))
            storePassword = ks.getProperty("storePassword")
            keyAlias = ks.getProperty("keyAlias")
            keyPassword = ks.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (ks.isNotEmpty()) signingConfig = signingConfigs.getByName("rel")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17); optIn.add("androidx.compose.material3.ExperimentalMaterial3Api"); optIn.add("androidx.compose.foundation.ExperimentalFoundationApi") } }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources { excludes += setOf("/META-INF/**", "DebugProbesKt.bin", "kotlin/**") }
        // 原生库压缩存放（BT 库 15MB → 约 6MB），安装时解压
        jniLibs { useLegacyPackaging = true }
    }
    // GeckoView 的 omni.ja 本身就是压缩包，原样存放
    androidResources { noCompress += listOf("ja") }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
}
dependencies {
    implementation(project(":engine"))
    implementation(platform("androidx.compose:compose-bom:2025.11.00"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // BT / 磁力
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    // 下完自动解压 7z（zip 用系统自带）
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.12")
    // 浏览器内核：GeckoView（只打 arm64）
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:162.0.20261214154921")
    // 扫描二维码
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") { isTransitive = false }
    implementation("com.google.zxing:core:3.5.3")
}

// GeckoView 162 声明了 androidx.core 1.19 / Kotlin 2.4 等更新的依赖（需要 AGP 9.1 + compileSdk 37）。
// 实测它的字节码只用到 core 1.17 已有的 API、且不引用 Kotlin 标准库，所以把这些依赖钉在现有版本。
configurations.all {
    resolutionStrategy.eachDependency {
        when {
            requested.group == "androidx.core" && requested.name in setOf("core", "core-ktx") -> useVersion("1.17.0")
            requested.group == "androidx.lifecycle" -> useVersion("2.9.4")
            requested.group == "org.jetbrains.kotlin" && requested.name.startsWith("kotlin-stdlib") -> useVersion("2.2.21")
        }
    }
}
