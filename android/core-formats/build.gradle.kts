plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core-model"))
    implementation(libs.jsoup)
    implementation(libs.juniversalchardet)
    testImplementation(libs.kotlin.test)
}

tasks.test {
    // Optional real-book smoke tests read books from this directory when it is set.
    System.getenv("READER_TEST_BOOKS")?.let { systemProperty("readerTestBooks", it) }
}
