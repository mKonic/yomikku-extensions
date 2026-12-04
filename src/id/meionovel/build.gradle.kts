plugins {
    id("yomikku.extension")
}

yomikku {
    name = "MeioNovel"
    className = ".MeioNovel"
    versionCode = 8
    source(name = "MeioNovel", lang = "id", baseUrl = "https://meionovels.com")
}

dependencies {
    implementation(project(":lib:lnfilters"))
}
