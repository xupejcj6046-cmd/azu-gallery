import com.android.build.api.variant.FilterConfiguration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.jetbrains.kotlin.konan.properties.Properties
import java.io.FileInputStream

plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.detekt)
}

val keystorePropertiesFile: File = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystoreProperties.load(FileInputStream(keystorePropertiesFile))
}

fun hasSigningVars(): Boolean {
    return providers.environmentVariable("SIGNING_KEY_ALIAS").orNull != null
            && providers.environmentVariable("SIGNING_KEY_PASSWORD").orNull != null
            && providers.environmentVariable("SIGNING_STORE_FILE").orNull != null
            && providers.environmentVariable("SIGNING_STORE_PASSWORD").orNull != null
}

val baseVersionCode = project.property("VERSION_CODE").toString().toInt()
val abiCodes = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86" to 3, "x86_64" to 4)
val abiSplits = providers.gradleProperty("ABI_SPLITS").map(String::toBoolean).getOrElse(false)

// Azu 相簿：安裝檔裡放哪幾種處理器的原生程式庫。
// 預設只放手機用的兩種（arm64-v8a、armeabi-v7a）。原本四種都放，其中 x86、x86_64 是電腦模擬器用的，
// 兩個加起來約 16 MB（安裝檔的四成），真的手機用不到。
// 要在舊版 Android 的模擬器上測（沒有內建 ARM 轉譯）時，用 -PAZU_ABIS=arm64-v8a,armeabi-v7a,x86_64 編。
// Azu 相簿：安裝檔要不要帶「AI 看圖搜尋」（模型 + 執行程式庫，安裝檔大約多 12 MB）。
// 預設帶；用 -PAZU_AI=false 編就不帶，設定裡那一項也會自動不見。
val azuAi = providers.gradleProperty("AZU_AI").map(String::toBoolean).getOrElse(true)

val azuAbis = providers.gradleProperty("AZU_ABIS").getOrElse("arm64-v8a,armeabi-v7a")
    .split(",").map { it.trim() }.filter { it.isNotEmpty() }

base {
    archivesName = "gallery-$baseVersionCode"
}

