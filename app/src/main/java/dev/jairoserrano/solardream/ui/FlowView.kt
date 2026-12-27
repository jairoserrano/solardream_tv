package dev.jairoserrano.solardream.ui

import android.graphics.Picture
import android.os.SystemClock
import dev.jairoserrano.solardream.*
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View

import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** A TV-sized energy scene. Measurements and flow directions belong to [FlowState]. */
class FlowView(context: Context) : View(context) {

    var mode = DtuSettings.mode(context)
        set(value) { field = value; transition = SystemClock.uptimeMillis(); refresh() }
    private var transition = 0L
    private val site = DtuSettings.site(context)
    private val rotate = object : Runnable {
        override fun run() {
            if (isShown && (context !is android.app.Activity || hasWindowFocus())) mode = (mode + 1) % 4
            postDelayed(this, site.rotation * 1000L)
        }
    }
    fun readings() = listOf(state.panelsText,state.houseText,state.gridLabel,state.gridText).joinToString("  ·  ")
    private val es = context.resources.configuration.locales[0].language == "es"
    private fun t(a: String, b: String) = if (es) a else b
    private val outlook = OutlookRenderer(es)
    private val chart = TimelineRenderer(es)
    private val skyLayer = Picture()
    private var effects = false
    private val scene = Picture()
    private var state = FlowState.CONNECTING
    private var weather: Weather? = null
    private var shiftIndex = 0
    private var night = false
    private var intensity = 0f
    private var changed = 0L
    private var previous = state
    private val shifter = object : Runnable {
        override fun run() {
            shiftIndex = (shiftIndex + 1) % SHIFTS.size
            refresh()
            postDelayed(this, 60_000)
        }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)

