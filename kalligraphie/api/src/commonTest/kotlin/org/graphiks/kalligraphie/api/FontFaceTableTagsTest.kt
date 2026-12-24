package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals

class FontFaceTableTagsTest {
    private class StaticFace : FontFace {
        override val id: FontFaceId = FontFaceId(FontSourceId.Opaque("test", "0", "face"), 0)
        override val metadata: FontFaceMetadata = FontFaceMetadata("Test", "Regular", 1000, 10)
        override fun instantiate(descriptor: FontInstanceDescriptor): FontOperationResult<FontInstance> = error("not used")
    }

    @Test
    fun defaultIsAnEmptySet() {
        assertEquals(emptySet<String>(), StaticFace().tableTags())
    }
}
