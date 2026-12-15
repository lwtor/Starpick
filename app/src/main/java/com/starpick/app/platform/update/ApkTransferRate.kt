package com.starpick.app.platform.update

/** 1.1.1 只返回累计字节。由 UI 层测速度，不把续传起点或回退后的计数当作新增流量。 */
internal class ApkTransferRate(private val nowNanos: () -> Long = System::nanoTime) {
    private var previousBytes = -1L
    private var previousTime = 0L
    private var recentRate = 0L

    @Synchronized
    fun sample(bytes: Long): Long {
        val now = nowNanos()
        if (previousBytes < 0L || bytes < previousBytes) {
            recentRate = 0L
        } else {
            val elapsed = now - previousTime
            if (elapsed < 300_000_000L) return recentRate
            val measured = ((bytes - previousBytes) * 1_000_000_000.0 / elapsed).toLong()
            recentRate = if (recentRate == 0L || measured == 0L) measured else
                (recentRate * 0.7 + measured * 0.3).toLong()
        }
        previousTime = now
        previousBytes = bytes
        return recentRate
    }
}
