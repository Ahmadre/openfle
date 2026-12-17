// Shared build rules for every OpenFLE module.
plugins {
    `java-library`
}

val libs = the<VersionCatalogsExtension>().named("libs")

group = "com.ahmadre.openfle"

repositories {
    mavenCentral()
}

java {
    // Built with JDK 25, bytecode and API level of Java 17 (the minimum supported version).
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

/** Spring Boot BOM version: -PbootVersion overrides the default from the version catalog. */
val bootVersion: String = providers.gradleProperty("bootVersion")
    .orElse(libs.findVersion("spring-boot").get().requiredVersion)
    .get()
extra["bootVersion"] = bootVersion

/**
 * The Spring Boot BOM, for building and testing only. It feeds the classpaths but none of the published variants,
 * so the published module names plain versions and never pulls a consumer's Spring Boot up to ours.
 */
val bootPlatform: Configuration = configurations.create("bootPlatform") {
    isCanBeResolved = false
    isCanBeConsumed = false
}
listOf(
    "compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath", "annotationProcessor",
).forEach { name -> configurations.named(name) { extendsFrom(bootPlatform) } }

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.withType<Javadoc>().configureEach {
    options.encoding = "UTF-8"
    // The bundled web fonts are about 4 MB per javadoc jar; browsers fall back to their own fonts
    (options as StandardJavadocDocletOptions).addBooleanOption("-no-fonts", true)
}

// Javadoc errors show up in every build, not only when a release is packaged.
tasks.named("check") {
    dependsOn(tasks.named("javadoc"))
}

dependencies {
    testImplementation(platform(libs.findLibrary("junit-bom").get()))
    testImplementation(libs.findLibrary("junit-jupiter").get())
    testImplementation(libs.findLibrary("assertj-core").get())
    testRuntimeOnly(libs.findLibrary("junit-platform-launcher").get())
}

// Tests run on the JVM given by -PtestJava (CI: 17, 21, 25), by default on the build JDK.
val testJava = providers.gradleProperty("testJava").map { JavaLanguageVersion.of(it) }
tasks.withType<Test>().configureEach {
    if (testJava.isPresent) {
        javaLauncher = javaToolchains.launcherFor { languageVersion = testJava.get() }
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags("slow")
    }
}

tasks.register<Test>("slowTest") {
    description = "Runs the tests tagged slow."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("slow")
    }
}
