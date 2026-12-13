// Algorithm, value format and key management. No runtime dependency besides the JDK.
plugins {
    id("openfle.java-conventions")
    id("openfle.publishing")
    alias(libs.plugins.pitest)
}

description = "OpenFLE core: XAES-256-GCM, value format 1 and key handling, without Spring or MongoDB"

dependencies {
    // SHAKE-128 for the accumulated XAES-256-GCM test only; the module has no runtime dependency
    testImplementation(libs.bouncycastle.prov)
    testImplementation(libs.jqwik)
}

val vectorFile = rootProject.layout.projectDirectory.file("vectors/format-1.json").asFile.absolutePath

tasks.withType<Test>().configureEach {
    systemProperty("openfle.vectors", vectorFile)
}

// Mutation tests for the security-relevant code; at least 90 percent of the mutants must be killed.
pitest {
    pitestVersion.set(libs.versions.pitest.asProvider())
    junit5PluginVersion.set(libs.versions.pitest.junit5)
    targetClasses.set(
        listOf(
            "com.ahmadre.openfle.core.crypto.*",
            "com.ahmadre.openfle.core.format.*",
            "com.ahmadre.openfle.core.key.*",
            "com.ahmadre.openfle.core.FieldEncryptor",
        ),
    )
    targetTests.set(listOf("com.ahmadre.openfle.core.*"))
    excludedGroups.set(listOf("slow"))
    jvmArgs.set(listOf("-Dopenfle.vectors=$vectorFile"))
    mutationThreshold.set(90)
    threads.set(4)
    timestampedReports.set(false)
    outputFormats.set(listOf("HTML", "XML"))
}
