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
    private val sue = SueLink.session(context)
    private val site = DtuSettings.site(context)
    private val city = DtuSettings.city(context)
    @Volatile private var active: ScheduledExecutorService? = null
    private var weatherJob: ScheduledExecutorService? = null
    private var sueHistoryJob: ScheduledExecutorService? = null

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
        val key = Plant.id(calibration + (if (ha?.solar.isNullOrEmpty()) "$host:$forcedDriverId" else "") + ha.toString() + (sue?.let { ":sue:${it.plantId}" }.orEmpty()))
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
        val plantName = DtuSettings.resolvedPlantName(context)
        val welcomeName = DtuSettings.welcomeName(context)
        val sueSelfUsePct = java.util.concurrent.atomic.AtomicReference<Float?>(null)
        var lastSueFetchMs = 0L
        var lastMonthlySyncMs = 0L
        var lastSueSnapshot: EnergySnapshot? = null
        if (sue != null) {
            val sueSession = sue
            if (history.get().isEmpty()) history.set("sync")
            sueHistoryJob = Executors.newSingleThreadScheduledExecutor().also { job ->
                job.scheduleWithFixedDelay({
                    if (active !== worker) return@scheduleWithFixedDelay
                    try {
                        val nowMs = System.currentTimeMillis()
                        val doMonthly = lastMonthlySyncMs == 0L || nowMs - lastMonthlySyncMs >= 3L * 3_600_000L
                        val days = SueApi.syncHistory(context, sueSession, timeline.value, includeMonthly = doMonthly)
                        if (doMonthly) lastMonthlySyncMs = nowMs
                        runCatching {
                            val summary = SueApi.withAuth(context, sueSession) {
                                SueApi.fetchSummary(sueSession.baseUrl, it, sueSession.plantId)
                            }
                            sueSelfUsePct.set(SueApi.selfConsumptionPct(summary.generationKwh, summary.gridExportKwh))
                            lastSueSnapshot = SueApi.toEnergySnapshot(summary, nowMs / 1000)
                            lastSueFetchMs = nowMs
                        }
                        history.set("sue:$days")
                    } catch (_: SuePlantUnavailableException) {
                        history.set("sue_paused")
                    } catch (_: SueAuthRevokedException) {
                        SueLink.clear(context)
                        history.set("sue_revoked")
                    } catch (e: Exception) {
                        Log.w("SolarDream", "SUE history failed: " + e.javaClass.simpleName)
                        if (history.get() == "sync") history.set("error")
                    }
                }, 0, 5, TimeUnit.MINUTES)
            }
        }
        fun sueFallback(): EnergySnapshot? {
            val sueSession = sue ?: return null
            val nowMs = System.currentTimeMillis()
            if (lastSueSnapshot == null || nowMs - lastSueFetchMs >= 300_000L) {
                lastSueFetchMs = nowMs
                try {
                    val summary = SueApi.withAuth(context, sueSession) {
                        SueApi.fetchSummary(sueSession.baseUrl, it, sueSession.plantId)
                    }
                    sueSelfUsePct.set(SueApi.selfConsumptionPct(summary.generationKwh, summary.gridExportKwh))
                    lastSueSnapshot = SueApi.toEnergySnapshot(summary, nowMs / 1000)
                    if (history.get() == "sue_paused") history.set("sync")
                } catch (_: SuePlantUnavailableException) {
                    history.set("sue_paused")
                    lastSueSnapshot = null
                } catch (_: SueAuthRevokedException) {
                    SueLink.clear(context)
                    history.set("sue_revoked")
                    lastSueSnapshot = null
                } catch (e: Exception) {
                    Log.w("SolarDream", "SUE summary failed: " + e.javaClass.simpleName)
                }
            }
            return lastSueSnapshot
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
                    val fallback = sueFallback()
                    if (fallback != null && sue != null) {
                        stale = false
                        sources = listOf(SourceStatus("SUE · ${sue.plantName}", fallback.productionW))
                        fallback
                    } else {
                        stale = stale || e is StaleReading
                        if (!ha?.solar.isNullOrEmpty()) sources = listOf(SourceStatus("Home Assistant",null,stale))
                        if (active === worker) Log.w("SolarDream", "Read failed: " + e.javaClass.simpleName)
                        null
                    }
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
                }.copy(
                    sources = sources,
                    partial = partial,
                    stale = stale,
                    recovery = history.get(),
                    plantName = plantName,
                    welcomeName = welcomeName,
                    selfConsumptionPct = sueSelfUsePct.get(),
                )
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
        sueHistoryJob?.shutdownNow()
        sueHistoryJob = null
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
