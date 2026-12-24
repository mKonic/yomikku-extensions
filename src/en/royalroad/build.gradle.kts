plugins {
    id("yomikku.extension")
}

yomikku {
    name = "Royal Road"
    className = ".RoyalRoad"
    versionCode = 3
    source(name = "Royal Road", lang = "en", baseUrl = "https://www.royalroad.com")
}

android.sourceSets.named("test") { kotlin.directories.add("test") }

dependencies {
    implementation(project(":lib:anubis"))
    implementation(project(":lib:lnfilters"))
    testImplementation(libs.kotlin.stdlib)
    testImplementation(libs.jsoup)
    testImplementation("junit:junit:4.13.2")
}
