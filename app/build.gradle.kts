import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 每次打包自动升级版本：debug 包 versionName 追加构建号、versionCode 用「秒」保证单调；
// 发版仍走基础版本（release.sh 写 baseVersion* 并断言 APK 版本）。
val packagingTasks = gradle.startParameter.taskNames
val isPackaging = packagingTasks.any {
    it.contains("assemble", true) || it.contains("bundle", true) || it.endsWith("Package", true)
}
val isDebugPackaging = isPackaging && packagingTasks.any { it.contains("Debug", true) }
val buildInfoFile = File(rootDir, ".gradle/puff-build.properties")
val buildInfo = Properties().apply {
    if (buildInfoFile.isFile) runCatching { buildInfoFile.inputStream().use { load(it) } }
}
val buildCount = (buildInfo.getProperty("count")?.toIntOrNull() ?: 0) + if (isDebugPackaging) 1 else 0
val buildTime = if (isPackaging) {
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
} else {
    buildInfo.getProperty("time") ?: "unknown"
}
if (isPackaging) {
    buildInfoFile.parentFile?.mkdirs()
    runCatching { buildInfoFile.writeText("count=$buildCount\ntime=$buildTime\n") }
}
// debug versionCode：2020-01-01 起的秒数 + 偏移，跨 clean/换机也单调，避免降级安装失败
val autoVersionCode = 1_000_000 +
    ((System.currentTimeMillis() / 1000 - 1_577_836_800L).coerceAtLeast(0)).toInt()
// 发版脚本按这两个基础版本号写入并校验（release 构建不追加构建号）
val baseVersionCode = 10001
val baseVersionName = "1.0.1"

android {
    namespace = "com.felix021.puff"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.felix021.puff"
        minSdk = 24
        targetSdk = 35
        // 发版脚本按 baseVersion* 写入并校验（release 构建不追加构建号）
        versionCode = if (isDebugPackaging) autoVersionCode else baseVersionCode
        versionName = if (isDebugPackaging) "$baseVersionName.$buildCount" else baseVersionName
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
    }

    // puff 专属签名（独立 key，不与其他项目共享）。凭据在机器本地私有仓库
    // ~/.config/puff-browser（gitea puff/config，见 AGENTS.md），可用 PUFF_CONFIG_DIR 重定向。
    // key 缺失时（CI / 新机器）回退为不配置签名（debug 用默认 debug key，release 产出 unsigned），
    // 正式发版仍必须用 puff key，见 docs/build.md。
    val puffConfigDir = System.getenv("PUFF_CONFIG_DIR")
        ?: "${System.getProperty("user.home")}/.config/puff-browser"
    val puffStoreFile = File(puffConfigDir, "keys/puff-debug.keystore")
    val puffPasswordFile = File(puffConfigDir, "keys/debug.password")
    val hasPuffKeys = puffStoreFile.exists() && puffPasswordFile.exists()
    if (!hasPuffKeys) {
        logger.lifecycle("Puff signing key not found at $puffStoreFile; building unsigned")
    }

    signingConfigs {
        if (hasPuffKeys) {
            create("puff") {
                storeFile = puffStoreFile
                storePassword = puffPasswordFile.readText().trim()
                keyAlias = "puff"
                keyPassword = puffPasswordFile.readText().trim()
            }
        }
    }

    buildTypes {
        debug {
            // 调试包独立包名 + 桌面名 dev 后缀，与正式版并存互不影响
            applicationIdSuffix = ".dev"
            if (hasPuffKeys) signingConfig = signingConfigs.getByName("puff")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // 个人应用：release 同签名，便于直接分发安装
            if (hasPuffKeys) signingConfig = signingConfigs.getByName("puff")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    // 产物文件名自动带版本：puff-<versionName>-<buildType>.apk，干净目录里也能一眼认出是哪个版本。
    // AGP 8.7 的 VariantOutput 新 API 还没有 outputFileName，只能用老 variant API 改名。
    @Suppress("DEPRECATION")
    applicationVariants.all {
        val vn = if (buildType.name == "debug") "$baseVersionName.$buildCount" else baseVersionName
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                "puff-$vn-${buildType.name}.apk"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.webkit:webkit:1.12.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
