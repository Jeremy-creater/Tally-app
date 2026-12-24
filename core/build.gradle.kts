// 纯 Kotlin 业务逻辑：不依赖安卓，电脑上直接测。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    jacoco
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.serialization.json)
    // 本地识别引擎只用接口编译；App 里由 onnxruntime-android 提供实现，电脑上测试用桌面版。
    compileOnly(libs.onnxruntime.desktop)
    testImplementation(libs.onnxruntime.desktop)
    testImplementation(libs.junit)
    testImplementation(libs.kotest.property)
}

// 样例 CSV：用假数据写一份导出样例，方便在 Excel / Numbers 里打开看列对不对。
// 运行：./gradlew :core:writeCsvSample → core/build/samples/tally-export-sample.csv
tasks.register<JavaExec>("writeCsvSample") {
    group = "export"
    description = "用假数据写一份样例 CSV 到 build/samples/tally-export-sample.csv"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.tally.core.export.CsvSampleCli")
    val target = layout.buildDirectory.file("samples/tally-export-sample.csv")
    outputs.file(target)
    argumentProviders.add(CommandLineArgumentProvider { listOf(target.get().asFile.path) })
}

// 手动核对识别效果：打印指定目录里每张图的识别结果（图里可能是真实账目，输出别放进仓库）。
// 运行：./gradlew :core:ocrDump -PocrDir=图片目录 [-PocrOut=输出文件]
tasks.register<JavaExec>("ocrDump") {
    group = "verification"
    description = "打印 -PocrDir 目录里每张图片的识别结果"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.tally.core.ocr.OcrDumpCli")
    val models = rootProject.file("app/src/main/assets/ocr")
    val dir = providers.gradleProperty("ocrDir")
    val out = providers.gradleProperty("ocrOut")
    argumentProviders.add(CommandLineArgumentProvider {
        val images = requireNotNull(dir.orNull) { "请用 -PocrDir=图片目录 指定要识别的目录" }
        listOfNotNull(models.path, rootProject.file(images).path, out.orNull)
    })
}
