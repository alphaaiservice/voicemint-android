plugins {
    id("org.jetbrains.kotlin.jvm")
    `maven-publish`
}

kotlin {
    jvmToolchain(17)
}

java {
    withSourcesJar()
    // Bytecode Android (minSdk 24, D8 desugaring) consumes without fuss.
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    kotlinOptions.jvmTarget = "1.8"
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // The shared protocol vectors every mobile SDK tests against.
    systemProperty("vectors.dir", rootProject.file("protocol/test-vectors").absolutePath)
    testLogging {
        events("passed", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

publishing {
    publications {
        create<MavenPublication>("release") {
            artifactId = "voicemint-core"
            from(components["java"])
            pom {
                name.set("VoiceMint mobile protocol core")
                description.set("Live voice protocol, session state machine and PCM helpers for VoiceMint agents.")
                url.set("https://github.com/alphaaiservice/voicemint-android")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
                scm {
                    url.set("https://github.com/alphaaiservice/voicemint-android")
                }
            }
        }
    }
}
