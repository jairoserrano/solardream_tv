package dev.jairoserrano.solardream

import dev.jairoserrano.solardream.model.DailyTimelineTracker
import dev.jairoserrano.solardream.model.DayTotal
import dev.jairoserrano.solardream.ui.FlowState
import dev.jairoserrano.solardream.ui.QrCode
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SueLinkTest {
    @Test fun qrCodeProducesDeterministicValidMatrixWithFinderPatterns() {
        val payload = "sue-tv://pair?code=AB23-CD45"
        val m1 = QrCode.encode(payload)
        val m2 = QrCode.encode(payload)
        assertEquals(m1.size, m2.size)
        assertTrue(m1.size in 21..33)
        assertArrayEquals(m1.modules, m2.modules)

        // Top-left finder corners and center must be dark modules.
        assertTrue(m1.get(0, 0))
        assertTrue(m1.get(6, 0))
        assertTrue(m1.get(0, 6))
        assertTrue(m1.get(6, 6))
        assertTrue(m1.get(3, 3))
        assertFalse(m1.get(1, 1))
        assertFalse(m1.get(5, 5))

        // Top-right and bottom-left finder corners.
        assertTrue(m1.get(m1.size - 1, 0))
        assertTrue(m1.get(0, m1.size - 1))
    }

    @Test fun qrCodeSupportsVersion3PayloadAndRejectsOversize() {
        val maxSample = "sue-tv://pair?code=WXYZ-9876&v=1"
        val m = QrCode.encode(maxSample)
        assertEquals(29, m.size)
        assertThrows(IllegalArgumentException::class.java) {
            QrCode.encode("x".repeat(80))
        }
    }

    @Test fun sueApiValidatesStrictHttpsOriginAndParsesResponses() {
        SueApi.validateBaseUrl("https://sue.exia.com.co")
        assertThrows(IllegalArgumentException::class.java) {
            SueApi.validateBaseUrl("http://sue.exia.com.co")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SueApi.validateBaseUrl("https://sue.exia.com.co/api")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SueApi.validateBaseUrl("https://user:pass@sue.exia.com.co")
        }

        val start = SueApi.parsePairStart(
            JSONObject(
                """{"device_code":"abc12345678901234567890","user_code":"AB23-CD45","qr_payload":"sue-tv://pair?code=AB23-CD45","expires_in":300,"interval":5}"""
            )
        )
        assertEquals("AB23-CD45", start.userCode)
        assertEquals(5, start.interval)

        val approved = SueApi.parsePairPoll(
            JSONObject(
                """{"status":"approved","access_token":"jwt-a","refresh_token":"ref-b","expires_in":1800,"session_id":77,"plant_id":12,"plant_name":"Planta Casa"}"""
            ),
            nowEpochSec = 1000L,
        )
        assertEquals("approved", approved.status)
        assertEquals(12, approved.plantId)
        assertEquals(2800L, approved.tokens?.expiresAtSec)

        assertEquals("/api/auth/mobile/tv/refresh", SueApi.TV_REFRESH_PATH)
        val refreshed = SueApi.parseRefresh(
            JSONObject(
                """{"access_token":"new-jwt","refresh_token":"new-ref","expires_in":1800,"refresh_idle_days":30,"session_id":77,"plant_id":12,"plant_name":"Planta Casa"}"""
            ),
            nowEpochSec = 2000L,
        )
        assertEquals("new-jwt", refreshed.accessToken)
        assertEquals("new-ref", refreshed.refreshToken)
        assertEquals(3800L, refreshed.expiresAtSec)

        val summary = SueApi.parseSummary(
            JSONObject(
                """{"plant_id":12,"date":"2026-12-23","generation_kwh":18.5,"consumption_kwh":12.0,"grid_import_kwh":2.0,"grid_export_kwh":8.5,"current_power_pv_kw":3.2,"current_power_load_kw":1.5,"battery_soc_pct":null,"battery_power_kw":null,"last_update":"2026-12-23T15:00:00Z"}"""
            )
        )
        val snap = SueApi.toEnergySnapshot(summary)
        assertEquals(3200, snap.productionW)
        assertEquals(1500, snap.houseW)
        assertEquals(1700, snap.gridW) // exporting 1.7 kW
        assertEquals(18500L, snap.producedTodayWh)
        assertTrue(snap.dailyAvailable)
    }

    @Test fun trackerMergesRemoteHistoryAndRecoversEmptyClosedBucketsOnly() {
        val today = LocalDate.now()
        val nowMs = today.atTime(10, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val tracker = DailyTimelineTracker()

        val filled = tracker.recoverHourly(
            listOf(
                DailyTimelineTracker.HourlyPoint(8, 2.0, 1.0, 0.0, 1.0),
                DailyTimelineTracker.HourlyPoint(10, 3.0, 1.0, 0.0, 2.0), // 10:00..10:14 closed, 10:30 open
                DailyTimelineTracker.HourlyPoint(14, 4.0, 1.0, 0.0, 3.0), // future hour ignored
            ),
            today.toString(),
            nowMs,
        )
        assertEquals(6, filled) // 4 buckets for 08:xx + 2 closed buckets (10:00, 10:15)

        val series = tracker.getTimelineSeries(nowMs)
        assertTrue(series.buckets[32].hasData) // 08:00
        assertEquals(2000, series.buckets[32].solarW)
        assertFalse(series.buckets[42].hasData) // 10:30 still open
        assertFalse(series.buckets[56].hasData) // 14:00 future

        val yesterday = today.minusDays(1).toString()
        val oldDay = today.minusDays(45).toString()
        val merged = tracker.mergeRemoteHistory(
            listOf(
                DayTotal(yesterday, 22.4f, true, 86_400_000L, 14.2f),
                DayTotal(oldDay, 9.0f, true, 86_400_000L, 5.0f),
            ),
            nowMs,
        )
        assertEquals(1, merged)
        assertEquals(listOf(yesterday), tracker.getTimelineSeries(nowMs).past.map { it.date })
    }

    @Test fun selfConsumptionAndWelcomeGreetingWorkCorrectly() {
        assertEquals(75f, SueApi.selfConsumptionPct(10.0, 2.5)!!, 0.01f)
        assertEquals(100f, SueApi.selfConsumptionPct(10.0, 0.0)!!, 0.01f)
        assertEquals(0f, SueApi.selfConsumptionPct(5.0, 6.0)!!, 0.01f)
        assertNull(SueApi.selfConsumptionPct(0.0, 0.0))

        val today = LocalDate.now()
        val nowMs = today.atTime(10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val tracker = DailyTimelineTracker()
        tracker.recoverHourly(
            listOf(DailyTimelineTracker.HourlyPoint(8, 2.0, 1.5, 0.5, 1.0)),
            today.toString(),
            nowMs,
        )
        assertEquals(50f, tracker.getTimelineSeries(nowMs).selfUse!!, 0.01f)

        assertEquals("Buenos días, Ana · Bienvenido", FlowState.welcomeLine(8, true, "Ana", "Planta Casa"))
        assertEquals("Buenas tardes · Bienvenido a Planta Casa", FlowState.welcomeLine(15, true, "", "Planta Casa"))
        assertEquals("Good evening, Sam · Welcome", FlowState.welcomeLine(21, false, "Sam", ""))
        assertEquals("Good morning · Welcome to Home Solar", FlowState.welcomeLine(7, false, "", "Home Solar"))
        assertEquals("", FlowState.welcomeLine(9, true, "", ""))
    }
}
