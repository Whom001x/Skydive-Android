package app.skydive.companion

/** Bounded response to sender queue growth. Runs only on the main thread. */
internal class VideoAdmission {
    companion object {
        const val DEFAULT_CAP = 30
        val frameCaps = listOf(8, 15, DEFAULT_CAP)

        fun normalizeCap(value: Int): Int = if (value in frameCaps) value else DEFAULT_CAP
    }

    data class Budget(val fps: Int, val bps: Int)
    var level = 0
        private set
    var delayMs = -1
        private set
    var packets = 0L
        private set
    private var lastCount = -1L
    private var lastDelay = 0.0
    private var lastId = ""
    private var clear = 0
    private var noProgress = 0
    private var lastEncoded = -1L
    private var lastAvailableBps = -1L
    private var lastLossBp = -1

    fun budget(cap: Int): Budget {
        val fast = cap == 30
        return when (level) {
            3 -> Budget(5, 180_000)
            2 -> Budget(8, 275_000)
            1 -> Budget(minOf(cap, if (fast) 15 else 10), 400_000)
            else -> Budget(cap, if (fast) 650_000 else 545_000)
        }
    }

    /**
     * Sender bitrate cap that lowers FPS on transient keyframe bursts without
     * choking the WebRTC pacer when the link has no observed loss.
     */
    fun senderBitrateBps(cap: Int): Int {
        val base = budget(cap).bps
        if (level == 0 || lastLossBp > 0) return base
        val healthyCap = if (cap == 30) 650_000 else 545_000
        if (lastAvailableBps >= 600_000L) return maxOf(base, healthyCap)
        if (lastLossBp < 0 && lastAvailableBps == 300_000L) return maxOf(base, 400_000)
        if (delayMs >= 120 && packets > 0) return maxOf(base, 400_000)
        return base
    }

    /** Commit a fresh counter baseline after renegotiation or statistics reset. */
    fun sample(
        id: String,
        count: Long,
        delaySeconds: Double,
        encoded: Long,
        availableBps: Long,
        lossBp: Int = -1
    ): Boolean {
        if (!delaySeconds.isFinite() || count < 0 || delaySeconds < 0) return false
        val reset = lastCount < 0 || id != lastId || count < lastCount || delaySeconds < lastDelay
        packets = if (reset) 0 else count - lastCount
        delayMs = if (packets > 0) ((delaySeconds - lastDelay) * 1000 / packets).toInt() else -1
        val producing = encoded > lastEncoded && lastEncoded >= 0
        lastId = id
        lastCount = count
        lastDelay = delaySeconds
        lastEncoded = encoded
        lastAvailableBps = availableBps
        lastLossBp = lossBp
        if (reset) {
            clear = 0
            noProgress = 0
            return false
        }
        // No frames on an idle screen is normal. Only back off for stalled active video.
        noProgress = if (packets == 0L && producing) noProgress + 1 else 0
        val needed = when {
            delayMs >= 240 || noProgress >= 3 -> 3
            delayMs >= 120 || noProgress >= 2 -> 2
            delayMs >= 60 -> 1
            else -> 0
        }
        // Ignore WebRTC's initial 300 kbps probe before any RTCP report confirms real capacity.
        val effectiveBps = if (lossBp < 0 && availableBps == 300_000L) -1L else availableBps
        val bandwidthLevel = when (effectiveBps) {
            in 1L..220_000L -> 3
            in 220_001L..340_000L -> 2
            in 340_001L..480_000L -> 1
            else -> 0
        }
        val required = maxOf(needed, bandwidthLevel)
        val before = level
        if (required > level) {
            level = required
            clear = 0
        } else if (level > required && delayMs in 0..35) {
            if (++clear >= 4) {
                level--
                clear = 0
            }
        } else if (delayMs >= 0 || noProgress > 0) {
            clear = 0
        }
        return level != before
    }
}
