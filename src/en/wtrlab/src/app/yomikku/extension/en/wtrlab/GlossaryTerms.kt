package app.yomikku.extension.en.wtrlab

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * The text a glossary term is shown as, or null to leave its marker in the chapter.
 *
 * A term is `[English, Chinese, ...counts]`. The English is a string or a list of choices whose first is the one
 * shown, and a choice may list spellings, as in "Gojo Satoru / Satoru Gojo".
 */
internal fun glossaryText(term: JsonElement): String? {
    if (term !is JsonArray) return null
    val english = term.getOrNull(0).let { if (it is JsonArray) it.firstOrNull() else it }
    return english.text()?.substringBefore(" / ")?.trim() ?: term.getOrNull(1).text()
}

private fun JsonElement?.text(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
