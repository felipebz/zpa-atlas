plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.sonarqube)
    jacoco
}

val jacocoVersion = "0.8.15"

jacoco {
    toolVersion = jacocoVersion
}

sonar {
    properties {
        property("sonar.projectKey", "com.felipebz.zpa:zpa-atlas")
        property("sonar.projectName", "ZPA Atlas")
        // The scanner runs on the build's JDK instead of downloading its own.
        property("sonar.scanner.skipJreProvisioning", "true")
        // What the static analysis of a page cannot see: its links, labels and headings get their text from the message
        // catalog when it opens, and its theme script is one line on purpose.
        val pageRules = listOf("Web:S6827", "Web:S6850", "Web:S6853", "Web:InputWithoutLabelCheck", "javascript:S2486", "javascript:S2681")
        property("sonar.issue.ignore.multicriteria", pageRules.indices.joinToString(",") { "page$it" })
        pageRules.forEachIndexed { index, rule ->
            property("sonar.issue.ignore.multicriteria.page$index.ruleKey", rule)
            property("sonar.issue.ignore.multicriteria.page$index.resourceKey", "**/web/*.html")
        }
    }
}

allprojects {
    group = "com.felipebz.zpa"
    version = providers.gradleProperty("version").get()

    repositories {
        mavenLocal()
        mavenCentral()
        // Only for a zpaVersion that names a snapshot of zpa: a stable one comes from Maven Central.
        maven {
            setUrl("https://central.sonatype.com/repository/maven-snapshots/")
        }
    }

    // A snapshot of zpa is looked up again on every build, for the newest one; other dependencies stay cached.
    configurations.configureEach {
        resolutionStrategy.cacheChangingModulesFor(0, TimeUnit.SECONDS)
    }

    tasks.withType<Test>().configureEach {
        // sqlite-jdbc loads its native library: allowed explicitly, as JDK 24+ warns about it
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        // -Datlas.updateGolden=true rewrites the golden files instead of comparing with them.
        systemProperty("atlas.updateGolden", System.getProperty("atlas.updateGolden") ?: "false")
        systemProperty("atlas.fixture", rootDir.resolve("atlas-core/src/testFixtures/resources/fixture").absolutePath)
    }
}

val coverageXml = layout.buildDirectory.file("reports/coverage/coverage.xml")

subprojects {
    apply(plugin = "com.diffplug.spotless")
    apply(plugin = "jacoco")

    configure<JacocoPluginExtension> {
        toolVersion = jacocoVersion
    }

    configure<org.sonarqube.gradle.SonarExtension> {
        properties {
            property("sonar.coverage.jacoco.xmlReportPaths", coverageXml.get().asFile.path)
        }
    }

    configure<com.diffplug.gradle.spotless.SpotlessExtension> {
        kotlin {
            target("src/**/*.kt")
            val lines = rootProject.file("LICENSE_HEADER").readLines().filter { it.isNotBlank() }
            licenseHeader(lines.joinToString("", prefix = "//\n", postfix = "//\n\n") { "// $it\n" })
        }
    }
}

// One report over the tests of every module: the tests of a module also run the code of the modules it uses.
val coverageReport = tasks.register<JacocoReport>("coverageReport") {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Writes the coverage of all modules by all their unit tests."
    reports.xml.required.set(true)
    reports.xml.outputLocation.set(coverageXml)
}

subprojects {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        val main = extensions.getByType<SourceSetContainer>()["main"]
        coverageReport.configure {
            val test = tasks.named<Test>("test")
            dependsOn(test)
            executionData(test.get())
            sourceDirectories.from(main.allSource.srcDirs)
            classDirectories.from(main.output.classesDirs)
        }
    }
}

tasks.named("sonar") { dependsOn(coverageReport) }
