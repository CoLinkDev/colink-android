package com.colink.android.util

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNotesLocaleTest {

    private val sectioned = """
        ### Fixes

        - Fixed a crash.

        <details>
        <summary>简体中文/日本語/한국어/繁體中文/Deutsch/Español/Русский</summary>

        ## 简体中文

        ### 修复

        - 修复了崩溃。

        ## 日本語

        ### 修正

        - クラッシュを修正しました。

        ## 繁體中文

        ### 修復

        - 修復了當機。

        </details>
    """.trimIndent()

    @Test
    fun picksSectionForLocale() {
        assertEquals("### 修复\n\n- 修复了崩溃。", localizeReleaseNotes(sectioned, Locale.SIMPLIFIED_CHINESE))
        assertEquals("### 修正\n\n- クラッシュを修正しました。", localizeReleaseNotes(sectioned, Locale.JAPANESE))
        assertEquals("### 修復\n\n- 修復了當機。", localizeReleaseNotes(sectioned, Locale.TRADITIONAL_CHINESE))
        assertEquals("### 修復\n\n- 修復了當機。", localizeReleaseNotes(sectioned, Locale.forLanguageTag("zh-Hant")))
    }

    @Test
    fun fallsBackToEnglish() {
        assertEquals("### Fixes\n\n- Fixed a crash.", localizeReleaseNotes(sectioned, Locale.ENGLISH))
        assertEquals("### Fixes\n\n- Fixed a crash.", localizeReleaseNotes(sectioned, Locale.KOREAN))
        assertEquals("### Fixes\n\n- Fixed a crash.", localizeReleaseNotes(sectioned, Locale.FRENCH))
    }

    @Test
    fun supportsOneLanguagePerDetailsBlock() {
        val notes = """
            - English item.

            <details>
            <summary>简体中文</summary>

            - 中文条目。

            </details>
        """.trimIndent()
        assertEquals("- 中文条目。", localizeReleaseNotes(notes, Locale.SIMPLIFIED_CHINESE))
        assertEquals("- English item.", localizeReleaseNotes(notes, Locale.GERMAN))
    }

    @Test
    fun keepsNotesWithoutTranslations() {
        val notes = "**Full Changelog**: https://example.com/compare/v1.0.0...v1.0.1"
        assertEquals(notes, localizeReleaseNotes(notes, Locale.SIMPLIFIED_CHINESE))
    }
}
