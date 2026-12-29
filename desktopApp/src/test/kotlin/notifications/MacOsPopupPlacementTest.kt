package notifications

import java.awt.Point
import java.awt.geom.Rectangle2D
import java.awt.geom.Point2D
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MacOsPopupPlacementTest {
    @Test
    fun popupUsesTheAnchorDisplayAndClampsOnNegativeXOrigin() {
        assertEquals(
            PopupPlacement(x = -890.0, y = 562.0, anchorFraction = 0.5f),
            popupPlacementBelowAnchor(
                anchor = Point2D.Double(-700.0, 889.0),
                visibleFrame = Rectangle2D.Double(-1440.0, 0.0, 1440.0, 870.0),
                width = 380.0,
                height = 300.0,
            ),
        )
    }

    @Test
    fun popupClampsToLeftEdgeOfNegativeOriginDisplay() {
        assertEquals(
            PopupPlacement(x = -1432.0, y = 562.0, anchorFraction = 0.005263158f),
            popupPlacementBelowAnchor(
                anchor = Point2D.Double(-1430.0, 889.0),
                visibleFrame = Rectangle2D.Double(-1440.0, 0.0, 1440.0, 870.0),
                width = 380.0,
                height = 300.0,
            ),
        )
    }

    @Test
    fun popupClampsToRightEdgeOfSelectedDisplay() {
        assertEquals(
            PopupPlacement(x = 2332.0, y = 562.0, anchorFraction = 0.96842104f),
            popupPlacementBelowAnchor(
                anchor = Point2D.Double(2700.0, 889.0),
                visibleFrame = Rectangle2D.Double(1440.0, 0.0, 1280.0, 870.0),
                width = 380.0,
                height = 300.0,
            ),
        )
    }

    @Test
    fun popupUsesLogicalPointsAndNegativeYOrigin() {
        assertEquals(
            PopupPlacement(x = 718.0, y = -298.5, anchorFraction = 0.5f),
            popupPlacementBelowAnchor(
                anchor = Point2D.Double(908.0, -8.0),
                visibleFrame = Rectangle2D.Double(0.0, -900.5, 1440.0, 850.0),
                width = 380.0,
                height = 240.0,
            ),
        )
    }

    @Test
    fun popupIsSuppressedWhenItDoesNotFitTheVisibleFrame() {
        assertNull(
            popupPlacementBelowAnchor(
                anchor = Point2D.Double(700.0, 889.0),
                visibleFrame = Rectangle2D.Double(0.0, 0.0, 1440.0, 870.0),
                width = 1425.0,
                height = 300.0,
            ),
        )
    }

    @Test
    fun composeTrayTopEdgeYConvertsBackToAppKitInsideTheAnchorScreen() {
        assertEquals(
            Point2D.Double(700.0, 886.0),
            composeTrayPositionToAppKitPoint(Point(700, 13), firstScreenFrameHeight = 900.0),
        )
        assertEquals(
            Point2D.Double(-1200.0, -231.0),
            composeTrayPositionToAppKitPoint(Point(-1200, 1130), firstScreenFrameHeight = 900.0),
        )
        assertNull(composeTrayPositionToAppKitPoint(Point(700, 13), firstScreenFrameHeight = Double.NaN))
    }

    @Test
    fun appKitPlacementConvertsToAwtTopLeftWithNegativeOriginAndFractionalPoints() {
        assertEquals(
            Point(-590, 46),
            appKitPopupPlacementToAwtLocation(
                placement = PopupPlacement(x = -590.4, y = 856.3, anchorFraction = 0.5f),
                primaryScreenHeight = 1080.25,
                popupHeight = 177.6,
            ),
        )
    }

    @Test
    fun appKitPlacementConversionRejectsInvalidScreenOrPopupDimensions() {
        val placement = PopupPlacement(x = 10.0, y = 20.0, anchorFraction = 0.5f)
        assertNull(appKitPopupPlacementToAwtLocation(placement, primaryScreenHeight = 0.0, popupHeight = 100.0))
        assertNull(appKitPopupPlacementToAwtLocation(placement, primaryScreenHeight = 900.0, popupHeight = Double.NaN))
    }
}
