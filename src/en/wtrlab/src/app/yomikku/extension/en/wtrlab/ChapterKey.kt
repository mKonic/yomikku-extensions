package app.yomikku.extension.en.wtrlab

/**
 * The AES key of encrypted chapters, if [script] is the one of the site's scripts that decrypts them. The key is a
 * literal passed to a TextEncoder, either new or kept in a variable, of which the site uses the first 32 characters.
 */
internal fun findChapterKey(script: String): String? =
    if ("AES-GCM" in script) KEY.find(script)?.groupValues?.get(1) else null

private val KEY = Regex("""\.encode\("([^"\\]{32})[^"\\]*"""")