android {
    compileSdk = project.libs.versions.app.build.compileSDKVersion.get().toInt()

    defaultConfig {
        applicationId = project.property("AZU_APP_ID").toString() // Azu 相簿
        minSdk = project.libs.versions.app.build.minimumSDK.get().toInt()
        targetSdk = project.libs.versions.app.build.targetSDK.get().toInt()
        versionName = project.property("VERSION_NAME").toString()
        versionCode = baseVersionCode
        if (!abiSplits) {
            ndk {
                abiFilters.clear()
                abiFilters.addAll(azuAbis)
            }
        }
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            register("release") {
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
            }
        } else if (hasSigningVars()) {
            register("release") {
                keyAlias = providers.environmentVariable("SIGNING_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("SIGNING_KEY_PASSWORD").get()
                storeFile = file(providers.environmentVariable("SIGNING_STORE_FILE").get())
                storePassword = providers.environmentVariable("SIGNING_STORE_PASSWORD").get()
            }
        } else {
            logger.warn("Warning: No signing config found. Build will be unsigned.")
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (keystorePropertiesFile.exists() || hasSigningVars()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    flavorDimensions.add("licensing")
    productFlavors {
        register("foss")
        register("gplay")
    }

    splits {
        abi {
            isEnable = abiSplits
            reset()
            include(*abiCodes.keys.toTypedArray())
            isUniversalApk = true
        }
    }

    sourceSets {
        getByName("main").java.directories.add("src/main/kotlin")
        // Azu 相簿：AI 看圖搜尋的模型和詞彙表（約 9 MB）。用 -PAZU_AI=false 編的話不放進安裝檔
        if (azuAi) getByName("main").assets.directories.add("src/azuAi/assets")
    }

    compileOptions {
        val currentJavaVersionFromLibs =
            JavaVersion.valueOf(libs.versions.app.build.javaVersion.get())
        sourceCompatibility = currentJavaVersionFromLibs
        targetCompatibility = currentJavaVersionFromLibs
    }

    dependenciesInfo {
        includeInApk = false
    }

    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = true
        // Azu 相簿：AI 模型檔不要壓縮，才能直接對應到記憶體（本來就壓不太小）
        noCompress += "tflite"
        noCompress += "bin" // AI 搜尋的查詞表（約 13 MB）：不壓縮才能直接對應到記憶體
    }

    tasks.withType<KotlinCompile> {
        compilerOptions.jvmTarget.set(
            JvmTarget.fromTarget(project.libs.versions.app.build.kotlinJVMTarget.get())
        )
    }

    namespace = project.property("APP_ID").toString()

    lint {
        checkReleaseBuilds = false
        abortOnError = true
        warningsAsErrors = false
        baseline = file("lint-baseline.xml")
        lintConfig = rootProject.file("lint.xml")
    }

    packaging {
        resources {
            excludes += "META-INF/library_release.kotlin_module"
        }
        jniLibs {
            // Azu 相簿：AI 的執行程式庫只留 64 位元的。32 位元的手機都是很舊的機型，跑 AI 太慢；
            // 在那種手機上設定會顯示「這支手機跑不動 AI 模型」，其他功能不受影響。
            excludes += "lib/armeabi-v7a/libtensorflowlite_jni.so"
            excludes += "lib/x86/libtensorflowlite_jni.so"
        }
    }

    bundle {
        language {
            enableSplit = false
        }
    }
}

if (abiSplits) {
    androidComponents {
        onVariants(selector().withBuildType("release").withFlavor("licensing" to "foss")) { variant ->
            variant.outputs.forEach { output ->
                val abi = output.filters.find {
                    it.filterType == FilterConfiguration.FilterType.ABI
                }?.identifier
                val versionCode = baseVersionCode + (abiCodes[abi] ?: 0)
                val abiSuffix = abi?.let { "-$it" }.orEmpty()
                val unsignedSuffix =
                    if (output.outputFileName.get().endsWith("-unsigned.apk")) "-unsigned" else ""
                output.versionCode.set(versionCode)
                output.outputFileName.set("gallery-$versionCode-foss${abiSuffix}-release${unsignedSuffix}.apk")
            }
        }
    }
}

detekt {
    baseline = file("detekt-baseline.xml")
    config.setFrom("$rootDir/detekt.yml")
    buildUponDefaultConfig = true
    allRules = false
}

dependencies {
    implementation(libs.fossify.commons)
    // Azu 相簿：AI 看圖搜尋用的執行程式庫（LiteRT，以前叫 TensorFlow Lite；Apache-2.0）。
    // 用 1.4.x 這一條線：只有 Java 介面和原生程式庫，不帶別的套件；2.x 是用更新的 Kotlin 編的，這個專案目前編不過。
    if (azuAi) {
        implementation("com.google.ai.edge.litert:litert:1.4.2")
    } else {
        compileOnly("com.google.ai.edge.litert:litert:1.4.2")
    }
    // Azu 相簿：看 rar／7z 漫畫檔用的 libarchive（BSD 授權；Android 版包裝 libarchive-android 是 Apache-2.0）。
    // 用 1.1.6：64 位元的原生程式庫已經是 16 KB 對齊；1.1.7 要 compileSdk 37 才編得過。
    implementation("me.zhanghai.android.libarchive:library:1.1.6")
    implementation(libs.androidx.print)
    implementation(libs.android.image.cropper)
    implementation(libs.exif)
    implementation(libs.android.gif.drawable)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.documentfile)
    // Azu 相簿 azu24：圖床上傳排隊（一次傳一個、有網路才跑、App 被關掉或重開機後接著傳）
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.sanselan)
    implementation(libs.androidphotofilters)
    implementation(libs.androidsvg.aar)
    implementation(libs.gestureviews)
    implementation(libs.subsamplingscaleimageview)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.awebp)
    implementation(libs.apng)
    implementation(libs.avif)
    implementation(libs.avif.integration)
    implementation(libs.jxl.integration)
    implementation(libs.okio)
    implementation(libs.picasso) {
        exclude(group = "com.squareup.okhttp3", module = "okhttp")
    }
    compileOnly(libs.okhttp)

    ksp(libs.glide.compiler)
    implementation(libs.zjupure.webpdecoder)

    implementation(libs.bundles.room)
    // Azu 相簿：純邏輯的單元測試（不用模擬器），`gradlew testFossDebugUnitTest`／`:commons:testDebugUnitTest`
    testImplementation("junit:junit:4.13.2")
    ksp(libs.androidx.room.compiler)
    detektPlugins(libs.compose.detekt)
}
