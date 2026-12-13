plugins {
    id("openfle.java-conventions")
}

description = "OpenFLE Spring Boot starter: configures OpenFLE for Spring Data MongoDB automatically"

dependencies {
    api(project(":openfle-spring-data-mongodb"))
    implementation(platform("org.springframework.boot:spring-boot-dependencies:${project.extra["bootVersion"]}"))
}
