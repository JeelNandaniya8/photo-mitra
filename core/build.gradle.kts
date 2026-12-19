plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // Already present through web3j. Use the lightweight RFC 9180 API directly.
    implementation(libs.bouncycastle.provider)
    // 4.12.3's published metadata supports Java 17; 4.14.0 requires Java 21.
    implementation("org.web3j:crypto:4.12.3") {
        // This module verifies message signatures, without blob transactions or their native stack.
        exclude(group = "io.consensys.protocols", module = "jc-kzg-4844")
        exclude(group = "io.consensys.tuweni")
    }
    testImplementation("junit:junit:4.13.2")
}
