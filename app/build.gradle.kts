import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

// ---------------------------------------------------------------- 签名
// 优先级：环境变量（CI） > keystore.properties（本地） > debug 签名（兜底）
val signingProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun signingValue(env: String, prop: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() }
        ?: signingProps.getProperty(prop)?.takeIf { it.isNotBlank() }

// 版本只在这里维护；CI 通过 :app:printVersionName 读取，避免解析脚本
val appVersionCode = 177
val appVersionName = "2.2.7"

val storePath = signingValue("KEYSTORE_FILE", "storeFile")
val storePwd = signingValue("KEYSTORE_PASSWORD", "storePassword")
val signingAlias = signingValue("KEY_ALIAS", "keyAlias")
val signingKeyPwd = signingValue("KEY_PASSWORD", "keyPassword")
val releaseStore = storePath?.let { rootProject.file(it) }?.takeIf { it.exists() }
val hasReleaseSigning =
    releaseStore != null && storePwd != null && signingAlias != null && signingKeyPwd != null

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.vpnautoswitch.module"
    compileSdk = 37

    defaultConfig {
        // LSPosed 模块仓库要求：不拥有域名时使用 io.github.<username> 前缀
        applicationId = "io.github.yaoiwi.vpnautoswitch"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = releaseStore
                storePassword = storePwd
                keyAlias = signingAlias
                keyPassword = signingKeyPwd
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // 有 keystore 就用它（本地 / CI 一致），没有则退回 debug，方便直接编译体验
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            // 默认不压缩，改一行代码重编最快。传 -PminifyDebug 时走 R8 压缩（不改名），
            // 用来产出体积可控、可直接发人的包：不开压缩时 Compose + miuix 铺成两个
            // 十几 MB 的 dex，13MB 的 apk 在很多客户端里连预览都渲染不出来。
            val minifyDebug = providers.gradleProperty("minifyDebug").isPresent
            isMinifyEnabled = minifyDebug
            if (minifyDebug) {
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro",
                    "proguard-debug.pro",
                )
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // debug 变体默认把 dex 原样塞进包里（为了增量安装快），压缩包里 10MB 的 dex
        // 就原封不动占了 10MB。只在使用 -PminifyDebug 出「发人用」的包时改成压缩存储，
        // 日常开发构建不受影响。
        if (providers.gradleProperty("minifyDebug").isPresent) {
            dex.useLegacyPackaging = true
        }
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
}

// Compose 1.12 的 AAR 元数据里声明需要 AGP 9.1+，但本工程在 AGP 8.13 上同样能正常编译，
// 这里直接关掉该校验任务，避免被这条兼容性提示卡住。
// 如果你把 AGP 升到 9.x，可以删掉下面这段（AGP 9 内置 Kotlin，也不需要再声明 KGP）。
tasks.matching { it.name.startsWith("check") && it.name.endsWith("AarMetadata") }
    .configureEach { enabled = false }

tasks.register("printVersionName") {
    doLast { println(appVersionName) }
}

// ---------------------------------------------------------------- 版本一致性校验
// 版本号最容易改漏的不是 build.gradle.kts，而是 README 徽章、CHANGELOG 首条和应用内
// 更新日志首条：漏一处，装上去就会看到「还是旧版本」，以为版本号根本没变。
// 打 release 包前强校验，缺哪处就直说，别等发出去才发现。
val checkVersionDocs = tasks.register("checkVersionDocs") {
    val name = appVersionName
    val code = appVersionCode
    val readmeFile = rootProject.file("README.md")
    val readmeEnFile = rootProject.file("README_EN.md")
    val changelogFile = rootProject.file("CHANGELOG.md")
    // 关于页的文案：按目录扫，避免文件再搬家时这条校验悄悄失效
    val uiDir = file("src/main/java/com/vpnautoswitch/module/ui")
    inputs.property("versionName", name)
    inputs.property("versionCode", code)
    doLast {
        val problems = mutableListOf<String>()
        fun text(f: File) = if (f.exists()) f.readText() else ""

        listOf(readmeFile, readmeEnFile).forEach { f ->
            val s = text(f)
            if ("Release-$name" !in s) problems += "${f.name} 的版本徽章不是 Release-$name"
            if ("VpnAutoSwitch-$name.apk" !in s) problems += "${f.name} 里的下载文件名不是 VpnAutoSwitch-$name.apk"
        }
        val changelogTop = text(changelogFile).lineSequence().firstOrNull { it.startsWith("## ") }
        if (changelogTop == null || !changelogTop.startsWith("## $name")) {
            problems += "CHANGELOG.md 首条是「${changelogTop ?: "（没有小节）"}」，应为 ## $name — 日期"
        }
        if (uiDir.listFiles { f -> f.extension == "kt" }.orEmpty().none { "\"$name：" in text(it) }) {
            problems += "关于页的 CHANGELOG_TIPS 首条不是 \"$name：…\""
        }
        // 随 APK 打包的第三方许可声明必须和根目录一致，否则应用内看到的会是旧版
        val notices = rootProject.file("THIRD-PARTY-NOTICES.md")
        val bundledNotices = file("src/main/assets/THIRD-PARTY-NOTICES.md")
        if (text(notices) != text(bundledNotices)) {
            problems += "app/src/main/assets/THIRD-PARTY-NOTICES.md 与根目录不一致，请复制同步"
        }

        if (problems.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("版本 ${name}（$code）的文档没同步，先跑 ./bump-version.sh：")
                    problems.forEach { appendLine("  · $it") }
                }
            )
        }
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    dependsOn(checkVersionDocs)
}

// 单测默认跑在中文环境：现有断言都用中文文案；双语用例自己切换 L10n 状态
tasks.withType<Test>().configureEach {
    systemProperty("user.language", "zh")
    systemProperty("user.country", "CN")
}

dependencies {
    // 只编译期可见，运行时由 LSPosed 提供
    compileOnly("de.robv.android.xposed:api:82")

    // Miuix（HyperOS 风格组件库）+ Compose 运行时
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-icons-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.4")
    implementation("org.jetbrains.compose.runtime:runtime-android:1.13.0")
    implementation("org.jetbrains.compose.foundation:foundation-android:1.13.0")
    implementation("org.jetbrains.compose.ui:ui-android:1.13.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.0")

    testImplementation("junit:junit:4.13.2")
    // 单测跑在 JVM 上，android.jar 里的 org.json 只是会抛「Stub!」的空壳。
    // 配置的序列化 / 迁移全靠 JSONObject，用一个真实实现才能测到真东西
    testImplementation("org.json:json:20261213")
}
