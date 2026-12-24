plugins {
    id("yomikku.extension")
}

yomikku {
    name = "WTR-LAB"
    className = ".WtrLab"
    versionCode = 5
    source(name = "WTR-LAB", lang = "en", baseUrl = "https://wtr-lab.com")
}

android.sourceSets.named("test") { kotlin.directories.add("test") }

dependencies {
    implementation(project(":lib:lnfilters"))
    testImplementation(libs.coroutines.core)
    testImplementation(libs.okhttp)
    testImplementation(libs.serialization.json)
    testImplementation("junit:junit:4.13.2")
}
