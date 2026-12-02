package com.fable.browser.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativeDocumentViewerTest {
    @Test
    fun `classifies pdf video image text and leaves html or apk for browser and os`() {
        assertEquals(ViewerDocKind.PDF, NativeDocumentViewerState.classifyKind("manual.pdf", "application/pdf"))
        assertEquals(ViewerDocKind.VIDEO, NativeDocumentViewerState.classifyKind("clip.mp4", "video/mp4"))
        assertEquals(ViewerDocKind.IMAGE, NativeDocumentViewerState.classifyKind("shot.webp", "image/webp"))
        assertEquals(ViewerDocKind.TEXT, NativeDocumentViewerState.classifyKind("notes.md", "text/markdown"))
        assertEquals(ViewerDocKind.TEXT, NativeDocumentViewerState.classifyKind("config.json", "application/json"))
        assertEquals(ViewerDocKind.TEXT, NativeDocumentViewerState.classifyKind("main.cpp", null))
        assertNull(NativeDocumentViewerState.classifyKind("index.html", "text/html"))
        assertNull(NativeDocumentViewerState.classifyKind("app.apk", "application/vnd.android.package-archive"))
    }
}
