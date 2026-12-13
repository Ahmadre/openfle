plugins {
    id("openfle.java-conventions")
    id("openfle.publishing")
}

description = "OpenFLE for OpenBao: wraps data keys with OpenBao Transit, without Spring"

dependencies {
    api(project(":openfle-core"))
    bootPlatform(platform("org.springframework.boot:spring-boot-dependencies:${project.extra["bootVersion"]}"))
    implementation("tools.jackson.core:jackson-databind")

    testImplementation(platform(libs.testcontainers.bom))
    testImplementation("org.testcontainers:testcontainers")
}
