plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// unit 车道：跑 core（纯 Kotlin）和 app（Robolectric）的全部电脑端测试，并合并出一份覆盖率报告。
// 界面代码（app.tally.ui）按规则只做“先红后绿”，不计入覆盖率门槛。
plugins.apply("jacoco")

val unitCoverage = tasks.register<JacocoReport>("unitCoverage") {
    group = "verification"
    description = "合并 core 和 app 的单元测试覆盖率（XML 给门禁读）"
    dependsOn(":core:test", ":app:testDebugUnitTest")
    val uiAndGenerated = listOf(
        "app/tally/ui/**", "app/tally/MainActivity*", "**/R.class", "**/R$*.class",
        "**/BuildConfig.*", "**/*_Impl*", "**/ComposableSingletons*",
    )
    executionData.setFrom(
        fileTree(rootDir) {
            include("core/build/jacoco/test.exec", "app/build/outputs/unit_test_code_coverage/**/*.exec")
        },
    )
    classDirectories.setFrom(
        fileTree("core/build/classes/kotlin/main"),
        fileTree("app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes") { exclude(uiAndGenerated) },
    )
    sourceDirectories.setFrom("core/src/main/kotlin", "app/src/main/java")
    reports {
        xml.required.set(true)
        xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/unit/unit.xml"))
        html.required.set(true)
        csv.required.set(false)
    }
}

// 测试数量汇总，格式 "Tests run: N, Failures: F, Errors: E, Skipped: S"，给 TDD 插件读。
// 某个测试任务失败时，它自己打印这一行（构建就停在那里）；全部通过时，由 unitLane 打印两边合计。
subprojects {
    tasks.withType<Test>().configureEach {
        val taskPath = path
        addTestListener(object : TestListener {
            override fun beforeSuite(suite: TestDescriptor) {}
            override fun beforeTest(testDescriptor: TestDescriptor) {}
            override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) {}
            override fun afterSuite(suite: TestDescriptor, result: TestResult) {
                if (suite.parent != null) return
                if (result.failedTestCount > 0) {
                    println("$taskPath Tests run: ${result.testCount}, Failures: ${result.failedTestCount}, Errors: 0, Skipped: ${result.skippedTestCount}")
                } else {
                    println("$taskPath: ${result.testCount} passed tests, ${result.skippedTestCount} skipped")
                }
            }
        })
    }
}

tasks.register("unitLane") {
    group = "verification"
    description = "unit 车道：全部电脑端测试 + 覆盖率报告"
    dependsOn(unitCoverage, ":app:verifyReleaseManifest")
    val resultDirs = listOf(
        layout.projectDirectory.dir("core/build/test-results/test"),
        layout.projectDirectory.dir("app/build/test-results/testDebugUnitTest"),
    )
    doLast {
        var tests = 0; var failures = 0; var errors = 0; var skipped = 0
        val attr = { s: String, name: String -> Regex("""\b$name="(\d+)"""").find(s)?.groupValues?.get(1)?.toInt() ?: 0 }
        resultDirs.flatMap { it.asFile.listFiles { f -> f.name.endsWith(".xml") }.orEmpty().toList() }.forEach { f ->
            val head = f.readText().substringAfter("<testsuite ", "").substringBefore('>')
            tests += attr(head, "tests"); failures += attr(head, "failures"); errors += attr(head, "errors"); skipped += attr(head, "skipped")
        }
        if (tests == 0) throw GradleException("unit 车道一个测试都没跑到：测试结果目录是空的")
        println("Tests run: $tests, Failures: $failures, Errors: $errors, Skipped: $skipped")
    }
}
