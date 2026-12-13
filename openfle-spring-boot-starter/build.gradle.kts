plugins {
    id("openfle.java-conventions")
    id("openfle.publishing")
}

description = "OpenFLE Spring Boot starter: configures OpenFLE for Spring Data MongoDB automatically"

dependencies {
    api(project(":openfle-spring-data-mongodb"))
    bootPlatform(platform("org.springframework.boot:spring-boot-dependencies:${project.extra["bootVersion"]}"))
    api("org.springframework.boot:spring-boot-autoconfigure")
    // OpenBao Transit as key service, used only when the application adds openfle-openbao.
    compileOnly(project(":openfle-openbao"))
    // Health indicator and the masking of key values in actuator endpoints, used only when present.
    compileOnly("org.springframework.boot:spring-boot-health")
    compileOnly("org.springframework.boot:spring-boot-actuator")
    // Annotations on Boot's Health class; without them javac warns, and warnings fail the build.
    compileOnly("com.fasterxml.jackson.core:jackson-annotations")

    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    testImplementation("org.springframework.boot:spring-boot-starter-data-mongodb")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-health")
    testImplementation("org.springframework.boot:spring-boot-actuator")
    testImplementation("tools.jackson.core:jackson-databind")
    testImplementation(project(":openfle-openbao"))
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation("org.testcontainers:testcontainers-mongodb")
}

tasks.named<JavaCompile>("compileJava") {
    // The configuration processor looks only at @ConfigurationProperties; javac would warn that nothing claimed
    // the other annotations, and warnings fail the build.
    options.compilerArgs.add("-Xlint:-processing")
}
