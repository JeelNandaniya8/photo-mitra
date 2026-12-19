buildscript {
    repositories { google(); mavenCentral() }
    dependencies {
        // AGP's documented higher-KGP override. 2.4.21 supports AGP 9.2 / Gradle 9.4.1
        // and reads Firebase Auth 25's Kotlin 2.4 metadata without bypassing validation.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    kotlin("jvm") version "2.4.21" apply false
    id("com.android.application") version "9.2.0" apply false
}
