plugins {
    id("openfle.java-conventions")
}

description = "OpenFLE for Spring Data MongoDB: annotation, converters, key store, migration and key rotation"

dependencies {
    api(project(":openfle-core"))
    implementation(platform("org.springframework.boot:spring-boot-dependencies:${project.extra["bootVersion"]}"))
    api("org.springframework.data:spring-data-mongodb")
    api("org.mongodb:mongodb-driver-sync")

    testImplementation(platform(libs.testcontainers.bom))
    testImplementation("org.testcontainers:testcontainers-mongodb")
}
