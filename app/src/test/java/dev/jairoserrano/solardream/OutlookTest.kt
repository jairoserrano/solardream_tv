package dev.jairoserrano.solardream

import dev.jairoserrano.solardream.driver.DeyeSolarmanDriver
import dev.jairoserrano.solardream.model.*
import dev.jairoserrano.solardream.ui.DemoScenes
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class OutlookTest {
    private val date = LocalDate.of(2026,12,13)
    private val now = date.atTime(12,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val sample = EnergySnapshot(4000,1000,3000,0,0,true,dailyAvailable=false,houseEstimated=true)

    @Test fun demoForecastMatchesCartagenaMorning() {
        val weather = DemoScenes.cloudyWeather()
        val time = DemoScenes.cloudyTime
        val start = time.toEpochSecond()
        assertEquals("10:20", DemoScenes.getScene(4, false).corner)
        assertEquals("America/Bogota", weather.zone)
        assertNotNull(weather.sun(start))
        val hours = weather.next(start)
        assertEquals((11..16).toList(), hours.map {
            java.time.Instant.ofEpochSecond(it.start).atZone(ZoneId.of(weather.zone)).hour
        })
        assertTrue(hours.all { weather.sun(it.start) != null })
        assertEquals(hours[3], weather.best(start))
    }

    @Test fun repeatedTimeIsNotRepeatedPower() {
        val clock = Freshness()
        assertTrue(clock.valid(10,0))
        assertFalse(clock.valid(10,180000))
        assertTrue(clock.valid(11,180001))
        assertFalse(clock.valid(0,180002))
    }

    @Test fun noDoubleCountingDuringRecovery() {
        val log = DailyTimelineTracker()
        val first = now-3600000
        val data = listOf(first to sample, first+10000 to sample, now to sample)
        log.record(sample,now)
        assertEquals(2,log.recover(data,now))
        assertEquals(0,log.recover(data,now))
        log.record(sample,now+4000)
        val series = log.getTimelineSeries(now+4000)
        assertEquals(14000L,series.solarMs)
        assertEquals(14*4/3600f,series.todaySolarKwh,0.00001f)
    }

    @Test fun recorderDoesNotAssumeMissingGridOrStorageFlow() {
        val pv = listOf(History.Point(1000,500), History.Point(32000,700))
        val grid = listOf(History.Point(500,-300))
        val readings = History.join(pv,grid,false)
        assertEquals(800,readings.first().second.houseW)
        assertNull(readings.last().second.houseW)
        assertNull(History.join(pv,grid,true).first().second.houseW)
    }

    @Test fun tariffDoesNotCountExportsOrPreviousMonth() {
        val log = DailyTimelineTracker()
        log.record(sample,now)
        log.record(sample,now+12000)
        val data = log.getTimelineSeries(now+12000).copy(past=listOf(
            DayTotal("2026-11-30",11f,true,1,9f), DayTotal("2026-12-10",3f,true,1,2f)))
        val site = Site(tariff=100.0)
        val savings = site.savings(data,date)
        assertEquals(1.0,savings.first!!,0.001)
        assertEquals(201.0,savings.second!!,0.001)
        assertNull(site.savings(data.copy(usedKwh=null),date).first)
        assertNull(Site().savings(data,date).second)
    }

    @Test fun calibrationWithBatteryAndAutonomy() {
        val site = Site(kwp=5.0,capacity=10.0,pvScale=0.5,gridScale=-1.0,batterySign=-1)
        val calibrated = site.calibrate(Plant.battery(sample,50,-1000))
        assertEquals(4000,calibrated.houseW)
        assertEquals(5.0,site.hours(calibrated)!!,0.0)
        assertNull(site.hours(calibrated.copy(batteryW=-1000)))
        assertThrows(IllegalArgumentException::class.java) { Site(gridScale=0.0) }
        assertThrows(IllegalArgumentException::class.java) { Site(serials=listOf(4294967296L)) }
    }

    @Test fun hybridKeepsGridAndBatterySignsSeparate() {
        val block = IntArray(22).apply {
            this[0]=350; this[9]=1850; this[15]=72; this[17]=800; this[18]=900; this[21]=65536-200
        }
        val driver = DeyeSolarmanDriver(hybrid=true)
        val r = driver.decodeHybrid(block)
        assertEquals(-350,r.gridW)
        assertEquals(1700,r.productionW)
        assertEquals(72,r.batteryPercent)
        assertEquals(-200,r.batteryW)
        assertFalse(r.dailyAvailable)
        block[15] = 65535
        block[21] = 32768
        assertNull(driver.decodeHybrid(block).batteryW)
        assertNull(driver.decodeHybrid(block).batteryPercent)
    }

    @Test fun forecastExcludesPastAndBeyondHorizon() {
        val hours = listOf(SolarHour(100,980,30,0),SolarHour(3700,500,25,20),SolarHour(90100,990,34,0))
        val w = Weather("Cali",25,0,0,true,sunrise=100,sunset=7300,hours=hours)
        assertEquals(3700L,w.best(200)?.start)
        assertEquals(2.0,w.best(200)!!.estimate(5.0)!!,0.0001)
        assertNull(w.best(200)!!.estimate(0.0))
        assertEquals(.5f,w.sun(3700)!!,0f)
        assertNull(w.sun(99))
    }
}
