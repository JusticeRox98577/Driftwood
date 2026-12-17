package org.oceanlive.nova.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.car.CarControls
import org.oceanlive.nova.car.Glass

class CarTouchTest {
    @Test fun tapsLandOnTheRightWindow() {
        assertEquals(Glass.FRONT, glassAt(Offset(850f, 140f)))
        assertEquals(Glass.REAR, glassAt(Offset(520f, 110f)))
        assertEquals(Glass.QUARTER, glassAt(Offset(330f, 115f)))
        assertEquals(Glass.TAILGATE, glassAt(Offset(215f, 150f)))
        // a wheel and the bodywork aren't windows
        assertNull(glassAt(Offset(345f, 395f)))
        assertNull(glassAt(Offset(700f, 300f)))
    }

    @Test fun californiaModeAndCarReports() {
        CarControls.california(true)
        assert(CarControls.californiaOn)
        CarControls.toggle(Glass.FRONT)
        assert(!CarControls.californiaOn)
        // the car's own report wins over the request
        val shown = CarControls.shown(CarControls.windows.value, mapOf("win_fl" to 0.5))
        assertEquals(.5f, shown.getValue(Glass.FRONT), 1e-6f)
        assertEquals(1f, shown.getValue(Glass.REAR), 1e-6f)
        CarControls.california(false)
    }
}
