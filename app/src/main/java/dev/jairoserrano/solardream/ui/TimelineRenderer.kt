package dev.jairoserrano.solardream.ui

import android.graphics.*
import dev.jairoserrano.solardream.model.*
import java.util.Locale

/** Se registra en la capa estática solo cuando hay una lectura nueva. */
internal class TimelineRenderer(private val es: Boolean) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = 0xFFE1EDF6.toInt()
    private val muted = 0xFFACC3D3.toInt()
    private val palette = intArrayOf(0xFFFFCC75.toInt(), 0xFF83D3FF.toInt(), 0xFFFF966E.toInt(), 0xFF60DEB3.toInt())
    private fun t(a: String, b: String) = if (es) a else b
    private val titles = listOf("Solar", t("Consumo","Home"), t("Importación","Import"), t("Exportación","Export"))
    private fun fmt(n: Float) = String.format(Locale.getDefault(), "%.2f", n)
    private fun Canvas.txt(v: String, x: Float, y: Float, size: Float, color: Int = text, align: Paint.Align = Paint.Align.LEFT) {
        ink.style = Paint.Style.FILL
        ink.color = color
        ink.textSize = size
        ink.textAlign = align
        drawText(v,x,y,ink)
    }

    fun draw(c: Canvas, data: TimelineSeries?, analytics: Boolean, selfUseOverride: Float? = null) = with(c) {
        val top = if (analytics) 290f else 657f
        val bottom = if (analytics) 596f else 812f
        val left = 164f
        val width = 1296f
        val max = data?.maxPowerW ?: 2000
        ink.color = 0xB50C1D2D.toInt()
        ink.style = Paint.Style.FILL
        drawRoundRect(82f, top - 67f, 1518f, bottom + 49f, 24f, 24f, ink)
        val observed = data?.solarMs ?: 0L
        val minutes = observed / 60000
        txt(t("Registro","Log") + " · " + (if (observed in 1..59999) "<1" else minutes.toString()) + " min", 104f, top-29f, 18f, muted)
        val amounts = listOf(data?.todaySolarKwh, data?.todayHouseKwh, data?.todayImportKwh, data?.exportKwh)
        val ok = listOf(data?.solarCounter == true || observed > 0, (data?.houseMs ?: 0) > 0,
            (data?.gridMs ?: 0) > 0, (data?.gridMs ?: 0) > 0)
        for (i in 0..3) {
            val value = if (ok[i]) (if (i == 0 && data?.solarCounter == true) "" else "≈") + fmt(amounts[i]!!) + " kWh" else "—"
            txt(titles[i] + "   " + value, 338f + i * 293f, top-29f, 18f, palette[i])
        }
        for (j in 0..2) {
            val y = bottom - j * (bottom - top) / 2f
            ink.color = 0x373E6680
            ink.strokeWidth = 1f
            drawLine(left,y,left+width,y,ink)
            txt("%.1f".format(max*j/2000f), left-12, y+5, 16f, muted, Paint.Align.RIGHT)
        }
        txt("kW", 100f, top+5, 14f, muted)
        for (hour in 0..24 step 4) txt("%02d:00".format(hour),left+width*hour/24f,bottom+30,16f,muted,Paint.Align.CENTER)
        if (data == null || !data.hasAnyData) {
            txt(t("Esperando lecturas","Waiting for readings"),800f,(top+bottom)/2,21f,muted,Paint.Align.CENTER)
        } else {
            val now = data.currentMinuteOfDay
            for (k in 0..3) {
                val path = Path()
                var last: PointF? = null
                var single = false
                ink.color = palette[k]
                ink.strokeWidth = if (k == 0) 3.5f else 2.5f
                ink.strokeCap = Paint.Cap.ROUND
                ink.strokeJoin = Paint.Join.ROUND
                ink.style = Paint.Style.STROKE
                fun finish() {
                    if (single) last?.let { drawPoint(it.x, it.y, ink) }
                    last = null
                    single = false
                }
                for (b in data.buckets) {
                    val w = when (k) {
                        0 -> b.solarW.takeIf { b.hasData }
                        1 -> b.houseW.takeIf { b.hasHouse }
                        2 -> b.gridImportW.takeIf { b.hasGrid }
                        else -> b.gridExportW.takeIf { b.hasGrid }
                    }
                    if (w == null || b.index * 15 > now) { finish(); continue }
                    val x = left + width * minOf(b.index * 15 + 7.5f, now.toFloat()) / 1440f
                    val y = bottom - (bottom - top) * w / max
                    single = last == null
                    if (single) path.moveTo(x,y) else path.lineTo(x,y)
                    last = PointF(x,y)
                }
                finish()
                drawPath(path, ink)
            }
            ink.color = 0x99EAF6FF.toInt()
            ink.strokeWidth = 1.5f
            val marker = left + width * now / 1440f
            drawLine(marker, top-5, marker, bottom+3, ink)
        }
        if (analytics && data != null) {
            fun percent(n: Float?) = n?.let { "%.1f %%".format(it) } ?: "—"
            val stats = listOf(t("Pico solar","Solar peak") to (if (data.hasAnyData) fmt(data.peakW/1000f)+" kW" else "—"),
                t("Autoconsumo","Self-consumption") to percent(selfUseOverride ?: data.selfUse),
                t("Autosuficiencia","Self-sufficiency") to percent(data.autonomy))
            stats.forEachIndexed { i, pair ->
                val x = 100f+295f*i
                txt(pair.first,x,711f,20f,muted)
                txt(pair.second,x,766f,40f)
            }
            txt(t("Solar · días anteriores","Solar · previous days"),995f,690f,18f,muted)
            val high = data.past.takeLast(7).maxOfOrNull { it.solar }?.coerceAtLeast(0.01f) ?: 1f
            if (data.past.isEmpty()) txt(t("Sin histórico aún","No history yet"),995f,753f,20f,muted)
            data.past.takeLast(7).forEachIndexed { i, day ->
                val x = 1025f+i*71f
                val y = 792f-day.solar/high*64f
                ink.color = if (day.measured) palette[0] else palette[1]
                drawRoundRect(x-15,y,x+15,794f,5f,5f,ink)
                txt("%.1f".format(day.solar),x,y-7,15f,text,Paint.Align.CENTER)
                txt(day.date.takeLast(5),x,818f,15f,muted,Paint.Align.CENTER)
            }
            txt(t("≈ Estimación durante la observación  ·  Histórico: dorado = contador, azul = estimación",
                "≈ Estimate while observed  ·  History: gold = counter, blue = estimate"),100f,852f,17f,muted)
        }
    }
}
