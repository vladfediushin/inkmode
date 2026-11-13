package app.inkmode

import app.inkmode.ui.licenceParts
import app.inkmode.ui.reflow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextCleanupTest {

    @Test
    fun licenceParagraphsAreJoined() {
        val text = "Copyright (c) 2020\r\n\r\nPermission is hereby granted,\nfree of charge, to any person\n  \nTHE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY\nOF ANY KIND.\n"
        assertEquals(
            "Copyright (c) 2020\n\nPermission is hereby granted, free of charge, to any person\n\nTHE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND.",
            reflow(text),
        )
    }

    @Test
    fun licenceHeadingsKeepTheirLines() {
        val text = "-----\nSIL OPEN FONT LICENSE Version 1.1\n-----\n\nPREAMBLE\nThe goals of the\nlicense are\n\n" +
            "THE FONT SOFTWARE IS PROVIDED \"AS IS\", WITHOUT\nWARRANTY OF ANY KIND."
        assertEquals(
            "-----\nSIL OPEN FONT LICENSE Version 1.1\n-----\n\nPREAMBLE\nThe goals of the license are\n\n" +
                "THE FONT SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND.",
            reflow(text),
        )
    }

    @Test
    fun licenceRulesBecomeDividers() {
        val text = reflow("Copyright 2017\n\n\n-----------------------------------------------------------\nSIL OPEN FONT LICENSE Version 1.1\n" +
            "-----------------------------------------------------------\n\nPREAMBLE\nThe goals")
        assertEquals(listOf("Copyright 2017", null, "SIL OPEN FONT LICENSE Version 1.1", null, "PREAMBLE\nThe goals"), licenceParts(text))
    }

    @Test
    fun logLeavesOutUrisPathsAndBookNames() {
        val text = """
            java.io.FileNotFoundException: /data/user/0/app.inkmode/files/books/3/source: open failed
            Opening content://com.android.providers.downloads.documents/document/msf%3A31 failed for Tolstoy_War.epub
            java.util.zip.ZipException: invalid entry
            	at app.inkmode.formats.Fb2Parser.parse(Fb2Parser.kt:40)
        """.trimIndent()
        val redacted = ErrorLog.redact(text)
        assertFalse("/data/" in redacted)
        assertFalse("content://" in redacted)
        assertFalse("Tolstoy" in redacted)
        assertTrue("<path>" in redacted && "<uri>" in redacted && "<file>.epub" in redacted)
        // What a report needs stays.
        assertTrue("java.util.zip.ZipException" in redacted)
        assertTrue("app.inkmode.formats.Fb2Parser.parse(Fb2Parser.kt:40)" in redacted)
    }
}
