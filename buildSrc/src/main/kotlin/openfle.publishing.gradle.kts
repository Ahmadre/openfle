// Publishing rules for the modules that go to Maven Central.
import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar
import org.cyclonedx.gradle.CyclonedxDirectTask

plugins {
    id("com.vanniktech.maven.publish")
    id("org.cyclonedx.bom")
}

mavenPublishing {
    configure(JavaLibrary(javadocJar = JavadocJar.Javadoc(), sourcesJar = SourcesJar.Sources()))
    // Uploads to the Central Portal; the deployment is released there by hand.
    publishToMavenCentral()
    // Releases are signed. Local builds without a key stay unsigned unless -Popenfle.release asks for it.
    if (providers.gradleProperty("signingInMemoryKey").isPresent ||
        providers.gradleProperty("openfle.release").isPresent
    ) {
        signAllPublications()
    }
    coordinates(group.toString(), project.name, version.toString())
    pom {
        name = project.name
        description = provider { project.description }
        inceptionYear = "2026"
        url = "https://github.com/Ahmadre/openfle"
        licenses {
            license {
                name = "MIT License"
                url = "https://opensource.org/license/mit"
                distribution = "repo"
            }
        }
        developers {
            developer {
                id = "Ahmadre"
                name = "Rebar Ahmad"
                url = "https://github.com/Ahmadre"
            }
        }
        scm {
            url = "https://github.com/Ahmadre/openfle"
            connection = "scm:git:https://github.com/Ahmadre/openfle.git"
            developerConnection = "scm:git:ssh://git@github.com/Ahmadre/openfle.git"
        }
        issueManagement {
            system = "GitHub"
            url = "https://github.com/Ahmadre/openfle/issues"
        }
    }
}

// The POM names the versions the module was built against, not only the imported BOM.
publishing {
    publications.withType<MavenPublication>().configureEach {
        versionMapping {
            usage("java-api") { fromResolutionOf("runtimeClasspath") }
            usage("java-runtime") { fromResolutionResult() }
        }
    }
}

// One CycloneDX SBOM per module, with what the module needs at runtime.
tasks.named<CyclonedxDirectTask>("cyclonedxDirectBom") {
    includeConfigs = listOf("runtimeClasspath")
}
