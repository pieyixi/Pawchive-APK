package pw.pawchive.app

import android.app.Activity
import android.os.*
import android.view.FrameMetrics
import android.view.Window
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/** Shell entry avoids this phone's restriction on apps starting activities in the background. */
@RunWith(AndroidJUnit4::class)
class LibraryEntryPerformanceTest {
    @Test fun existingLibrariesEnterWithoutWaitingForCovers() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val config = Configurator.getInstance()
        val previousIdle = config.waitForIdleTimeout
        config.waitForIdleTimeout = 0
        val samples = Collections.synchronizedList(mutableListOf<LongArray>())
        val recording = AtomicBoolean(false)
        val worker = HandlerThread("library-frame-measurement").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            if (recording.get()) samples.add(longArrayOf(metrics.getMetric(FrameMetrics.TOTAL_DURATION),
                if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else 16_666_667L))
        }
        var activity: Activity? = null
        fun waitText(label: String): androidx.test.uiautomator.UiObject2 {
            val until = SystemClock.elapsedRealtime() + 15000
            while (SystemClock.elapsedRealtime() < until) {
                device.findObject(By.text(label))?.let { return it }
                Thread.sleep(30)
            }
            error("Missing page control: $label")
        }
        val results = JSONArray()
        try {
            device.executeShellCommand("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n pw.pawchive.app/.MainActivity")
            waitText("我的").click()
            waitText("更多服务")
            instrumentation.runOnMainSync {
                activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).first()
                activity!!.window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper))
            }
            repeat(2) { pass ->
                listOf("下载管理" to "下载管理", "历史记录" to "浏览历史", "稍后再看" to "稍后再看").forEach { (label, title) ->
                    samples.clear()
                    recording.set(true)
                    val started = SystemClock.elapsedRealtimeNanos()
                    waitText(label).click()
                    waitText(title)
                    // Download and later share the shortcut label; wait for the destination's back control too.
                    val until = SystemClock.elapsedRealtime() + 10000
                    while (device.findObject(By.desc("返回")) == null && SystemClock.elapsedRealtime() < until) Thread.sleep(20)
                    assertNotNull(device.findObject(By.desc("返回")))
                    val entryMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                    Thread.sleep(350)
                    recording.set(false)
                    val frames = synchronized(samples) { samples.toList() }
                    val times = frames.map { it[0] / 1_000_000.0 }.sorted()
                    results.put(JSONObject().put("page", title).put("pass", pass).put("automationVisibleMs", entryMs)
                        .put("frames", frames.size).put("overDeadline", frames.count { it[1] > 0 && it[0] > it[1] })
                        .put("p95FrameMs", times.getOrElse(((times.size - 1) * .95).toInt().coerceAtLeast(0)) { 0.0 }))
                    device.findObject(By.desc("返回")).click()
                    waitText("更多服务")
                    Thread.sleep(250)
                }
            }
            File(instrumentation.targetContext.cacheDir, "library-entry-performance.json").writeText(results.toString(2))
            instrumentation.addResults(Bundle().apply { putString("entryFrameMeasurements", results.toString()) })
        } finally {
            recording.set(false)
            instrumentation.runOnMainSync { activity?.window?.removeOnFrameMetricsAvailableListener(listener) }
            worker.quitSafely()
            config.waitForIdleTimeout = previousIdle
        }
    }
}
