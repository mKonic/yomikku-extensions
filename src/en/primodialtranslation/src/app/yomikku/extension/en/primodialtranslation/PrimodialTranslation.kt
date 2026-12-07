package app.yomikku.extension.en.primodialtranslation

import app.yomikku.multisrc.lightnovelwp.LightNovelWP

class PrimodialTranslation : LightNovelWP("Primodial Translation", "https://primodialtranslation.com", "en", reverseChapters = true) {
    override val filtersResource = "filters.json"
}
