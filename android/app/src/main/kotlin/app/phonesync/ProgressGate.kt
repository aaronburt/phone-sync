package app.phonesync

class ProgressGate(private val intervalMs: Long = 5_000) {
    private val sent = HashMap<String, Long>()

    fun allow(key: String, inProgress: Boolean, nowMs: Long): Boolean {
        if (!inProgress) {
            sent.remove(key)
            return true
        }
        val last = sent[key]
        if (last != null && nowMs - last < intervalMs) return false
        sent[key] = nowMs
        return true
    }

    fun forget(key: String) {
        sent.remove(key)
    }
}
