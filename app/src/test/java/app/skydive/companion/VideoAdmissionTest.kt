package app.skydive.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoAdmissionTest {
    @Test fun preservesSupportedSettingsAndDefaultsUnknownValuesToThirty() {
        assertEquals(listOf(8, 15, 30), VideoAdmission.frameCaps)
        for (cap in VideoAdmission.frameCaps) {
            assertEquals(cap, VideoAdmission.normalizeCap(cap))
        }
        for (invalid in listOf(-1, 0, 5, 10, 60)) {
            assertEquals(30, VideoAdmission.normalizeCap(invalid))
        }
    }

    @Test fun eightFpsRemainsTheCeilingDuringBackoffAndRecovery() {
        val state = VideoAdmission()
        state.sample("v", 0, 0.0, 0, 900_000)
        assertEquals(VideoAdmission.Budget(8, 545_000), state.budget(8))
        assertEquals(state.senderBitrateBps(15), state.senderBitrateBps(8))
        val bandwidth = listOf(450_000L, 300_000L, 200_000L)
        bandwidth.forEachIndexed { i, bps ->
            val n = i + 1L
            assertTrue(state.sample("v", n, 0.0, n, bps, 0))
            assertEquals(i + 1, state.level)
            assertEquals(if (state.level == 3) 5 else 8, state.budget(8).fps)
        }
        for (n in 4L..15L) {
            state.sample("v", n, 0.0, n, 900_000, 0)
            assertEquals(if (n < 7) 5 else 8, state.budget(8).fps)
        }
        assertEquals(0, state.level)
        assertEquals(8, state.budget(8).fps)
    }

    @Test fun adaptsToQueueGrowthAndRecoversOneStepAtATime() {
        val state = VideoAdmission()
        assertFalse(state.sample("v", 100, 0.0, 10, -1))
        assertTrue(state.sample("v", 110, 0.7, 11, -1))
        assertEquals(10, state.budget(15).fps)
        assertEquals(15, state.budget(30).fps)
        assertTrue(state.sample("v", 120, 2.2, 12, -1))
        assertEquals(8, state.budget(30).fps)
        assertTrue(state.sample("v", 130, 5.2, 13, -1))
        assertEquals(5, state.budget(15).fps)
        assertEquals(180_000, state.budget(30).bps)
        for (n in 1L..12L) {
            val changed = state.sample("v", 130+n, 5.2, 13+n, 900_000)
            assertEquals(n % 4L == 0L, changed)
            assertEquals(3 - (n / 4).toInt(), state.level)
        }
        assertEquals(15, state.budget(15).fps)
        assertEquals(30, state.budget(30).fps)
    }

    @Test fun bandwidthEstimateCanLimitTheRateBeforeQueueing() {
        val state = VideoAdmission()
        state.sample("v", 10, 0.0, 5, -1)
        assertTrue(state.sample("v", 12, 0.0, 6, 210_000))
        assertEquals(3, state.level)
        for (n in 1L..6L) state.sample("v", 12+n, 0.0, 6+n, 210_000)
        assertEquals(3, state.level)
    }

    @Test fun idleFramesDoNotCountAsAnActiveStall() {
        val state = VideoAdmission()
        repeat(7) { state.sample("v", 10, 0.1, 5, -1) }
        assertEquals(0, state.level)
        assertFalse(state.sample("v", 10, 0.1, 6, -1))
        assertTrue(state.sample("v", 10, 0.1, 7, -1))
        assertEquals(2, state.level)
        assertTrue(state.sample("v", 10, 0.1, 8, -1))
        assertEquals(3, state.level)
    }

    @Test fun counterResetsAndStreamChangesDiscardTheOldBaseline() {
        val state = VideoAdmission()
        state.sample("v", 100, 5.0, 50, -1)
        assertFalse(state.sample("v", 3, 0.1, 1, -1))
        assertEquals(-1, state.delayMs)
        assertFalse(state.sample("replacement", 80, 30.0, 40, -1))
        assertEquals(0L, state.packets)
        assertFalse(state.sample("replacement", 81, Double.NaN, 41, -1))
        assertFalse(state.sample("replacement", 82, 30.0, 42, -1))
        assertEquals(2L, state.packets)
        assertEquals(0, state.level)
    }

    @Test fun ignoresInitial300kProbeUntilRtcpConfirmsCapacity() {
        val state = VideoAdmission()
        assertFalse(state.sample("v", 10, 0.0, 1, 300_000, -1))
        assertFalse(state.sample("v", 22, 0.288, 4, 300_000, -1))
        assertEquals(0, state.level)
        assertEquals(545_000, state.senderBitrateBps(15))
        assertTrue(state.sample("v", 26, 0.288, 5, 300_000, 0))
        assertEquals(2, state.level)
        assertEquals(275_000, state.senderBitrateBps(15))
    }

    @Test fun keepsDrainBitrateOnZeroLossBurstAndDropsOnRealLoss() {
        val state = VideoAdmission()
        assertFalse(state.sample("v", 100, 0.0, 10, 1_200_000, 0))
        assertTrue(state.sample("v", 125, 4.775, 12, 1_200_000, 0))
        assertEquals(2, state.level)
        assertEquals(8, state.budget(15).fps)
        assertEquals(545_000, state.senderBitrateBps(15))
        assertEquals(650_000, state.senderBitrateBps(30))
        assertTrue(state.sample("v", 125, 4.775, 12, 1_200_000, 0) == false)
        assertEquals(545_000, state.senderBitrateBps(15))
        assertFalse(state.sample("v", 130, 5.9, 13, 1_200_000, 150))
        assertEquals(275_000, state.senderBitrateBps(15))
    }

    @Test fun startupProbeBurstUses400kDrainFloorEvenOnIdleTick() {
        val state = VideoAdmission()
        state.sample("v", 10, 0.0, 1, 300_000, -1)
        assertTrue(state.sample("v", 36, 6.76, 4, 300_000, -1))
        assertEquals(3, state.level)
        assertEquals(400_000, state.senderBitrateBps(15))
        state.sample("v", 36, 6.76, 4, 300_000, -1)
        assertEquals(400_000, state.senderBitrateBps(15))
    }
}
