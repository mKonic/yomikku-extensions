plugins {
    id("yomikku.extension")
}

yomikku {
    name = "WuxiaWorld.Site"
    className = ".WuxiaWorldSite"
    versionCode = 8
    source(name = "WuxiaWorld.Site", lang = "en", baseUrl = "https://wuxiaworld.site")
}

dependencies {
    implementation(project(":lib:lnfilters"))
}
