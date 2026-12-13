package dev.jairoserrano.solardream

import dev.jairoserrano.solardream.driver.*
import dev.jairoserrano.solardream.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.io.File

class V2Test {
    private val now = LocalDate.now().atTime(10,14,58).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val load = EnergySnapshot(0,-2000,2000,0,0,true,houseEstimated=true)
    private val sun = EnergySnapshot(4000,1000,3000,8000,0,true,houseEstimated=true)

    @Test fun boundaryDoesNotChargeThirtyMinutes() {
        val tracker = DailyTimelineTracker()
        tracker.record(load, now)
        assertEquals(0f, tracker.getTimelineSeries(now).todayHouseKwh,0f)
        tracker.record(load,now+4000)
        val series = tracker.getTimelineSeries(now+4000)
        assertEquals(0.002222f,series.todayHouseKwh,0.000001f)
        assertEquals(4000L,series.gridMs)
        assertEquals(series.todayHouseKwh,series.todayImportKwh,0f)
    }

    @Test fun gapsMissingMeterAndReconnect() {
        val log = DailyTimelineTracker()
        log.record(load, now)
        log.breakInterval()
        log.record(load,now+5000)
        val unknown = sun.copy(hasMeter=false,houseW=null,dailyAvailable=false)
        log.record(unknown,now+3600000)
        log.record(unknown,now+3605000)
        val series = log.getTimelineSeries(now+3605000)
        assertEquals(5000L,series.solarMs)
        assertEquals(0L,series.houseMs)
        assertFalse(series.buckets[series.currentBucketIndex].hasGrid)
        assertNull(series.selfUse)
        assertFalse(series.solarCounter)
    }

    @Test fun ratiosUsePairedIntervalsAndRecordedPeak() {
        val log = DailyTimelineTracker()
        log.record(sun,now)
        log.record(sun,now+10000)
        val series = log.getTimelineSeries(now+10000)
        assertEquals(75f,series.selfUse!!,0.01f)
        assertEquals(100f,series.autonomy!!,0.01f)
        assertEquals(4000,series.peakW)
        assertEquals(8f,series.todaySolarKwh,0f)
        assertEquals(0.002778f,series.exportKwh,0.000001f)
    }

    @Test fun archivePersistsAndExpires() {
        val file = File.createTempFile("history",".csv")
        try {
            val log = DailyTimelineTracker(file)
            log.record(sun,now)
            val tomorrow = now + 86400000L
            log.record(load,tomorrow)
            log.persist()
            val restored = DailyTimelineTracker(file)
            assertEquals(8f,restored.getTimelineSeries(tomorrow).past.single().solar,0f)
            assertEquals(2,restored.getTimelineSeries(now+31*86400000L).past.size)
            assertTrue(restored.getTimelineSeries(now+33*86400000L).past.isEmpty())
        } finally { file.delete() }
    }

    @Test fun aggregationUsesOneMeterAndDoesNotMixCounters() {
        val combined = Plant.combine(listOf(sun,sun.copy(dailyAvailable=false)))
        assertEquals(8000,combined.productionW)
        assertEquals(7000,combined.houseW)
        assertEquals(1000,combined.gridW)
        assertFalse(combined.dailyAvailable)
        assertNotEquals(Plant.id("10.0.0.4"),Plant.id("10.0.0.5"))
        assertThrows(IllegalArgumentException::class.java) { Plant.hosts("10.0.0.1,10.0.0.1") }
    }

    @Test fun batteryAndHomeAssistantUnits() {
        assertEquals(2000,Plant.battery(sun,78,-1000).houseW)
        assertEquals(4000,Plant.battery(sun,78,1000).houseW)
        assertNull(Plant.battery(sun,78,null).houseW)
        assertEquals(-1200,HaConfig.watts(-1.2,"kW"))
        assertThrows(IllegalStateException::class.java) { HaConfig.watts(1.0,"kWh") }
        assertThrows(IllegalArgumentException::class.java) {
            HaConfig("http://ha.local","sensor.pv","","","").validate()
        }
    }

    @Test fun noMeterForDeyeAndSolax() {
        val deye = DeyeSolarmanDriver().decode(IntArray(52).apply { this[48]=1450; this[49]=270 },null)
        val solax = SolaxModbusDriver().decode(IntArray(25).apply { this[8]=1560; this[9]=370 })
        assertEquals(1720,deye.productionW)
        assertEquals(1930,solax.productionW)
        assertNull(deye.houseW)
        assertNull(solax.houseW)
        assertFalse(deye.hasMeter)
        assertFalse(solax.hasMeter)
    }

    @Test fun sunspecUsesTotalAndNotPhaseA() {
        val meter = IntArray(23).apply { this[0]=203; this[1]=105; this[18]=65536-155; this[19]=700; this[22]=1 }
        assertEquals(-1550,SunSpecModbusDriver.watts(meter))
        val inv = IntArray(30).apply { this[0]=101; this[1]=50; this[14]=24100; this[15]=65535 }
        assertEquals(2410,SunSpecModbusDriver.watts(inv))
        meter[18]=32768
        assertThrows(IllegalArgumentException::class.java) { SunSpecModbusDriver.watts(meter) }
    }

    @Test fun stormAndClearWeather() {
        val sky = Weather("Cartagena",29,95,88,true)
        assertEquals("Tormenta",sky.condition(true))
        assertTrue(sky.wet)
        assertFalse(sky.copy(code=0).wet)
    }
}
