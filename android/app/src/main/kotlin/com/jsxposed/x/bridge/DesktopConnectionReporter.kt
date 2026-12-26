package com.jsxposed.x.bridge

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel

/** One reporter per service listener. Only the main thread touches Flutter. */
class DesktopConnectionReporter(private val sockets: () -> Int) {
    private var http = 0
    private var stopped = false
    private val expiry = object : Runnable {
        override fun run() {
            if (stopped) return
            activity.expire()
            scheduleExpiry()
        }
    }

    private fun scheduleExpiry() {
        main.removeCallbacks(expiry)
        activity.nextDelay()?.let { main.postDelayed(expiry, it) }
    }

    val activity: HttpActivity = HttpActivity(SystemClock::elapsedRealtime) { count ->
        main.post {
            if (!stopped) {
                http = count
                active = if (count > 0) this else null
                scheduleExpiry()
                publish(sockets(), http)
            }
        }
    }

    fun socketsChanged() {
        main.post { if (!stopped) publish(sockets(), http) }
    }

    // Service.onDestroy runs on main. Late worker events cannot resurrect counts.
    fun stop() {
        stopped = true
        if (active === this) active = null
        main.removeCallbacks(expiry)
        activity.close()
        publish(0, 0)
    }

    companion object {
        private val main = Handler(Looper.getMainLooper())
        private var owner: BinaryMessenger? = null
        private var channel: MethodChannel? = null
        private var counts = listOf(0, 0)
        private var active: DesktopConnectionReporter? = null

        // Handler uses uptime, while the ledger includes deep sleep.
        fun onResume() {
            active?.let {
                it.activity.expire()
                it.scheduleExpiry()
            }
        }

        private fun publish(ws: Int, http: Int) {
            val next = listOf(ws, http)
            if (counts == next) return
            counts = next
            channel?.invokeMethod("onConnectionCounts", counts)
        }

        fun attach(messenger: BinaryMessenger) {
            channel?.setMethodCallHandler(null)
            owner = messenger
            channel = MethodChannel(messenger, "com.jsxposed.xmcp/desktop_connection").apply {
                setMethodCallHandler { call, result ->
                    if (call.method == "getConnectionCounts") result.success(counts)
                    else result.notImplemented()
                }
            }
        }

        fun detach(messenger: BinaryMessenger) {
            if (owner !== messenger) return
            channel?.setMethodCallHandler(null)
            channel = null
            owner = null
        }
    }
}
