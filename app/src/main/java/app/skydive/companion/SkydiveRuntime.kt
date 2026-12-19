package app.skydive.companion

import java.util.concurrent.CopyOnWriteArraySet

/** Bridges the activity-owned SkydiveClient with the floating overlay service. */
object SkydiveRuntime {
    @Volatile var client: SkydiveClient? = null
    @Volatile var status: String = "idle"
        private set
    @Volatile var micMuted: Boolean = false
    var reply: String = ""
        private set
    var anchor: Pair<Int,Int>? = null
        private set
    var revision=0
        private set
    internal fun publish(r:SkyReply) {
        if(reply==r.text && (r.pos==null || r.pos==anchor)) return
        reply=r.text
        anchor=r.pos
        revision++
        setStatus(status)
    }

    private val listeners = CopyOnWriteArraySet<(String) -> Unit>()

    fun bind(c: SkydiveClient?) {
        if (client !== c) setStatus("idle")
        client = c
    }

    fun submitText(text: String): Boolean {
        val c = client ?: return false
        return c.sendTypedInput(text)
    }

    fun toggleMic(): Boolean? {
        val c = client ?: return null
        val next = !micMuted
        return if (c.setMicMuted(next)) next else null
    }

    fun stopSession() {
        client?.close(true)
        setStatus("idle")
    }

    fun setStatus(value: String) {
        if(value=="idle" || value=="connecting") {reply="";anchor=null;revision++}
        status = value
        for (l in listeners) {
            try { l(value) } catch (_: Exception) {}
        }
    }

    fun addStatusListener(l: (String) -> Unit) { listeners.add(l) }
    fun removeStatusListener(l: (String) -> Unit) { listeners.remove(l) }
}
