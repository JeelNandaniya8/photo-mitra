plugins {
    kotlin("jvm")
    application
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.bouncycastle.provider)
    testImplementation("junit:junit:4.13.2")
}

application {
    mainClass.set("org.jeelunbound.photofriends.attestation.VerifyDeviceMainKt")
}

// Supplies the test-only certificate generator to the local Firebase journey.
tasks.register("attestationFixtureClasspath") {
    dependsOn(tasks.testClasses)
    val fixtureClasspath = sourceSets.test.get().runtimeClasspath
    doLast { println("FIXTURE_CP=${fixtureClasspath.asPath}") }
}
