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
    withJavadocJar()
    withSourcesJar()
}

/** Spring Boot BOM version: -PbootVersion overrides the default from the version catalog. */
val bootVersion: String = providers.gradleProperty("bootVersion")
    .orElse(libs.findVersion("spring-boot").get().requiredVersion)
    .get()
extra["bootVersion"] = bootVersion

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.withType<Javadoc>().configureEach {
    options.encoding = "UTF-8"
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

val slowTest by tasks.registering(Test::class) {
    description = "Runs the tests tagged slow."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("slow")
    }
}
