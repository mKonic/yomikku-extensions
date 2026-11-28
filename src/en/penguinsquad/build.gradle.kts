plugins {
    id("yomikku.extension")
}

yomikku {
    name = "Penguin Squad"
    className = ".PenguinSquad"
    versionCode = 1
    source(name = "Penguin Squad", lang = "en", baseUrl = "https://penguin-squad.com")
}

dependencies {
    implementation(project(":lib:lnfilters"))
}
