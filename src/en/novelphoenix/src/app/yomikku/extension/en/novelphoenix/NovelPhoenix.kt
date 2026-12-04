package app.yomikku.extension.en.novelphoenix

import app.yomikku.multisrc.novelfire.NovelFire

class NovelPhoenix : NovelFire("Novel Phoenix", "https://novelphoenix.com", "en", advSearchV2 = true) {
    override val filtersResource = "filters.json"
}
