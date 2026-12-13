// Algorithm, value format and key management. No runtime dependency besides the JDK.
plugins {
    id("openfle.java-conventions")
}

description = "OpenFLE core: XAES-256-GCM, value format 1 and key handling, without Spring or MongoDB"

dependencies {
    // SHAKE-128 for the accumulated XAES-256-GCM test only; the module has no runtime dependency
    testImplementation(libs.bouncycastle.prov)
}
