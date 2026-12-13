package dev.jairoserrano.solardream

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import dev.jairoserrano.solardream.driver.SubnetScanner
import dev.jairoserrano.solardream.model.Plant
import dev.jairoserrano.solardream.model.Site
import dev.jairoserrano.solardream.ui.DemoScenes
import dev.jairoserrano.solardream.ui.FlowView
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : Activity() {
    private lateinit var flow: FlowView
    private var poller: EnergyPoller? = null
    private var dialog: Dialog? = null
    private val tasks = Executors.newCachedThreadPool()
    private var running: Future<*>? = null
    private val es get() = resources.configuration.locales[0].language == "es"
    private fun t(a: String,b: String) = if (es) a else b
    private val demo get() = intent.getIntExtra("demo_scene",0)
    private val modes get() = listOf("Live","Ambient","Analytics",t("Previsión","Outlook"))
    private val themes get() = listOf(t("Dinámico","Dynamic"),t("Medianoche","Midnight"),t("Índigo","Indigo"))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.insetsController?.hide(android.view.WindowInsets.Type.systemBars())
        createView()
    }

    private fun createView() {
        flow = FlowView(this)
        setContentView(flow)
        flow.setOnClickListener { settings() }
        if (demo > 0) {
            val index = demo
            flow.render(DemoScenes.getScene(index, index in 7..8 || !es).copy(demo=true))
            if (index in 7..8) flow.mode = index - 6
            if (index == 4) {
                val now = System.currentTimeMillis()/1000
                val next = now - now%3600 + 3600
                val hours = listOf(240,410,530,670,465,290).mapIndexed { i,rad ->
                    SolarHour(next+i*3600,rad,28+i/2,75-i*8)
                }
                flow.weather(Weather("Cartagena",28,61,91,true,32,83,14,now-14400,now+28800,hours))
            }
            if (index == 5) flow.post { if (!isFinishing && !isDestroyed) settings() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        restart()
    }

    override fun onStart() {
        super.onStart()
        start()
    }

    private fun start() {
        if (demo == 0 && poller == null) {
            poller = EnergyPoller(DtuSettings.host(this), flow, DtuSettings.inverterType(this)).also { it.start() }
        }
    }
    private fun restart() {
        poller?.stop()
        poller = null
        createView()
        start()
    }
    override fun onStop() {
        dialog?.dismiss()
        running?.cancel(true)
        poller?.stop()
        poller = null
        super.onStop()
    }
    override fun onDestroy() {
        tasks.shutdownNow()
        super.onDestroy()
    }
    private fun mode(value: Int) {
        flow.mode = value
        DtuSettings.mode(this,value)
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> mode((flow.mode + modes.size - 1) % modes.size)
            KeyEvent.KEYCODE_DPAD_RIGHT -> mode((flow.mode + 1) % modes.size)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU -> settings()
            else -> return super.onKeyDown(keyCode,event)
        }
        return true
    }

    private fun dp(v: Int) = (resources.displayMetrics.density * v).toInt()
    private fun notice(message: String) = Toast.makeText(this,message,Toast.LENGTH_LONG).show()
    private fun panel(title: String, body: LinearLayout.(Dialog) -> Unit) {
        dialog?.dismiss()
        val d = Dialog(this,android.R.style.Theme_Material_Dialog_NoActionBar)
        dialog = d
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26),dp(22),dp(26),dp(22))
            addView(TextView(context).apply {
                text = title
                textSize = 23f
                setTextColor(0xFF94DDF6.toInt())
                setPadding(0,0,0,dp(12))
            })
            body(d)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF0D2032.toInt())
            addView(list)
        }
        d.setContentView(scroll)
        d.show()
        d.window?.setLayout(minOf(dp(550), (resources.displayMetrics.widthPixels * .9).toInt()),
            minOf(dp(472), (resources.displayMetrics.heightPixels * .86).toInt()))
    }
    private fun LinearLayout.note(value: String) {
        addView(TextView(context).apply {
            text = value
            textSize = 15f
            setTextColor(0xFFBED3E2.toInt())
            setPadding(0,dp(7),0,dp(7))
        })
    }
    private fun LinearLayout.action(value: String, click: () -> Unit) {
        addView(Button(context).apply {
            isAllCaps = false
            text = value
            textSize = 16f
            fun highlight(focused: Boolean) {
                background = GradientDrawable().apply {
                    cornerRadius = dp(9).toFloat()
                    setColor(if (focused) 0xFF93DCED.toInt() else 0xFF183449.toInt())
                }
                setTextColor(if (focused) 0xFF07192A.toInt() else Color.WHITE)
                setPadding(dp(12),dp(8),dp(12),dp(8))
            }
            highlight(false)
            setOnFocusChangeListener { _, yes -> highlight(yes) }
            setOnClickListener { click() }
        },LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(6) })
    }
    private fun LinearLayout.field(label: String, initial: String = "", secret: Boolean = false): EditText {
        note(label)
        return EditText(context).apply {
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI
            isSaveEnabled = !secret
            setText(initial)
            setTextColor(Color.WHITE)
            textSize = 17f
            setSelection(text.length)
            this@field.addView(this)
        }
    }
    private fun settings() = panel(getString(R.string.dialog_settings_title)) { d ->
        action(t("Vista","View")+"  ·  "+modes[flow.mode]) {
            panel(t("Vista","View")) { picker ->
                modes.forEachIndexed { i, name -> action(name) { mode(i); picker.dismiss() } }
            }
        }
        action(t("Tema","Theme")+"  ·  "+themes[DtuSettings.theme(this@MainActivity)]) {
            panel(t("Tema","Theme")) { picker ->
                themes.forEachIndexed { i, name -> action(name) {
                    DtuSettings.theme(this@MainActivity,i); picker.dismiss(); flow.mode = flow.mode
                } }
            }
        }
        action(t("Clima","Weather")+"  ·  "+(DtuSettings.city(this@MainActivity)?.name ?: t("Desactivado","Off"))) { weatherSettings() }
        action(t("Tarifa, instalación y pantalla","Tariff, site and display")) { siteSettings() }
        action(t("Inversores locales","Local inverters")) { inverterSettings() }
        action(t("Home Assistant y batería","Home Assistant and battery")) { homeSettings() }
        action(if (demo == 0) t("Demostración · clima y energía","Demo · weather and energy") else t("Salir de la demostración","Exit demo")) {
            d.dismiss()
            if (demo == 0) intent.putExtra("demo_scene",4) else intent.removeExtra("demo_scene")
            restart()
        }
        action(getString(R.string.dialog_open_screensaver)) {
            runCatching { startActivity(Intent(Settings.ACTION_DREAM_SETTINGS)) }
                .onFailure { notice(getString(R.string.toast_screensaver_unavailable)) }
        }
        action(t("Cerrar","Close")) { d.dismiss() }
    }
    private fun <T> load(title: String, work: () -> T, done: (T) -> Unit) {
        panel(title) { progress ->
            addView(ProgressBar(context))
            action(getString(R.string.dialog_cancel)) { progress.cancel() }
            progress.setOnCancelListener { running?.cancel(true) }
            running = tasks.submit {
                val result = runCatching(work)
                runOnUiThread {
                    if (!progress.isShowing || isFinishing || isDestroyed || dialog !== progress) return@runOnUiThread
                    progress.dismiss()
                    result.onSuccess(done).onFailure { notice(t("No se pudo conectar. Inténtalo de nuevo.","Connection failed. Try again.")) }
                }
            }
        }
    }

    private fun inverterSettings() = panel(t("Inversores de la instalación","Site inverters")) { d ->
        val c = this@MainActivity
        note(t("Hasta 4 IP privadas separadas por comas. El primer equipo debe medir la red de toda la casa.",
            "Up to 4 private IPs, comma-separated. The first must meter the entire site."))
        val hosts = field("IP", DtuSettings.host(c))
        fun saveHosts(raw: String, driver: String) {
            val list = runCatching { Plant.hosts(raw) }.getOrNull()
            if (list == null) { notice(t("Revisa las IP y elimina duplicados.","Check addresses and remove duplicates.")); return }
            DtuSettings.setHost(c,list.joinToString(","))
            DtuSettings.setInverterType(c,driver)
            d.dismiss()
            restart()
            if (!HomeAssistant.config(c)?.solar.isNullOrEmpty()) notice(t("Home Assistant sigue como fuente solar.","Home Assistant remains the solar source."))
        }
        note(t("Auto: Hoymiles o SunSpec. Elige el perfil exacto para otros mapas. Perfil actual: ",
            "Auto: Hoymiles or SunSpec. Choose the exact profile for other maps. Current: ")+DtuSettings.inverterType(c))
        for ((id,title) in listOf("AUTO" to "Auto", "HOYMILES" to "Hoymiles", "SUNSPEC" to "SunSpec",
            "DEYE" to "Deye / Solarman", "DEYE_HYBRID" to "Deye / SunSynk · 1Φ · 2 MPPT + BMS", "SOLAX" to "SolaX")) {
            action(getString(R.string.dialog_save)+" · "+title) { saveHosts(hosts.text.toString(),id) }
        }
        action(getString(R.string.dialog_scan_network)) {
            load(getString(R.string.dialog_scanning_network), {
                val scanner = SubnetScanner()
                scanner.scanSubnet(scanner.getLocalSubnetPrefix(DtuSettings.host(c).substringBefore(',')))
            }) { devices ->
                if (devices.isEmpty()) notice(getString(R.string.dialog_no_inverters_found))
                else panel(getString(R.string.dialog_inverters_found)) { picker ->
                    devices.forEach { item ->
                        action(item.displayName+"  ·  "+item.host) { picker.dismiss(); saveHosts(item.host,item.driverId) }
                    }
                }
            }
        }
    }

    private fun weatherSettings() = panel(t("Clima · Open-Meteo","Weather · Open-Meteo")) { d ->
        val c = this@MainActivity
        note(t("Buscar envía el nombre a Open-Meteo. Al elegir una ciudad se consultan sus coordenadas cada 15 min. Sin GPS ni datos de energía.",
            "Search sends the name to Open-Meteo. Selecting a city sends its coordinates every 15 min. No GPS or energy data."))
        val city = field(t("Ciudad","City"), DtuSettings.city(c)?.name?.substringBefore(',').orEmpty())
        action(t("Buscar ciudad","Search city")) {
            val query = city.text.toString().trim()
            if (query.length < 2) { notice(t("Escribe una ciudad","Enter a city")); return@action }
            load("Open-Meteo", { WeatherSource.search(query) }) { matches ->
                if (matches.isEmpty()) notice(t("Ciudad no encontrada","City not found"))
                else panel(t("Elegir ciudad","Choose city")) { picker ->
                    matches.forEach { place -> action(place.name) {
                        DtuSettings.city(c,place); picker.dismiss(); restart()
                    } }
                }
            }
        }
        val effects = DtuSettings.effects(c)
        action(t("Adaptar fondo al clima","Adapt background to weather")+"  ·  "+if (effects) "On" else "Off") {
            DtuSettings.effects(c,!effects); d.dismiss(); flow.mode = flow.mode
        }
        action(t("Desactivar y borrar ciudad","Disable and remove city")) {
            DtuSettings.city(c,null); d.dismiss(); restart()
        }
    }

    private fun LinearLayout.toggle(label: String, initial: Boolean) = CheckBox(context).also {
        it.text = label
        it.setTextColor(Color.WHITE)
        it.isChecked = initial
        addView(it)
    }

    private fun siteSettings() = panel(t("Instalación","Site")) { d ->
        val c = this@MainActivity
        val site = DtuSettings.site(c)
        note(t("Usa 0 para desactivar previsión, autonomía o ahorro. Sin separador de miles.",
            "Use 0 to disable estimates, runtime or savings. No thousands separators."))
        val kwp = field("Solar · kWp",site.kwp.toString())
        val cap = field(t("Batería útil · kWh","Usable battery · kWh"),site.capacity.toString())
        val rate = field(t("Precio de compra por kWh","Purchase price per kWh"),site.tariff.toString())
        val currency = field(t("Moneda · 3 letras","Currency · 3 letters"),site.currency)
        val rotation = field(t("Rotación · 0 o 15–3600 segundos","Rotation · 0 or 15–3600 seconds"),site.rotation.toString())
        val dim = toggle(t("Atenuar de noche","Dim at night"),site.dim)
        note(t("Calibración: compara con el medidor de día. Cambiar factores, signo o serie abre otro historial.",
            "Calibration: compare with the meter in daylight. Changing scale, sign or serial starts a separate log."))
        note(flow.readings())
        val pv = field(t("Factor de potencia solar","Solar power multiplier"),site.pvScale.toString())
        val net = field(t("Factor de red · −1 invierte","Grid multiplier · −1 reverses"),site.gridScale.toString())
        val reverse = toggle(t("Invertir signo de batería","Reverse battery sign"),site.batterySign < 0)
        val serials = field(t("Series Solarman por IP, separadas por comas · 0 automático",
            "Solarman serials per IP, comma-separated · 0 automatic"),site.serials.joinToString(","))
        action(getString(R.string.dialog_save)) {
            fun EditText.number() = text.toString().trim().replace(',','.').toDouble()
            val updated = runCatching {
                Site(kwp.number(),cap.number(),rate.number(),currency.text.toString().trim().uppercase(),
                    pv.number(), net.number(), serials.text.toString().trim().takeIf { it.isNotEmpty() }
                        ?.split(',')?.map { it.trim().toLong() }.orEmpty(),
                    rotation.text.toString().trim().toInt(),dim.isChecked,if (reverse.isChecked) -1 else 1)
            }.getOrNull()
            if (updated == null) notice(t("Revisa valores, moneda y series.","Check values, currency and serials."))
            else { DtuSettings.site(c,updated); d.dismiss(); restart() }
        }
    }

    private fun homeSettings(): Unit = panel("Home Assistant") { d ->
        val c = this@MainActivity
        val old = HomeAssistant.config(c)
        note(t("Solo lectura. Solar sustituye a los inversores locales. Déjalo vacío para añadir solo batería.",
            "Read only. Solar replaces local inverters. Leave it empty for battery only."))
        if (old != null) action(t("Desconectar y borrar token","Disconnect and remove token")) {
            HomeAssistant.clear(c); d.dismiss(); restart()
        }
        val url = field("HTTPS · https://ha.example.org:8123",old?.url.orEmpty())
        val token = field("Token",secret=true)
        val solar = field("Solar · sensor.pv  (W / kW)",old?.solar.orEmpty())
        val grid = field(t("Red · positivo exporta","Grid · positive export")+"  (W / kW)",old?.grid.orEmpty())
        val soc = field(t("Batería · nivel (%)","Battery · level (%)"),old?.soc.orEmpty())
        val battery = field(t("Batería · positivo descarga","Battery · positive discharge")+"  (W / kW)",old?.battery.orEmpty())
        val history = toggle(t("Recuperar hoy desde Recorder (requiere sensor solar)",
            "Recover today from Recorder (solar sensor required)"),HomeAssistant.history(c))
        action(t("Probar conexión y sensores","Test connection and sensors")) {
            fun EditText.value() = text.toString().trim()
            val cfg = HaConfig(url.value().trimEnd('/'),solar.value(),grid.value(),soc.value(),battery.value())
            val secret = token.value()
            if (runCatching { cfg.validate() }.isFailure || secret.isBlank() || secret.any { it.isWhitespace() } ||
                history.isChecked && cfg.solar.isBlank()) {
                notice(t("Revisa HTTPS, token y entidades sensor.*","Check HTTPS, token and sensor.* entities"))
                return@action
            }
            val recover = history.isChecked
            token.text.clear()
            load("Home Assistant", { cfg.diagnose(secret, es) }) { results ->
                panel(t("Diagnóstico","Diagnostics")) { confirm ->
                    results.forEach { note(it.first) }
                    if (results.all { it.second }) action(getString(R.string.dialog_save)) {
                        runCatching { HomeAssistant.save(c,cfg,secret); HomeAssistant.history(c,recover) }
                            .onSuccess { confirm.dismiss(); restart() }
                            .onFailure { notice(t("No se pudo guardar el token","Unable to save token")) }
                    }
                    action(t("Volver","Back")) { homeSettings() }
                }
            }
        }
    }
}
