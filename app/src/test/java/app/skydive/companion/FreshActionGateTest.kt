package app.skydive.companion

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FreshActionGateTest {
    private val gate = FreshActionGate()

    @Test fun requiresANewPictureAndRejectsOldCoordinatesAfterFocusChanges() {
        assertNotNull(gate.reject("computer.move", 1, 0, null, 1200, 1200, 1000, 990))
        assertNotNull(gate.reject("computer.click", 1, 9, 230, 1200, 1201, 1000, 1170))
        assertNotNull(gate.reject("computer.drag", 1, 0, null, 990, 1200, 1000, 1170))
        assertNull(gate.reject("computer.move", 1, 10, 100, 1200, 1200, 1000, 1170))
    }

    @Test fun staleAgeIncludesTimeAlreadySpentInTheQueue() {
        assertNotNull(gate.reject("computer.drag", 2, 7, 2920, 5000, 5090))
        assertNull(gate.reject("computer.drag", 2, 7, 2920, 5000, 5080))
        assertNotNull(gate.reject("computer.move", 2, 0, null, 5000, 6801))
    }

    @Test fun releaseAndStopAreNeverBlockedByAFocusChange() {
        gate.invalidatePosition()
        for (type in listOf("computer.release", "computer.stop", "computer.hangup")) {
            assertNull(gate.reject(type, 1, 1, 6000, 10_000, 13_000, 11_000, 9900))
        }
    }

    @Test fun repeatedClickNeedsAFrameThatReflectsThePreviousClick() {
        gate.done("computer.click", 5, 100, 1000)
        assertNotNull(gate.reject("computer.click", 5, 101, 850, 1500, 1500))
        assertNotNull(gate.checkFrameProgress("computer.click", 5, null, 1500, 980))
        assertNull(gate.checkFrameProgress("computer.click", 5, null, 1500, 1200))
        assertNull(gate.reject("computer.click", 5, 100, 400, 1100, 1100))
    }
}
