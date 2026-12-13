rootProject.name = "openfle"

include("openfle-core", "openfle-spring-data-mongodb", "openfle-openbao", "openfle-spring-boot-starter")

// A small application that uses the starter; it is built and tested, but never published.
include("samples:boot-app")
