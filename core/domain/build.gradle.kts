import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktlint)
    `jacoco`
}

dependencies {
    api(libs.serialization.json)
    api(libs.okhttp)
    testImplementation(libs.junit)
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

jacoco {
    toolVersion = "0.8.14"
}

tasks.withType<Test>().configureEach {
    // Jacoco .exec is not part of Test declared outputs -> never restore FROM-CACHE without exec.
    outputs.doNotCacheIf("Jacoco exec data is not part of declared task outputs", { true })
}

// The Gradle built-in jacoco plugin already registers jacocoTestReport for JVM Test tasks.
tasks.named<JacocoReport>("jacocoTestReport") {
    dependsOn(tasks.named("test"))
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(false)
    }
}

ktlint {
}
