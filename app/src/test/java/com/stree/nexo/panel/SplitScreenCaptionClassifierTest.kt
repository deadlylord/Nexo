package com.stree.nexo.panel

import org.junit.Assert.assertEquals
import org.junit.Test

class SplitScreenCaptionClassifierTest {

    @Test
    fun detectsNativeMinimizeActions() {
        assertEquals(
            FreeformCaptionAction.MINIMIZE,
            classifyFreeformCaptionAction("com.android.systemui:id/minimize_window", null, null)
        )
        assertEquals(
            FreeformCaptionAction.MINIMIZE,
            classifyFreeformCaptionAction(null, "Minimizar", null)
        )
        assertEquals(
            FreeformCaptionAction.MINIMIZE,
            classifyFreeformCaptionAction(null, null, "Minimize window")
        )
        assertEquals(
            FreeformCaptionAction.MINIMIZE,
            classifyFreeformCaptionAction(null, "Burbuja", null)
        )
    }

    @Test
    fun detectsNativeCloseActions() {
        assertEquals(
            FreeformCaptionAction.CLOSE,
            classifyFreeformCaptionAction("com.android.systemui:id/close_window", null, null)
        )
        assertEquals(
            FreeformCaptionAction.CLOSE,
            classifyFreeformCaptionAction(null, "Cerrar", null)
        )
        assertEquals(
            FreeformCaptionAction.CLOSE,
            classifyFreeformCaptionAction(null, null, "Close window")
        )
    }

    @Test
    fun ignoresUnrelatedButtons() {
        assertEquals(
            FreeformCaptionAction.NONE,
            classifyFreeformCaptionAction("com.android.systemui:id/maximize_window", "Pantalla completa", null)
        )
        assertEquals(
            FreeformCaptionAction.NONE,
            classifyFreeformCaptionAction(null, "Enviar", "Send message")
        )
    }
}
