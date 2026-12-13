package dev.jairoserrano.solardream

import dev.jairoserrano.solardream.model.*
import org.json.JSONArray
import java.time.Instant
import java.time.ZoneId

/** Los eventos no se prolongan por inercia: una pausa de Recorder deja un hueco. */
internal object History {
    data class Point(val time: Long, val value: Int?)

    fun join(pv: List<Point>, grid: List<Point>, storage: Boolean): List<Pair<Long, EnergySnapshot>> {
        var g = -1
        return pv.mapNotNull { (time, watts) ->
            if (watts == null || watts < 0) return@mapNotNull null
            while (g + 1 < grid.size && grid[g+1].time <= time) g++
            val net = grid.getOrNull(g)?.takeIf { time - it.time <= 30_000 }?.value
            val load = if (storage) null else net?.let { (watts - it).coerceAtLeast(0) }
            time to EnergySnapshot(watts, net ?: 0, load, 0, time/1000, net != null,
                dailyAvailable = false, batteryConfigured = storage, houseEstimated = load != null)
        }
    }

    fun recover(cfg: HaConfig, token: String, site: Site, tracker: DailyTimelineTracker, active: () -> Boolean): Int {
        val now = Instant.now()
        val start = now.atZone(ZoneId.systemDefault()).toLocalDate().atStartOfDay(ZoneId.systemDefault()).toInstant()
        val ids = listOf(cfg.solar,cfg.grid).filter { it.isNotEmpty() }.joinToString(",")
        var cursor = start
        val points = mutableMapOf<String,MutableList<Point>>()
        while (cursor < now && active()) {
            val end = minOf(cursor.plusSeconds(7200),now)
            val path = "/api/history/period/$cursor?filter_entity_id=$ids&end_time=$end&skip_initial_state"
            val groups = JSONArray(fetchText(cfg.url + path,token))
            for (i in 0 until groups.length()) {
                val rows = groups.getJSONArray(i)
                for (j in 0 until rows.length()) {
                    val item = rows.getJSONObject(j)
                    val id = item.getString("entity_id")
                    if (id != cfg.solar && id != cfg.grid) continue
                    val time = Instant.parse(item.getString("last_updated")).toEpochMilli()
                    if (time !in cursor.toEpochMilli() until end.toEpochMilli()) continue
                    val value = runCatching { HaConfig.watts(item.getString("state").toDouble(),
                        item.getJSONObject("attributes").getString("unit_of_measurement")) }.getOrNull()
                    points.getOrPut(id) { mutableListOf() }.add(Point(time,value))
                }
            }
            cursor = end
        }
        if (!active() || DailyTimelineTracker.formatDate(now.toEpochMilli()) !=
            DailyTimelineTracker.formatDate(System.currentTimeMillis())) return 0
        val joined = join(points[cfg.solar].orEmpty().sortedBy { it.time },
            points[cfg.grid].orEmpty().sortedBy { it.time }, cfg.soc.isNotBlank() || cfg.battery.isNotBlank())
        return tracker.recover(joined.map { it.first to site.calibrate(it.second) }, now.toEpochMilli())
    }
}
