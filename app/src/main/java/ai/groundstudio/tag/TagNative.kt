package ai.groundstudio.tag

object TagNative {
    @Volatile
    var loaded: Boolean = false
        private set

    init {
        loaded = try {
            System.loadLibrary("groundtag_jni")
            true
        } catch (_: Throwable) {
            false
        }
    }

    const val ZONE_IMMEDIATE = 0
    const val ZONE_NEAR = 1
    const val ZONE_ROOM = 2
    const val ZONE_FAR = 3
    const val ZONE_LOST = 4

    external fun resetAll()
    external fun resetSlot(slot: Int, txPower: Float)
    external fun onRssi(slot: Int, rssiDbm: Float, nowMs: Long, outEval: FloatArray)
    external fun tick(slot: Int, nowMs: Long, timeoutMs: Long, outEval: FloatArray)
}
