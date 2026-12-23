package com.colink.android.util

import java.util.Locale

/**
 * Release notes put English first and the other languages inside `<details>` blocks,
 * either one `## <language>` section per language or one language per block named by `<summary>`.
 * Returns the part for [locale], falling back to English and then to the full text.
 */
fun localizeReleaseNotes(markdown: String, locale: Locale): String {
    val detailsStart = markdown.indexOf(DETAILS_OPEN, ignoreCase = true)
    if (detailsStart < 0) {
        return markdown.trim()
    }
    val english = markdown.substring(0, detailsStart).trim()
    val fallback = english.ifEmpty { markdown.trim() }
    val target = releaseNotesLanguage(locale) ?: return fallback
    return releaseNotesSections(markdown.substring(detailsStart))[target]
        ?.takeIf { it.isNotBlank() }
        ?: fallback
}

private const val DETAILS_OPEN = "<details>"
private const val DETAILS_CLOSE = "</details>"

private val SUMMARY_REGEX = Regex("<summary>(.*?)</summary>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val HEADING_REGEX = Regex("^##\\s+(.+?)\\s*$", RegexOption.MULTILINE)

private val LANGUAGE_HEADINGS = mapOf(
    "简体中文" to "zh-CN",
    "日本語" to "ja",
    "한국어" to "ko",
    "繁體中文" to "zh-TW",
    "Deutsch" to "de",
    "Español" to "es",
    "Русский" to "ru",
)

private fun releaseNotesLanguage(locale: Locale): String? =
    when (locale.language) {
        "zh" -> if (
            locale.script.equals("Hant", ignoreCase = true) ||
            locale.country.uppercase() in setOf("TW", "HK", "MO")
        ) {
            "zh-TW"
        } else {
            "zh-CN"
        }
        "ja", "ko", "de", "es", "ru" -> locale.language
        else -> null
    }

private fun releaseNotesSections(detailsPart: String): Map<String, String> {
    val sections = mutableMapOf<String, String>()
    var offset = 0
    while (true) {
        val start = detailsPart.indexOf(DETAILS_OPEN, offset, ignoreCase = true)
        if (start < 0) break
        val end = detailsPart.indexOf(DETAILS_CLOSE, start, ignoreCase = true)
            .takeIf { it >= 0 } ?: detailsPart.length
        var block = detailsPart.substring(start + DETAILS_OPEN.length, end)
        offset = (end + DETAILS_CLOSE.length).coerceAtMost(detailsPart.length)

        val summary = SUMMARY_REGEX.find(block)
        val summaryText = summary?.groupValues?.get(1)?.trim().orEmpty()
        if (summary != null) {
            block = block.removeRange(summary.range)
        }
        val headings = HEADING_REGEX.findAll(block).filter { it.groupValues[1] in LANGUAGE_HEADINGS }.toList()
        if (headings.isEmpty()) {
            LANGUAGE_HEADINGS[summaryText]?.let { sections.putIfAbsent(it, block.trim()) }
            continue
        }
        headings.forEachIndexed { index, heading ->
            val bodyEnd = headings.getOrNull(index + 1)?.range?.first ?: block.length
            val body = block.substring(heading.range.last + 1, bodyEnd).trim()
            sections.putIfAbsent(LANGUAGE_HEADINGS.getValue(heading.groupValues[1]), body)
        }
    }
    return sections
}
