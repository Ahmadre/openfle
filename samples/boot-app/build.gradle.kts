plugins {
    id("openfle.java-conventions")
}

description = "OpenFLE sample: a Spring Boot application with one encrypted field (not published)"

dependencies {
    implementation(project(":openfle-spring-boot-starter"))
    implementation(project(":openfle-openbao"))
    bootPlatform(platform("org.springframework.boot:spring-boot-dependencies:${project.extra["bootVersion"]}"))
    implementation("org.springframework.boot:spring-boot-starter-data-mongodb")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation("org.testcontainers:testcontainers-mongodb")
    testImplementation("org.testcontainers:testcontainers")
}
