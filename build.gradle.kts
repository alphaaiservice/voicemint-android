import com.vanniktech.maven.publish.MavenPublishBaseExtension

plugins {
    id("com.android.library") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
    id("org.jetbrains.kotlin.jvm") version "1.9.24" apply false
    // Maven Central (Central Portal) publishing, signing, sources and javadoc
    // jars. 0.34.0 is the newest release that supports Gradle 8.7 / AGP 8.5 /
    // Kotlin 1.9 (0.35 needs Gradle 8.13, 0.36 needs Gradle 9).
    id("com.vanniktech.maven.publish") version "0.34.0" apply false
}

allprojects {
    group = "com.alphaaiservice.voicemint"
    // The release version lives in gradle.properties (VERSION_NAME); see RELEASING.md.
    version = providers.gradleProperty("VERSION_NAME").get()
}

// Maven Central metadata shared by voicemint-core and voicemint-android. Each
// module adds its own name and description.
subprojects {
    plugins.withId("com.vanniktech.maven.publish") {
        extensions.configure<MavenPublishBaseExtension> {
            // Credentials: mavenCentralUsername / mavenCentralPassword (a
            // Central Portal user token). Signing: signingInMemoryKey /
            // signingInMemoryKeyPassword. release.yml passes all four as
            // ORG_GRADLE_PROJECT_* environment variables.
            publishToMavenCentral()
            // Central requires signed artifacts. Sign whenever a key is given
            // (release.yml refuses to publish without one); a local
            // `publishToMavenLocal` without a key stays unsigned.
            if (providers.gradleProperty("signingInMemoryKey").isPresent) {
                signAllPublications()
            }
            pom {
                url.set("https://docs.voicemint.io")
                inceptionYear.set("2026")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                        distribution.set("repo")
                    }
                }
                developers {
                    developer {
                        id.set("alphaaiservice")
                        name.set("Alpha AI Service Pvt Ltd")
                        email.set("developers@alphaaiservice.com")
                        organization.set("Alpha AI Service Pvt Ltd")
                        organizationUrl.set("https://github.com/alphaaiservice")
                    }
                }
                scm {
                    url.set("https://github.com/alphaaiservice/voicemint-android")
                    connection.set("scm:git:https://github.com/alphaaiservice/voicemint-android.git")
                    developerConnection.set("scm:git:ssh://git@github.com/alphaaiservice/voicemint-android.git")
                }
                issueManagement {
                    system.set("GitHub")
                    url.set("https://github.com/alphaaiservice/voicemint-android/issues")
                }
            }
        }
    }
}
