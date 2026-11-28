plugins {
    id("yomikku.extension")
}

yomikku {
    name = "BaiLianTales"
    className = ".BaiLianTales"
    versionCode = 1
    source(name = "BaiLianTales", lang = "en", baseUrl = "https://bailiantales.com")
}

dependencies {
    implementation(project(":lib:lnfilters"))
}
