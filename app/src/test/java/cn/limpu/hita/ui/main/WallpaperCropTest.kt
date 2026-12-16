package cn.limpu.hita.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class WallpaperCropTest {
    @Test fun defaultFramingPreservesTheOldCenterCrop() {
        assertEquals(WallpaperCrop.Region(.375f, 0f, .25f, 1f), WallpaperCrop().region(2f, .5f))
        assertEquals(WallpaperCrop.Region(0f, .375f, 1f, .25f), WallpaperCrop().region(.5f, 2f))
    }

    @Test fun dragStopsAtEachEdgeAndCanImmediatelyReverseDirection() {
        val edge = WallpaperCrop().transform(1f, 1f, 2f, panX = 100f, panY = -100f)
        assertEquals(WallpaperCrop.Region(0f, .5f, .5f, .5f), edge.region(1f, 1f))
        val reverse = edge.transform(1f, 1f, 2f, panX = -.25f, panY = .25f)
        assertEquals(WallpaperCrop.Region(.125f, .375f, .5f, .5f), reverse.region(1f, 1f))
        assertEquals(WallpaperCrop(), reverse.transform(1f, 1f, .1f))
    }

    @Test fun pinchKeepsOffCenterFocusAndClampsZoom() {
        val crop = WallpaperCrop().transform(1f, 1f, 2f, focusX = .25f, focusY = .75f)
        assertEquals(WallpaperCrop.Region(.125f, .375f, .5f, .5f), crop.region(1f, 1f))
        assertEquals(WallpaperCrop.MAX_ZOOM, crop.transform(1f, 1f, 100f).zoom, 0f)
    }

    @Test fun invalidOrLegacySelectionFallsBackToCenteredOriginal() {
        val crop = WallpaperCrop(.2f, .4f, 3f)
        assertEquals(crop, WallpaperCrop.decode(crop.encode()))
        for (value in listOf(null, "bad", "0.5,0.5,NaN", "1.1,0.2,1", "0.5,0.5,0")) {
            assertEquals(WallpaperCrop(), WallpaperCrop.decode(value))
        }
    }
}
