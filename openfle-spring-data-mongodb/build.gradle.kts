plugins {
    id("openfle.java-conventions")
    id("openfle.publishing")
}

description = "OpenFLE for Spring Data MongoDB: annotation, converters, key store, migration and key rotation"

dependencies {
    api(project(":openfle-core"))
    bootPlatform(platform("org.springframework.boot:spring-boot-dependencies:${project.extra["bootVersion"]}"))
    api("org.springframework.data:spring-data-mongodb")
    api("org.mongodb:mongodb-driver-sync")

    testImplementation("org.springframework.boot:spring-boot-starter-data-mongodb")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation("org.testcontainers:testcontainers-mongodb")
}
