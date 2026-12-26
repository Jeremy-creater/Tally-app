import com.android.build.api.artifact.SingleArtifact

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    jacoco
}

// 发布签名：密钥文件和密码放在仓库外，由本机 ~/.gradle/gradle.properties 提供
// tally.keystore.file / tally.keystore.password / tally.key.alias / tally.key.password。
// 没配时只能编调试版，编发布版会明确报错。
val keystoreFile = providers.gradleProperty("tally.keystore.file").orNull

android {
    namespace = "app.tally"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.tally"
        minSdk = 29
        targetSdk = 36
        versionCode = 35
        versionName = "0.19.1"
        // 识别引擎的本地库很大，只打手机用得上的 64 位 ARM
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (keystoreFile != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = providers.gradleProperty("tally.keystore.password").get()
                keyAlias = providers.gradleProperty("tally.key.alias").get()
                keyPassword = providers.gradleProperty("tally.key.password").get()
            }
        }
    }

    buildTypes {
        debug {
            enableUnitTestCoverage = true
            // 调试版和正式版可以同时装在手机上，互不覆盖
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // 导出的数据库结构（app/schemas）给升级测试（MigrationTestHelper）读。
    // 电脑端测试（Robolectric）只能读到调试版的 assets，读不到 test 源码集的 assets，所以挂在 debug 上；
    // 发布版不带这些文件。
    sourceSets.getByName("debug").assets.directories.add("$projectDir/schemas")

    // 识别模型不压缩：压缩省不了多少，读取还慢
    androidResources { noCompress += "onnx" }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.systemProperty("robolectric.logging", "stderr") }
        }
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/*.version", "DebugProbesKt.bin")
    }

    // 打包时不写入构建机信息
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

// 结构文件由 KSP 编译时写出；合并 assets 必须排在它后面，否则测试读到的是上一版结构文件。
tasks.matching { it.name == "mergeDebugAssets" }.configureEach { dependsOn("kspDebugKotlin") }

dependencies {
    implementation(project(":core"))
    implementation(libs.onnxruntime.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.biometric)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotest.property)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.room.testing)
    testImplementation(libs.coroutines.test)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

// 发布版清单检查：用 core 里的纯 Kotlin 规则（ManifestPolicy）检查“合并后”的发布版清单，
// 发现联网/存储权限、允许备份或缺少换机规则时构建失败，并说出是哪一条。unit 车道会跑它。
val manifestChecker: Configuration = configurations.create("manifestChecker") {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
}

dependencies {
    manifestChecker(project(":core"))
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val mergedManifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        tasks.register<JavaExec>("verifyReleaseManifest") {
            group = "verification"
            description = "检查合并后的发布版清单：不联网、不读存储、不允许备份"
            classpath = manifestChecker
            mainClass.set("app.tally.core.safety.ManifestCheckCli")
            inputs.file(mergedManifest)
            argumentProviders.add(CommandLineArgumentProvider { listOf(mergedManifest.get().asFile.path) })
        }

        // 发布包检查（发布前手动跑，不在 unit 车道里：编发布版要本机的签名密钥配置）：
        //   ./gradlew :app:assembleRelease :app:verifyReleaseApk
        // 用 core 里的 ReleaseApkCheckCli 检查签好名的 APK：解压每个条目找构建机痕迹（运行时读到的用户目录、用户名、
        // git 邮箱，以及 /Users/、/home/）；用 aapt2 读包里清单申请的权限；用 apksigner 验签并核对证书 SHA-256。
        // 证书指纹的期望值来自本机 ~/.gradle/gradle.properties 的 tally.cert.sha256，不进仓库；没配就失败。
        val apkDir = variant.artifacts.get(SingleArtifact.APK)
        val apkLoader = variant.artifacts.getBuiltArtifactsLoader()
        val buildToolsDir = androidComponents.sdkComponents.sdkDirectory.map { it.dir("build-tools/${android.buildToolsVersion}") }
        val expectedCert = providers.gradleProperty("tally.cert.sha256")
        tasks.register<JavaExec>("verifyReleaseApk") {
            group = "verification"
            description = "检查签好名的发布包：没有构建机路径/用户名/邮箱、没有禁用权限、签名证书正确"
            dependsOn("assembleRelease")
            classpath = manifestChecker
            mainClass.set("app.tally.core.safety.ReleaseApkCheckCli")
            inputs.dir(apkDir)
            outputs.upToDateWhen { false }
            argumentProviders.add(CommandLineArgumentProvider {
                val apk = apkLoader.load(apkDir.get())?.elements?.singleOrNull()?.outputFile
                    ?: throw GradleException("找不到发布版 APK（${apkDir.get().asFile}）")
                val tools = buildToolsDir.get().asFile
                listOf("--apk", apk, "--aapt2", tools.resolve("aapt2").path, "--apksigner", tools.resolve("apksigner").path) +
                    expectedCert.orNull.let { if (it == null) emptyList() else listOf("--expected-cert", it) }
            })
        }
    }
}

// Robolectric 用自己的类加载器加载应用代码，JaCoCo 默认不统计这类代码，这里打开。
tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}
