package com.adas.assistant.vision.vehicle

import com.adas.assistant.core.model.NormalizedPoint
import com.adas.assistant.core.model.NormalizedRect
import com.adas.assistant.core.model.PreviewScaleMode
import org.junit.Assert.assertEquals
import org.junit.Test

class CoordinateMapperTest {

    @Test
    fun `fit center maps 16_9 frame cleanly inside 20_9 canvas with horizontal letterbox`() {
        val box = NormalizedRect(left = 0f, top = 0f, right = 1f, bottom = 1f)
        val mapped = CoordinateMapper.mapNormalizedRect(
            normalized = box,
            sourceAspectRatio = 16f / 9f,
            canvasWidth = 2400f,
            canvasHeight = 1080f,
            scaleMode = PreviewScaleMode.FIT_CENTER
        )
        assertEquals(240f, mapped.left, 0.5f)
        assertEquals(0f, mapped.top, 0.5f)
        assertEquals(2160f, mapped.right, 0.5f)
        assertEquals(1080f, mapped.bottom, 0.5f)
    }

    @Test
    fun `fill center maps 16_9 frame cleanly across 20_9 canvas with vertical crop`() {
        val box = NormalizedRect(left = 0.5f, top = 0.5f, right = 1f, bottom = 1f)
        val mapped = CoordinateMapper.mapNormalizedRect(
            normalized = box,
            sourceAspectRatio = 16f / 9f,
            canvasWidth = 2400f,
            canvasHeight = 1080f,
            scaleMode = PreviewScaleMode.FILL_CENTER
        )
        assertEquals(1200f, mapped.left, 0.5f)
        assertEquals(540f, mapped.top, 0.5f)
        assertEquals(2400f, mapped.right, 0.5f)
        assertEquals(1215f, mapped.bottom, 0.5f)
    }

    @Test
    fun `explicit video viewport rect confines points inside letterboxed video area`() {
        val videoRect = NormalizedRect(left = 0.15f, top = 0.0f, right = 0.85f, bottom = 1.0f)
        val contentRect = CoordinateMapper.computeContentRect(
            sourceAspectRatio = 16f / 9f,
            canvasWidth = 2000f,
            canvasHeight = 1000f,
            scaleMode = PreviewScaleMode.FIT_CENTER,
            explicitNormalizedViewport = videoRect
        )
        // 0.15 * 2000 = 300; 0.85 * 2000 = 1700 (width = 1400)
        val leftEdge = CoordinateMapper.mapNormalizedPoint(NormalizedPoint(0f, 0.5f), contentRect)
        val rightEdge = CoordinateMapper.mapNormalizedPoint(NormalizedPoint(1f, 0.5f), contentRect)
        assertEquals(300f, leftEdge.x, 0.5f)
        assertEquals(1700f, rightEdge.x, 0.5f)
    }
}
