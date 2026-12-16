plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("app.remotey.tvsim.MainKt")
}

dependencies {
    api(libs.okhttp)
    api(libs.okhttp.tls)
    api(libs.okhttp.mockwebserver)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