    private val houseHalo = RadialGradient(800f, 414f, 330f,
        intArrayOf(0x252C91C0, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
    private val solarHalo = RadialGradient(320f, 420f, 200f,
        intArrayOf(0x16E9B95F, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
    private val gridExportHalo = RadialGradient(1280f, 420f, 200f,
        intArrayOf(0x164FE0B1, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
    private val gridImportHalo = RadialGradient(1280f, 420f, 200f,
        intArrayOf(0x16F5AA70, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
    private val house = HouseRenderer()
    private var dirty = true
    private val theme get() = DtuSettings.theme(context)
    private val weatherEnabled get() = DtuSettings.city(context) != null
    private fun refresh() { dirty = true; invalidate() }
    fun weather(value: Weather?) { weather = value; refresh() }
    fun render(value: FlowState) {
        previous = state
        state = value
        changed = if (previous.dimmed || value.dimmed) 0 else SystemClock.uptimeMillis()
        contentDescription = listOf(context.getString(R.string.node_solar), value.panelsText,
            context.getString(R.string.node_house), value.houseText, value.gridLabel, value.gridText, value.footer).joinToString(" · ")
        refresh()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (site.rotation > 0) postDelayed(rotate,site.rotation * 1000L)
        postDelayed(shifter, 60_000)
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(rotate)
        removeCallbacks(shifter)
        super.onDetachedFromWindow()
    }

    private fun drawSky(canvas: Canvas) {
        val minute = state.timeline?.currentMinuteOfDay ?: Calendar.getInstance().let {
            it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
        }
        val sky = weather.takeIf { DtuSettings.effects(context) }
        night = sky?.let { !it.day } ?: (minute < 360 || minute > 1110)
        intensity = ((state.sample?.productionW ?: if (state.panelsToHouse == Arrow.FORWARD) 2400 else 0) / 4000f).coerceIn(0f, 1f)
        val tint = when {
            theme == 1 -> 0xFF101A26
            theme == 2 -> 0xFF262045
            sky?.wet == true -> 0xFF253747
            minute in 315..405 || minute in 1040..1140 -> 0xFF4E303D
            night -> 0xFF101837
            (sky?.cloud ?: 0) >= 70 -> 0xFF2A4050
            else -> 0xFF103B50
        }.toInt()
        fill(TEXT)
        paint.shader = LinearGradient(0f, 0f, 0f, 845f, tint, BACKGROUND, Shader.TileMode.CLAMP)
        canvas.drawRect(-20f,-20f,1620f,920f,paint)
        paint.shader = null
        if (night && mode == 1) {
            fill(TEXT,80)
            for (i in 1..72) canvas.drawCircle((i*211%1580).toFloat(), (i*i*31%420).toFloat(), (1+i%2)*0.65f, paint)
        }
        if (mode == 1) {
            for (layer in 0..2) {
                path.reset()
                path.moveTo(-20f,920f)
                for (i in -1..82) {
                    val y = 595f + layer*60f + 42f*sin(i*0.13f + layer*2f) + 12f*cos(i*0.33f)
                    path.lineTo(i*20f,y)
                }
                path.lineTo(1640f,920f)
                path.close()
                fill(if (night) 0xFF172646.toInt() else 0xFF1D5368.toInt(), 75-layer*17)
                canvas.drawPath(path,paint)
            }
        }
    }

    private fun header(canvas: Canvas) {
        val s = state
        val title = when {
            mode == 3 -> t("Previsión y ahorro","Outlook and savings")
            mode == 2 -> t("Balance de energía", "Energy balance")
            s.partial -> t("Producción parcial","Partial generation")
            s.stale -> t("Lectura desactualizada","Stale reading")
            s.dimmed -> if (s.corner.isEmpty() && !s.failed) t("Conectando…","Connecting…") else t("Sin conexión","Offline")
            s.gridMode == GridMode.EXPORT -> t("Compartes energía con la red", "Sending energy to the grid")
            s.sample?.batteryConfigured == true -> t("Energía y almacenamiento","Energy and storage")
            s.gridMode == GridMode.IMPORT && s.panelsToHouse == Arrow.OFF -> t("La red alimenta tu hogar", "Grid power at home")
            s.gridMode == GridMode.IMPORT -> t("Energía solar y de la red", "Solar and grid power")
            s.gridMode == GridMode.IDLE -> t("Sin intercambio con la red", "No grid exchange")
            else -> t("Tu producción solar", "Your solar generation")
        }
        val modeTag = "SOLAR DREAM    /    " + listOf("LIVE","AMBIENT","ANALYTICS",t("PREVISIÓN","OUTLOOK"))[mode]
        if (s.plantName.isNotBlank()) {
            labelFit(canvas, "$modeTag    ·    ${s.plantName}", 94f, 62f, 17f, 690f, BLUE, medium, align = Paint.Align.LEFT)
        } else {
            label(canvas, modeTag, 94f, 62f, 17f, BLUE, medium, align = Paint.Align.LEFT)
        }
        label(canvas,title,94f,113f,34f,TEXT,medium,align=Paint.Align.LEFT)
        val w = weather
        if (w != null) {
            label(canvas,"${w.temp}°C   " + w.condition(es),875f,69f,23f,TEXT,medium)
            label(canvas,w.city.take(22)+"  ·  "+w.cloud+"% "+t("nubes","cloud")+"  ·  Open-Meteo",875f,103f,15f,MUTED)
        } else if (weatherEnabled) label(canvas,t("Clima no disponible","Weather unavailable"),875f,86f,18f,MUTED)
        val status = when {
            s.demo -> "DEMO"
            s.partial -> t("PARCIAL","PARTIAL")
            s.stale -> t("DATO ANTIGUO","STALE")
            !s.dimmed -> t("EN VIVO","LIVE")
            s.corner.isEmpty() && !s.failed -> t("CONECTANDO","CONNECTING")
            else -> t("SIN CONEXIÓN","OFFLINE")
        }
        label(canvas,status,1240f,82f,17f,if (s.dimmed || s.partial) AMBER else MINT,medium)
        label(canvas,s.corner.ifEmpty { "—" },1504f,78f,36f,TEXT,light,align=Paint.Align.RIGHT)
        label(canvas,context.getString(R.string.label_last_reading),1504f,106f,14f,MUTED,align=Paint.Align.RIGHT)
        val sample = s.sample
        val hour = if (s.demo) DemoScenes.cloudyTime.hour else Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val welcome = FlowState.welcomeLine(hour, es, s.welcomeName, s.plantName)
        if (welcome.isNotEmpty()) {
            labelFit(
                canvas,
                welcome,
                94f,
                149f,
                18f,
                if (sample?.batteryConfigured == true) 490f else 690f,
                SOLAR,
                medium,
                align = Paint.Align.LEFT,
            )
        }
        if (sample?.batteryConfigured == true) {
            val power = sample.batteryW
            val dir = when {
                power == null -> "—"
                power > 0 -> t("Descarga","Discharging")
                power < 0 -> t("Carga","Charging")
                else -> t("Reposo","Idle")
            }
            label(canvas,t("Batería","Battery")+"  "+(sample.batteryPercent?.let { "$it%" } ?: "—")+"   ·   "+dir+
                (power?.let { "  %.2f kW".format(kotlin.math.abs(it)/1000f) } ?: ""),800f,149f,19f,MINT,medium)
        }
        s.effectiveSelfConsumptionPct?.let { pct ->
            labelFit(
                canvas,
                t("Autoconsumo hoy  ","Self-consumption  ") + "%.0f%%".format(pct),
                1504f,
                149f,
                19f,
                440f,
                MINT,
                medium,
                align = Paint.Align.RIGHT,
            )
        }
    }

    private fun recordScene() {
        val c = scene.beginRecording(1600,900)
        val alpha = if (state.dimmed) 105 else 255
        val active = state.panelsToHouse != Arrow.OFF
        val grid = when(state.gridMode) {
            GridMode.EXPORT -> MINT
            GridMode.IMPORT -> AMBER
            else -> MUTED
        }
        effects = DtuSettings.effects(context)
        drawSky(skyLayer.beginRecording(1600,900))
        skyLayer.endRecording()
        header(c)
        if (mode < 2) {
            c.save()
            c.translate(0f, if (mode == 1) 0f else -85f)
            drawAtmosphere(c, active, alpha)
            drawSatellite(c,320f,if (active) SOLAR else MUTED,alpha,active)
            drawSolarPanel(c,320f,420f,if (active) SOLAR else MUTED,alpha)
            c.save()
            c.scale(0.92f,0.92f,800f,420f)
            drawHome(c,alpha)
            c.restore()
            drawSatellite(c,1280f,grid,alpha,state.houseGrid != Arrow.OFF)
            drawPylon(c,1280f,420f,grid,alpha)
            c.restore()
            val y = if (mode == 1) 719f else 570f
            label(c,context.getString(R.string.node_solar),320f,y,18f,if (active) SOLAR else MUTED,medium)
            val homeLabel = if (state.sample?.houseEstimated == true && state.sample?.houseW != null)
                t("CONSUMO ESTIMADO","ESTIMATED USE") else context.getString(R.string.node_house)
            label(c,homeLabel,800f,y,18f,BLUE,medium)
            val gridLabel = when {
                state.dimmed -> R.string.state_waiting
                state.gridMode == GridMode.EXPORT -> R.string.state_exporting
                state.gridMode == GridMode.IMPORT -> R.string.state_importing
                state.gridMode == GridMode.IDLE -> R.string.state_no_exchange
                else -> R.string.state_no_meter
            }
            label(c,context.getString(gridLabel),1280f,y,18f,grid,medium)
        }
        if (mode == 3) outlook.draw(c, state, weather, if (state.demo) site.copy(kwp=4.0) else site)
        else if (mode != 1) chart.draw(c, state.timeline, mode == 2, state.effectiveSelfConsumptionPct)
        else if (!state.dimmed) {
            val solar = state.timeline?.let { if (it.solarCounter || it.solarMs > 0)
                (if (it.solarCounter) "" else "≈") + "%.2f kWh".format(it.todaySolarKwh) else "—" } ?: state.todayText
            val selfPart = state.effectiveSelfConsumptionPct?.let {
                "   ·   " + t("Autoconsumo  ","Self-use  ") + "%.0f%%".format(it)
            }.orEmpty()
            label(c,t("Energía solar de hoy   ","Solar today   ")+solar+selfPart,800f,812f,26f,SOLAR)
        }
        if (context is android.app.Activity && !state.demo) label(c,
            t("‹   ›   Cambiar vista      ·      OK   Ajustes","‹   ›   Change view      ·      OK   Settings"),800f,887f,15f,MUTED)
        scene.endRecording()
        dirty = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = min(width/1600f,height/900f)
        if (scale <= 0) return
        if (dirty) recordScene()
        canvas.drawColor(BACKGROUND)
        canvas.save()
        val (dx,dy) = SHIFTS[shiftIndex]
        canvas.translate((width-1600*scale)/2 + dx*scale,(height-900*scale)/2 + dy*scale)
        canvas.scale(scale,scale)
        val elapsed = SystemClock.uptimeMillis()
        val reveal = ((elapsed-transition)/420f).coerceIn(0f,1f)
        canvas.drawPicture(skyLayer)
        if (mode < 2 && effects) skyMotion(canvas, elapsed)
        canvas.save()
        if (reveal < 1f && mode >= 2) canvas.clipRect(0f,0f,1600f,170f + 730f * (1 - (1-reveal)*(1-reveal)))
        canvas.drawPicture(scene)
        canvas.restore()
        val live = !state.dimmed
        val alpha = if (live) 255 else 105
        val progress = ((SystemClock.uptimeMillis()-changed)/360f).coerceIn(0f,1f)
        if (mode < 2) {
            canvas.save()
            canvas.translate(0f, if (mode == 1) 0f else -85f)
            drawBattery(canvas,elapsed,progress)
            drawFlow(canvas,426f,644f,state.panelsToHouse,SOLAR)
            drawFlow(canvas,956f,1174f,state.houseGrid,if (state.gridMode==GridMode.EXPORT) MINT else AMBER)
            canvas.restore()
            val y = if (mode == 1) 671f else 542f
            fun metric(old: String, value: String, x: Float, size: Float) {
                if (old != value && progress < 1) {
                    drawMetric(canvas,old,x,y-8*progress,size,(alpha*(1-progress)).toInt())
                    drawMetric(canvas,value,x,y+8*(1-progress),size,(alpha*progress).toInt())
                } else drawMetric(canvas,value,x,y,size,alpha)
            }
            metric(previous.panelsText,state.panelsText,320f,54f)
            metric(previous.houseText,state.houseText,800f,62f)
            metric(previous.gridText,state.gridText,1280f,54f)
        }
        canvas.restore()
        if (site.dim && night) canvas.drawColor(0x38000000)
        val moving = state.panelsToHouse != Arrow.OFF || state.houseGrid != Arrow.OFF
        val dynamicSky = effects && weather?.let { it.cloud > 0 || it.wet } == true
        val storage = (state.sample?.batteryW ?: 0) != 0
        if (isShown && (reveal < 1 || mode < 2 && (dynamicSky || live && (moving || storage || progress < 1)))) {
            postInvalidateDelayed(if (mode == 1 || lowRam) 66L else 33L)
        }
    }

    private val lowRam = context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true

    private fun skyMotion(c: Canvas, time: Long) {
        val w = weather ?: return
        val now = if (state.demo) DemoScenes.cloudyTime.toEpochSecond() else System.currentTimeMillis() / 1000
        val phase = w.sun(now)
        if (phase != null && w.day) {
            val x = 145f + phase * 1310f
            val y = 285f - 130f * sin(PI.toFloat() * phase)
            for (i in 3 downTo 1) {
                fill(SOLAR, if (i == 1) 170 - w.cloud else 17)
                c.drawCircle(x,y,20f*i,paint)
            }
        } else if (night) {
            fill(TEXT,185)
            c.drawCircle(1360f,182f,24f,paint)
            fill(0xFF18203B.toInt())
            c.drawCircle(1371f,175f,22f,paint)
        }
        if (w.cloud > 0) for (i in 0..(w.cloud / 13)) {
            val x = ((i*477L + time/(115-i*6))%1930).toFloat()-160f
            val y = 160f + i*53%120
            fill(TEXT,20 + w.cloud/5)
            c.drawOval(x-100,y-12,x+100,y+18,paint)
            c.drawOval(x-42,y-32,x+58,y+14,paint)
        }
        if (w.wet) {
            line(BLUE,1.6f,62)
            for (i in 1..104) {
                val y = ((time / 5 + i*181) % 390).toFloat()
                val x = (i*277 % 1700) - y * .15f
                c.drawLine(x,140+y,x-2,153+y,paint)
            }
        }
        if (w.code >= 95) {
            line(SOLAR,3f,95)
            c.drawLine(509f,184f,491f,212f,paint)
            c.drawLine(491f,212f,510f,208f,paint)
            c.drawLine(510f,208f,493f,239f,paint)
        }
    }

    private fun drawBattery(c: Canvas, time: Long, progress: Float) {
        val sample = state.sample?.takeIf { it.batteryConfigured } ?: return
        val power = sample.batteryW ?: 0
        val strength = if (state.dimmed) 75 else 225
        line(MINT,2f,strength/2)
        c.drawLine(928f,341f,1010f,284f,paint)
        if (!state.dimmed && kotlin.math.abs(power) >= 5) {
            val u = (time % 1800) / 1800f
            val f = if (power < 0) u else 1-u
            fill(MINT)
            c.drawCircle(928f+82*f,341f-57*f,4f,paint)
        }
        fill(SURFACE)
        c.drawCircle(1050f,258f,48f,paint)
        line(MINT,2f,strength)
        c.drawCircle(1050f,258f,48f,paint)
        c.drawRoundRect(1026f,243f,1071f,272f,5f,5f,paint)
        fill(MINT,strength)
        c.drawRect(1072f,252f,1076f,263f,paint)
        sample.batteryPercent?.let { pct ->
            val from = previous.sample?.batteryPercent ?: pct
            val level = from + (pct-from)*progress
            c.drawRoundRect(1030f,247f,1030f+37f*level/100,268f,2f,2f,paint)
        }
    }

    private fun drawAtmosphere(canvas: Canvas, producing: Boolean, alpha: Int) {
        fill(BLUE, alpha)
        paint.shader = houseHalo
        canvas.drawCircle(800f, 414f, 330f, paint)
        if (producing) {
            paint.shader = solarHalo
            canvas.drawCircle(320f, 420f, 200f, paint)
        }
        paint.shader = when (state.gridMode) {
            GridMode.EXPORT -> gridExportHalo
            GridMode.IMPORT -> gridImportHalo
            else -> null
        }
        if (paint.shader != null) canvas.drawCircle(1280f, 420f, 200f, paint)
        paint.shader = null
        fill(BLUE, 17)
        for (x in 128..1472 step 56) {
            for (y in 278..550 step 56) canvas.drawCircle(x.toFloat(), y.toFloat(), 1f, paint)
        }
        line(BORDER, 1f, 100)
        canvas.drawLine(96f, 244f, 1504f, 244f, paint)
    }

    private fun drawSatellite(canvas: Canvas, cx: Float, color: Int, alpha: Int, active: Boolean) {
        fill(SURFACE, alpha)
        canvas.drawCircle(cx, 420f, 96f, paint)
        line(color, 1f, alpha * 20 / 100)
        canvas.drawCircle(cx, 420f, 106f, paint)
        line(color, 1.5f, alpha * 48 / 100)
        canvas.drawCircle(cx, 420f, 95f, paint)
        if (active && !state.dimmed) {
            line(color, 2f, 190)
            rect.set(cx - 106f, 314f, cx + 106f, 526f)
            canvas.drawArc(rect, -65f, 70f, false, paint)
            canvas.drawArc(rect, 115f, 70f, false, paint)
        }
    }

    private fun drawHome(canvas: Canvas, alpha: Int) {
        line(BLUE, 1f, alpha * 15 / 100)
        canvas.drawCircle(800f, 420f, 153f, paint)
        fill(SURFACE)
        canvas.drawCircle(800f, 420f, 145f, paint)
        line(BLUE, 1.5f, alpha * 45 / 100)
        canvas.drawCircle(800f, 420f, 145f, paint)
        line(BLUE, 3f, alpha * 80 / 100)
        rect.set(655f, 275f, 945f, 565f)
        canvas.drawArc(rect, 205f, 82f, false, paint)
        canvas.drawArc(rect, 25f, 82f, false, paint)

        house.draw(canvas, alpha, night, intensity)
    }

    private fun drawSolarPanel(canvas: Canvas, cx: Float, cy: Float, color: Int, alpha: Int) {
        canvas.save()
        canvas.translate(cx, cy)
        fill(color, (alpha * (0.07f + intensity * 0.34f)).toInt())
        polygon(-45f, -20f, 40f, -20f, 57f, 32f, -62f, 32f)
        canvas.drawPath(path, paint)
        canvas.save()
        canvas.clipPath(path)
        fill(TEXT,(alpha * (0.06f + intensity * 0.16f)).toInt())
        polygon(-52f,32f,-19f,-20f,6f,-20f,-27f,32f)
        canvas.drawPath(path,paint)
        canvas.restore()
        polygon(-45f,-20f,40f,-20f,57f,32f,-62f,32f)
        line(color, 2f, alpha)
        canvas.drawPath(path, paint)
        for (i in 1..3) {
            val t = i / 4f
            canvas.drawLine(-45f + 85f * t, -20f, -62f + 119f * t, 32f, paint)
        }
        canvas.drawLine(-51f, -3f, 45.5f, -3f, paint)
        canvas.drawLine(-56.5f, 14f, 51f, 14f, paint)
        canvas.drawLine(-14f, 33f, -20f, 51f, paint)
        canvas.drawLine(14f, 33f, 20f, 51f, paint)
        canvas.drawLine(-30f, 51f, 30f, 51f, paint)
        canvas.drawCircle(34f, -48f, 11f, paint)
        for (i in 0..7) {
            val a = i * PI.toFloat() / 4f
            canvas.drawLine(34f + cos(a) * 17f, -48f + sin(a) * 17f,
                34f + cos(a) * 22f, -48f + sin(a) * 22f, paint)
        }
        canvas.restore()
    }

    private fun drawPylon(canvas: Canvas, cx: Float, cy: Float, color: Int, alpha: Int) {
        canvas.save()
        canvas.translate(cx, cy)
        line(color, 2.2f, alpha)
        polygon(-30f, 54f, -10f, -50f, 10f, -50f, 30f, 54f)
        canvas.drawPath(path, paint)
        canvas.drawLine(-35f, -24f, 35f, -24f, paint)
        canvas.drawLine(-45f, -3f, 45f, -3f, paint)
        canvas.drawLine(-17f, -15f, 22f, 14f, paint)
        canvas.drawLine(17f, -15f, -22f, 14f, paint)
        canvas.drawLine(-22f, 14f, 30f, 54f, paint)
        canvas.drawLine(22f, 14f, -30f, 54f, paint)
        canvas.drawLine(-23f, 14f, 23f, 14f, paint)
        canvas.drawLine(-37f, 54f, 37f, 54f, paint)
        for (side in -1..1 step 2) {
            canvas.drawLine(side * 35f, -24f, side * 35f, -12f, paint)
            canvas.drawLine(side * 45f, -3f, side * 45f, 9f, paint)
        }
        canvas.restore()
    }

    private fun drawFlow(canvas: Canvas, x1: Float, x2: Float, direction: Arrow, color: Int) {
        val active = direction != Arrow.OFF && !state.dimmed
        line(if (active) color else BORDER, 2f, if (active) 65 else 100)
        canvas.drawLine(x1, 420f, x2, 420f, paint)
        line(if (active) color else BORDER, 1f, if (active) 20 else 30)
        canvas.drawLine(x1, 430f, x2, 430f, paint)
        canvas.drawLine(x1, 410f, x2, 410f, paint)
        if (!active) return
        val watts = if (x1 < 500f) state.sample?.productionW else state.sample?.gridW?.let { kotlin.math.abs(it) }
        val energy = ((watts ?: 1300) / 4500f).coerceIn(0f, 1f)
        val phase = (SystemClock.uptimeMillis().toDouble() / (6500f - energy * 4600f) % 1.0).toFloat()
        val forward = direction == Arrow.FORWARD
        for (i in 0..4) {
            val travel = (phase + i / 5f) % 1f
            val t = if (forward) travel else 1f - travel
            val x = x1 + (x2 - x1) * t
            val a = (sin(travel * PI) * (145 + energy * 110)).toInt()
            fill(color, a / 12)
            canvas.drawCircle(x, 420f, 12f, paint)
            fill(color, a / 4)
            canvas.drawCircle(x, 420f, 6f, paint)
            fill(color, a)
            canvas.drawCircle(x, 420f, 2.5f, paint)
        }
        val center = (x1 + x2) / 2f
        val sign = if (forward) 1f else -1f
        line(color, 2f, 210)
        path.reset()
        path.moveTo(center - sign * 5f, 412f)
        path.lineTo(center + sign * 4f, 420f)
        path.lineTo(center - sign * 5f, 428f)
        canvas.drawPath(path, paint)
        val arrowLabel = if (forward) {
            if (x1 < 500f) context.getString(R.string.flow_to_home) else context.getString(R.string.flow_to_grid)
        } else {
            context.getString(R.string.flow_to_home)
        }
        label(canvas, arrowLabel, center, 465f, 14f, color, medium, 190)
    }

    private fun drawMetric(canvas: Canvas, value: String, cx: Float, y: Float, size: Float, alpha: Int) {
        val unitStart = value.indexOf(' ')
        val number = if (unitStart > 0) value.substring(0, unitStart) else value
        val unit = if (unitStart > 0) value.substring(unitStart + 1) else ""
        fill(TEXT, alpha)
        paint.typeface = light
        paint.textSize = size
        val numberWidth = paint.measureText(number)
        paint.textSize = 23f
        val unitWidth = if (unit.isNotEmpty()) paint.measureText(unit) + 10f else 0f
        val left = cx - (numberWidth + unitWidth) / 2f
        label(canvas, number, left, y, size, TEXT, light, alpha, Paint.Align.LEFT)
        if (unit.isNotEmpty()) label(canvas, unit, left + numberWidth + 10f, y - 2f,
            23f, MUTED, regular, alpha, Paint.Align.LEFT)
    }

    private fun label(
        canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: Int,
        font: Typeface = regular, alpha: Int = 255, align: Paint.Align = Paint.Align.CENTER,
    ) {
        fill(color, alpha)
        paint.textSize = size
        paint.typeface = font
        paint.textAlign = align
        canvas.drawText(value, x, y, paint)
    }

    private fun labelFit(
        canvas: Canvas, value: String, x: Float, y: Float, size: Float, maxWidth: Float, color: Int,
        font: Typeface = regular, alpha: Int = 255, align: Paint.Align = Paint.Align.LEFT,
    ) {
        fill(color, alpha)
        paint.textSize = size
        paint.typeface = font
        paint.textAlign = align
        val w = paint.measureText(value)
        if (w > maxWidth && w > 0f) paint.textSize = size * (maxWidth / w)
        canvas.drawText(value, x, y, paint)
    }

    private fun fill(color: Int, alpha: Int = 255) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.alpha = alpha
    }

    private fun line(color: Int, width: Float, alpha: Int = 255) {
        fill(color, alpha)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
    }

    private fun roundRect(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
        rect.set(left, top, right, bottom)
        canvas.drawRoundRect(rect, radius, radius, paint)
    }

    private fun polygon(vararg coordinates: Float) {
        path.reset()
        path.moveTo(coordinates[0], coordinates[1])
        for (i in 2 until coordinates.size step 2) path.lineTo(coordinates[i], coordinates[i + 1])
        path.close()
    }

    private companion object {
        const val BACKGROUND = 0xFF050B14.toInt()
        const val SURFACE = 0xFF0B1825.toInt()
        const val BORDER = 0xFF294152.toInt()
        const val TEXT = 0xFFE8F0F4.toInt()
        const val MUTED = 0xFF8699AB.toInt()
        const val SOLAR = 0xFFEBC477.toInt()
        const val BLUE = 0xFF83C9E5.toInt()
        const val MINT = 0xFF69DDB5.toInt()
        const val AMBER = 0xFFEBA575.toInt()
        val SHIFTS = listOf(0f to 0f, 8f to 5f, -7f to 9f, 9f to -7f, -8f to -5f)
    }
}
