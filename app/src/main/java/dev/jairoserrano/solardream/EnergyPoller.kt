package dev.jairoserrano.solardream

import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.jairoserrano.solardream.driver.InverterAutodetector
import dev.jairoserrano.solardream.driver.InverterDriver
import dev.jairoserrano.solardream.model.*
import dev.jairoserrano.solardream.ui.FlowState
import dev.jairoserrano.solardream.ui.FlowView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Callable
import dev.jairoserrano.solardream.driver.DeyeSolarmanDriver
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class EnergyPoller(
    private val host: String, private val view: FlowView,
    private val forcedDriverId: String = DtuSettings.TYPE_AUTO,
) {
    private val context = view.context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val ha = HomeAssistant.config(context)
    private val site = DtuSettings.site(context)
    private val city = DtuSettings.city(context)
    @Volatile private var active: ScheduledExecutorService? = null
    private var weatherJob: ScheduledExecutorService? = null

    @Synchronized fun start() {
        if (active != null) return
        val worker = Executors.newSingleThreadScheduledExecutor()
        active = worker
        val tracker = ConnectionTracker()
        val drivers = ConcurrentHashMap<String, InverterDriver>()
        val freshness = ConcurrentHashMap<String, Freshness>()
        val readers = Executors.newFixedThreadPool(4)
        val backfill = Executors.newSingleThreadExecutor()
        val hosts = runCatching { Plant.hosts(host) }.getOrDefault(emptyList())
        var sources = emptyList<SourceStatus>()
        var partial = false
        var stale = false
        val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        val calibration = if (site.pvScale == 1.0 && site.gridScale == 1.0 && site.batterySign == 1 && site.serials.isEmpty()) ""
            else ":${site.pvScale}:${site.gridScale}:${site.batterySign}:${site.serials}"
        val key = Plant.id(calibration + (if (ha?.solar.isNullOrEmpty()) "$host:$forcedDriverId" else "") + ha.toString())
        val timeline = lazy { synchronized(histories) {
            histories.getOrPut(key) { DailyTimelineTracker(File(context.filesDir, "history-$key.csv")) }
        } }
        val token = lazy { HomeAssistant.token(context, requireNotNull(ha)) }
        val history = java.util.concurrent.atomic.AtomicReference("")
        if (ha != null && ha.solar.isNotEmpty() && HomeAssistant.history(context)) {
            history.set("sync")
            backfill.execute {
                history.set(runCatching {
                    History.recover(requireNotNull(ha), token.value, site, timeline.value) { active === worker }.toString()
                }.getOrDefault("error"))
            }
        }
        fun direct(): EnergySnapshot {
            require(hosts.isNotEmpty())
            val old = ConcurrentHashMap.newKeySet<String>()
            val tasks = hosts.mapIndexed { index,address -> Callable {
                val driver = drivers.getOrPut(address) {
                    val detector = InverterAutodetector()
                    when (forcedDriverId) {
                        DtuSettings.TYPE_AUTO -> requireNotNull(detector.identify(address))
                        "DEYE", "DEYE_HYBRID" -> DeyeSolarmanDriver(serial = site.serials.getOrNull(index) ?: 0L,
                            hybrid = forcedDriverId == "DEYE_HYBRID")
                        "SUNSPEC" -> detector.getDriverById("SUNSPEC").also { check(it.probe(address)) }
                        else -> detector.getDriverById(forcedDriverId)
                    }
                }
                val sample = driver.readSnapshot(address)
                if (driver.id == "HOYMILES" && !freshness.getOrPut(address) { Freshness() }
                        .valid(sample.timestampSec, android.os.SystemClock.elapsedRealtime())) {
                    old.add(address)
                    throw StaleReading()
                }
                sample
            } }
            val results = readers.invokeAll(tasks, 12, TimeUnit.SECONDS).mapIndexed { i, f ->
                runCatching { f.get() }.onFailure { drivers.remove(hosts[i]) }.getOrNull()
            }
            sources = hosts.mapIndexed { i, name ->
                SourceStatus(name, results[i]?.let { site.calibrate(it).productionW }, name in old)
            }
            stale = old.isNotEmpty()
            val valid = results.filterNotNull()
            check(valid.isNotEmpty())
            partial = valid.size != results.size
            if (!partial) return Plant.combine(valid)
            return EnergySnapshot(valid.sumOf { it.productionW },0,null,0,System.currentTimeMillis()/1000,
                false, dailyAvailable = false)
        }
        worker.scheduleWithFixedDelay({
            try {
                val reading = try {
                    partial = false
                    stale = false
                    val value = site.calibrate(ha?.read(token.value, ::direct) ?: direct())
                    if (!ha?.solar.isNullOrEmpty()) sources = listOf(SourceStatus("Home Assistant", value.productionW))
                    value
                } catch (e: Exception) {
                    stale = stale || e is StaleReading
                    if (!ha?.solar.isNullOrEmpty()) sources = listOf(SourceStatus("Home Assistant",null,stale))
                    if (active === worker) Log.w("SolarDream", "Read failed: " + e.javaClass.simpleName)
                    null
                }
                if (active !== worker) return@scheduleWithFixedDelay
                val now = System.currentTimeMillis()
                if (reading != null) {
                    tracker.onSuccess(reading, now)
                    if (partial) timeline.value.breakInterval() else timeline.value.record(reading, now)
                } else {
                    tracker.onFailure()
                    timeline.value.breakInterval()
                    if (tracker.state().consecutiveFailures >= 3) drivers.clear()
                }
                val flow = FlowState.from(tracker.state().let { if (reading == null) it.copy(connected = false) else it }, Locale.getDefault(), timeline.value.getTimelineSeries(now)) {
                    formatter.format(Date(it))
                }.copy(sources = sources, partial = partial, stale = stale, recovery = history.get())
                main.post { if (active === worker) view.render(flow) }
            } catch (e: Exception) { Log.w("SolarDream", "Refresh failed: " + e.javaClass.simpleName) }
        }, 0, 4, TimeUnit.SECONDS)
        flush = {
            readers.shutdownNow()
            backfill.shutdownNow()
            if (timeline.isInitialized()) {
                timeline.value.breakInterval()
                storage.execute { timeline.value.persist() }
            }
        }
        city?.let { place ->
            weatherJob = Executors.newSingleThreadScheduledExecutor().also { job ->
                job.scheduleWithFixedDelay({
                    val weather = runCatching { WeatherSource.current(place) }.getOrNull()
                    main.post { if (active === worker) view.weather(weather) }
                }, 0, 15, TimeUnit.MINUTES)
            }
        }
    }

    private var flush: (() -> Unit)? = null
    @Synchronized fun stop() {
        val worker = active ?: return
        active = null
        worker.shutdownNow()
        weatherJob?.shutdownNow()
        weatherJob = null
        flush?.invoke()
        flush = null
    }

    private companion object {
        val storage = Executors.newSingleThreadExecutor()
        val histories = object : LinkedHashMap<String, DailyTimelineTracker>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DailyTimelineTracker>?) = size > 8
        }
    }
}
