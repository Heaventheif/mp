// CI only: copied to ~/.gradle/init.d/ by the workflows.
// Maven Central rate-limits shared GitHub runner IPs (HTTP 429), so ask Google's
// Maven Central mirror first. The project's own repositories stay as fallback, and
// gradle/verification-metadata.xml still checks every downloaded file.
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

beforeSettings {
    pluginManagement.repositories.maven { url = uri(centralMirror) }
    dependencyResolutionManagement.repositories.maven { url = uri(centralMirror) }
}

// Robolectric downloads its Android jars itself, while the tests are running.
allprojects {
    tasks.withType<Test>().configureEach {
        systemProperty("robolectric.dependency.repo.url", centralMirror)
        systemProperty("robolectric.dependency.repo.id", "central-mirror")
    }
}
