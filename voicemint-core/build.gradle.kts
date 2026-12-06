import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("com.vanniktech.maven.publish")
}

kotlin {
    jvmToolchain(17)
}

java {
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

// Published as com.alphaaiservice.voicemint:voicemint-core (the artifact id is
// the module name). Shared POM fields and signing: root build.gradle.kts.
mavenPublishing {
    // Central requires a javadoc jar; an empty one is accepted.
    configure(KotlinJvm(javadocJar = JavadocJar.Empty(), sourcesJar = true))
    pom {
        name.set("VoiceMint mobile protocol core")
        description.set("Live voice protocol, session state machine and PCM helpers for VoiceMint agents.")
    }
}
