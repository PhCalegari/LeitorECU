package br.leitorecu

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Aba "Pista": velocidade pelo GPS, marcha (GPS ÷ rotação da ECU, com calibração automática),
 * cronômetro 0–100, gráfico de aceleração por marcha e gravação da sessão em CSV.
 */
@SuppressLint("MissingPermission", "SetTextI18n")
class DragPage(
    private val act: Activity,
    private val ecuNow: () -> Map<String, Double>,
    private val blocksNow: () -> Map<Int, ByteArray>,
) : LocationListener {

    // descoberta automática da velocidade dentro da ECU
    private val finder = SpeedFinder()
    private lateinit var speedFindTv: TextView

    // linha com os dados da central (mostra na hora se a ECU está respondendo)
    private lateinit var ecuTv: TextView
    private val ecuTick = object : Runnable {
        override fun run() {
            showEcu()
            Handler(Looper.getMainLooper()).postDelayed(this, 300)
        }
    }

    /** Hora da última velocidade da central mostrada (se recente, o GPS não sobrescreve o número grande). */
    private var ecuSpeedAt = 0L

    private fun showEcu() {
        val e = ecuNow()
        val t = e["_t"]
        // velocidade da central no número grande: sem o atraso do GPS e funciona em túnel/garagem
        val ve = e["vel_ecu"]
        if (ve != null && t != null && System.currentTimeMillis() - t < 2000) {
            speedTv.text = String.format(br, "%.0f", ve)
            updateGear(SystemClock.elapsedRealtime().toDouble(), ve / SpeedMap.dashFactor, e["rpm"])
            ecuSpeedAt = System.currentTimeMillis()
            speedUnitTv.text = speedUnit()
        }
        // a luz da frente diz se a central responde (verde) ou parou (vermelho); os números ficam em branco
        fun light(c: Int, s: String): CharSequence {
            val sp = android.text.SpannableString("●  $s")
            sp.setSpan(android.text.style.ForegroundColorSpan(c), 0, 1, 0)
            return sp
        }
        if (t == null || System.currentTimeMillis() - t > 5000) {
            ecuTv.setTextColor(Ui.RED)
            ecuTv.text = light(Ui.RED, "Central sem dados novos. Confira a conexão no topo da tela.")
            return
        }
        ecuTv.setTextColor(Ui.TEXT)
        fun f(k: String, d: Int) = e[k]?.let { String.format(Locale("pt", "BR"), "%.${d}f", it) } ?: "--"
        ecuTv.text = light(Ui.GREEN, if (Car.obd) "${f("rpm", 0)} rpm   pedal ${f("pedal", 0)} %   ${f("agua", 0)} °C   carga ${f("carga", 0)} %"
            else "${f("rpm", 0)} rpm   pedal ${f("pedal1", 0)} %   ${f("agua", 0)} °C   injeção ${f("inj", 1)} ms")
    }

    private enum class St { OFF, WAIT_STOP, ARMED, RUNNING, DONE }

    private val br = Locale("pt", "BR")
    private val ui = Handler(Looper.getMainLooper())
    private val lm = act.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val prefs = act.getSharedPreferences("drag", 0)

    // ---- 0–100 ----
    private var st = St.OFF
    private var prevT = 0.0      // ms (base elapsedRealtime)
    private var prevV = 0.0      // km/h
    private var tStart = 0.0
    private val splits = linkedMapOf<Int, Double>()
    private var maxRpm = 0.0
    private val fixTimes = ArrayDeque<Long>()

    // ---- marcha ----
    private val gears = Gears(prefs)
    private val ratioHist = ArrayDeque<Pair<Double, Double>>()   // (t, km/h por 1000 rpm)
    private var gearNow = 0

    // ---- aceleração ----
    private var accel = 0.0       // m/s², suavizada
    private var pedalFilter = true
    private val curve = GearCurve()

    // ---- gravação ----
    private var recording = false
    private val rec = StringBuilder()
    private var recKeys: List<String> = emptyList()
    private var recRows = 0

    // ---- views ----
    private val speedTv: TextView
    private lateinit var speedUnitTv: TextView
    private var lastGps: Double? = null
    private val gearTv: TextView
    private val gearInfo: TextView
    private val clockTv: TextView
    private val statusTv: TextView
    private val splitTvs: Map<Int, TextView>
    private val gpsTv: TextView
    private val histTv: TextView
    private val btnGps: Button
    private val btnRec: Button
    private val btnFilter: Button
    private val graph: GearGraphView
    val view: View

    private fun tv(s: String, size: Float, color: Int = Ui.TEXT, bold: Boolean = false) = TextView(act).apply {
        text = s; textSize = size; setTextColor(color); gravity = Gravity.CENTER
        typeface = if (bold) Ui.BODY_MED else Ui.BODY
    }

    /** Título de seção: à esquerda, claro, sem caixa alta. */
    private fun heading(s: String) = tv(s, 16f, Ui.TEXT, true).apply {
        gravity = Gravity.START; setPadding(dp(2), dp(22), 0, dp(6))
    }

    private val dens = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * dens).toInt()

    private fun btn(s: String, f: () -> Unit) = Button(act).apply {
        text = s; isAllCaps = false; setOnClickListener { f() }
        minWidth = 0; minimumWidth = 0; minHeight = dp(42); minimumHeight = dp(42)
        setPadding(dp(6), 0, dp(6), 0); textSize = 13f
        maxLines = 2
        Ui.style(this, Ui.Kind.GHOST)
    }

    /** Número grande que encolhe para caber (Android 8+). */
    private fun big(tv: TextView, maxSp: Int): LinearLayout.LayoutParams {
        tv.maxLines = 1
        if (Build.VERSION.SDK_INT >= 26)
            tv.setAutoSizeTextTypeUniformWithConfiguration(14, maxSp, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        return LinearLayout.LayoutParams(-1, dp((maxSp * 1.3f).toInt()))
    }

    private fun row(vararg b: View) = LinearLayout(act).apply {
        setPadding(0, dp(4), 0, dp(4))
        b.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(8) })
        }
    }

    init {
        val muted = Ui.MUTED
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(16)) }
        btnGps = btn("Ativar GPS") { toggleGps() }.apply { Ui.style(this, Ui.Kind.PRIMARY) }
        btnRec = btn("● Gravar sessão") { toggleRec() }
        col.addView(row(btnGps, btnRec))
        statusTv = tv("Toque em “Ativar GPS” para medir velocidade, marcha e 0–100.", 15f,
            Ui.AMBER, true).apply { setPadding(dp(2), dp(10), dp(2), dp(4)); gravity = Gravity.START }
        col.addView(statusTv)

        // velocidade + marcha lado a lado, nos algarismos dos mostradores
        val bigSp = if (act.resources.configuration.screenWidthDp < 400) 64 else 76
        speedTv = tv("--", bigSp.toFloat(), Ui.TEXT, true).apply { Ui.num(this) }
        gearTv = tv("–", bigSp.toFloat(), Ui.GREEN, true).apply { Ui.num(this) }
        val sp = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; addView(speedTv, big(speedTv, bigSp)); speedUnitTv = tv(speedUnit(), 13f, muted); addView(speedUnitTv)
        }
        val gr = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; addView(gearTv, big(gearTv, bigSp)); addView(tv("marcha", 13f, muted))
        }
        col.addView(row(sp, gr))
        // textos corridos alinhados à esquerda (centralizados, as linhas quebradas ficavam tortas)
        ecuTv = tv("", 15f, Ui.TEXT).apply {
            gravity = Gravity.START; Ui.num(this, false); textSize = 16f; setPadding(dp(2), dp(10), dp(2), dp(6))
        }
        col.addView(ecuTv)
        ui.post(ecuTick)
        gearInfo = tv("", 13f, muted).apply { gravity = Gravity.START; setPadding(dp(2), dp(2), dp(2), dp(2)) }
        col.addView(gearInfo)
        speedFindTv = tv("", 13f, Ui.AMBER).apply { gravity = Gravity.START; setPadding(dp(2), dp(2), dp(2), dp(6)) }
        col.addView(speedFindTv)
        // velocidade e ajuste ao painel já estão certos: os botões de procurar/igualar saíram da tela
        // (as funções continuam no código caso precise de novo)

        // 0–100
        col.addView(heading("Cronômetro 0–100"))
        clockTv = tv("0,00 s", 44f, Ui.TEXT, true).apply { Ui.num(this) }
        col.addView(clockTv, big(clockTv, 44))
        // parciais em 3 colunas (cabe em tela estreita)
        splitTvs = TARGETS.associateWith { tv("--", 22f, Ui.TEXT, true).apply { Ui.num(this) } }
        col.addView(row(*TARGETS.map { t ->
            LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                addView(tv("0–$t", 12f, muted)); addView(splitTvs.getValue(t))
            }
        }.toTypedArray()))
        col.addView(row(btn("Nova medição 0–100") { rearm() }))
        gpsTv = tv("", 12f, muted).apply { gravity = Gravity.START; setPadding(dp(2), dp(4), dp(2), 0) }
        col.addView(gpsTv)

        // gráfico por marcha
        col.addView(heading("Aceleração por marcha"))
        graph = GearGraphView(act, curve)
        col.addView(graph, LinearLayout.LayoutParams(-1, (act.resources.displayMetrics.density * 280).toInt()))
        btnFilter = btn("Filtro: só pé embaixo") { pedalFilter = !pedalFilter; updateFilterBtn() }
        col.addView(row(btnFilter, btn("Limpar gráfico") { curve.clear(); graph.invalidate() }))
        col.addView(row(btn("Voltar marchas ao padrão") { gears.reset(); gearNow = 0; showGearInfo() }))

        // histórico 0–100
        col.addView(heading("Histórico 0–100"))
        histTv = tv("", 14f).apply { gravity = Gravity.START; Ui.num(this, false); setPadding(dp(2), 0, 0, 0) }
        col.addView(histTv)
        col.addView(tv(
            "⚠ Use apenas em local fechado e seguro. Deixe o celular preso no suporte e não mexa nele dirigindo.\n" +
                    "Marcha: o app aprende sozinho as relações do câmbio – rode uma vez passando por todas as marchas. " +
                    "A precisão depende do GPS (mais leituras/s = melhor).",
            12f, muted).apply { setPadding(dp(2), dp(20), dp(2), 0); gravity = Gravity.START; setLineSpacing(0f, 1.2f) })
        view = ScrollView(act).apply { addView(col) }
        showHistory(); showGearInfo(); updateFilterBtn(); showSpeedFind()
    }

    private val prefsCfg get() = act.getSharedPreferences("cfg", 0)

    private fun speedUnit(): String {
        val fromEcu = System.currentTimeMillis() - ecuSpeedAt < 2000
        val src = if (fromEcu) "central" else "GPS"
        val adj = if (abs(SpeedMap.dashFactor - 1.0) < 0.001) "velocidade real"
            else String.format(br, "como o painel: %+.0f %%", (SpeedMap.dashFactor - 1) * 100)
        val gps = if (fromEcu) lastGps?.let { String.format(br, "  •  GPS %.0f", it * SpeedMap.dashFactor) } ?: "" else ""
        return "km/h ($src, $adj)$gps"
    }

    /**
     * O velocímetro do carro marca a mais de fábrica. Pergunta quanto o painel mostra numa velocidade constante e
     * calcula o fator só para exibir igual ao painel (consumo e km continuam com a velocidade real).
     */
    private fun askDash() {
        val real = SpeedMap.read(blocksNow()) ?: lastGps
        if (real == null || real < 20) {
            statusTv.text = "Para ajustar: GPS ligado (ou central conectada) e o carro a 40 km/h ou mais, em velocidade constante."
            return
        }
        val input = android.widget.EditText(act).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "ex.: 63"
            setTextColor(Ui.TEXT)
        }
        android.app.AlertDialog.Builder(act)
            .setTitle("Igualar ao painel do carro")
            .setMessage(String.format(br, "Velocidade real agora: %.0f km/h.\nQuanto o painel do carro está marcando?", real))
            .setView(input)
            .setPositiveButton("Salvar") { _, _ ->
                val dash = input.text.toString().replace(',', '.').toDoubleOrNull()
                if (dash != null && dash > 0) {
                    val f = (dash / real).coerceIn(0.85, 1.20)   // velocímetros ficam dentro dessa faixa
                    SpeedMap.saveDash(prefsCfg, f)
                    speedUnitTv.text = speedUnit()
                    statusTv.text = String.format(br, "Ajustado: o painel marca %+.0f %% em relação à velocidade real.", (f - 1) * 100)
                }
            }
            .setNeutralButton("Voltar à real") { _, _ ->
                SpeedMap.saveDash(prefsCfg, 1.0); speedUnitTv.text = speedUnit()
                statusTv.text = "Mostrando a velocidade real (GPS/central)."
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun showSpeedFind() {
        speedFindTv.text = if (SpeedMap.known) "Velocidade da central: ${SpeedMap.describe()} ✓"
        else finder.progress()
    }

    /** Compara a velocidade do GPS com todos os bytes da ECU até achar o byte da velocidade. */
    private fun feedFinder(v: Double, accuracy: Float) {
        if (SpeedMap.known || accuracy > 20f) return
        val b = blocksNow()
        if (b.isEmpty()) return
        finder.add(v, b)
        if (finder.samples % 5 == 0) {
            finder.best()?.let { r ->
                SpeedMap.lid = r.lid; SpeedMap.start = r.start; SpeedMap.len = r.len
                SpeedMap.scale = r.scale; SpeedMap.offset = r.offset
                SpeedMap.snap()   // km/h direto quando a conta der perto de "× 1"
                SpeedMap.save(prefsCfg)
                beep(true)
                statusTv.text = "Velocidade encontrada na central!"
            }
            showSpeedFind()
        }
    }

    private fun updateFilterBtn() {
        btnFilter.text = if (pedalFilter) "Filtro: só pé embaixo (>60 %)" else "Filtro: todas as acelerações"
    }

    // ================= GPS =================
    private fun toggleGps() = if (st == St.OFF) startGps() else stopGps()

    fun startGps() {
        val perms = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (perms.any { act.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            act.requestPermissions(perms, REQ); return
        }
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            statusTv.text = "Ative a Localização (GPS) do celular."; return
        }
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, this, Looper.getMainLooper())
        st = St.WAIT_STOP
        btnGps.text = "Desligar GPS"; Ui.style(btnGps, Ui.Kind.GHOST)
        statusTv.text = "Aguardando sinal do GPS..."
    }

    fun stopGps() {
        try { lm.removeUpdates(this) } catch (_: Exception) {}
        st = St.OFF
        btnGps.text = "Ativar GPS"; Ui.style(btnGps, Ui.Kind.PRIMARY)
        statusTv.text = "GPS desligado."
        ui.removeCallbacks(tick)
        if (recording) toggleRec()
    }

    fun onPermission(granted: Boolean) {
        if (granted) startGps() else statusTv.text = "Sem permissão de localização não dá para medir."
    }

    override fun onLocationChanged(l: Location) {
        if (!l.hasSpeed()) return
        val t = l.elapsedRealtimeNanos / 1_000_000.0
        val v = l.speed * 3.6
        Gps.kmh = v; Gps.at = System.currentTimeMillis()      // usado pelo consumo (km/L)
        val ecu = ecuNow()
        val rpm = ecu["rpm"]
        // pedal principal (PR126, 21A3 – lido a cada ciclo junto com a velocidade); as pistas têm outra escala
        val pedal = ecu["pedal"] ?: ecu["pedal1"]

        val now = SystemClock.elapsedRealtime()
        fixTimes.addLast(now)
        while (fixTimes.isNotEmpty() && now - fixTimes.first() > 3000) fixTimes.removeFirst()
        gpsTv.text = String.format(br, "GPS: %.1f leituras/s • precisão ±%.0f m", fixTimes.size / 3.0, l.accuracy)
        // o número grande é o da central quando ela tem velocidade; senão, o do GPS
        if (System.currentTimeMillis() - ecuSpeedAt > 2000) {
            speedTv.text = String.format(br, "%.0f", v * SpeedMap.dashFactor)   // na escala do painel, se ajustado
        }
        lastGps = v

        // aceleração (m/s²) pela variação da velocidade do GPS
        val dt = (t - prevT) / 1000.0
        if (prevT > 0 && dt in 0.05..3.0) {
            val a = ((v - prevV) / 3.6) / dt
            accel = if (abs(accel) < 1e-9) a else accel * 0.4 + a * 0.6
        }

        feedFinder(v, l.accuracy)
        // marcha: usa a velocidade da central quando ela já foi descoberta (mais rápida que o GPS)
        updateGear(t, ecu["vel_ecu"]?.let { it / SpeedMap.dashFactor } ?: v, rpm)
        if (gearNow > 0 && rpm != null && v > 5 && accel > 0.05 && (!pedalFilter || (pedal ?: 0.0) >= 60.0)) {
            curve.add(gearNow, rpm, accel)
            graph.invalidate()
        }
        if (recording) record(t, v, rpm, ecu)
        run0to100(t, v, rpm)
        prevT = t; prevV = v
    }

    // ================= marcha =================
    private var lastGear = 0
    private var lastGearT = 0.0

    private fun updateGear(t: Double, v: Double, rpm: Double?) {
        if (rpm == null || rpm < 400 || v < 8) { gearNow = 0; gearTv.text = if (v < 3) "N/P" else "–"; return }
        val r = v / (rpm / 1000.0)                    // km/h por 1000 rpm
        ratioHist.addLast(t to r)
        while (ratioHist.isNotEmpty() && t - ratioHist.first().first > 2000) ratioHist.removeFirst()
        // relação estável por ~1 s (variação < 6 %) => marcha engatada, sem embreagem
        val rs = ratioHist.map { it.second }
        val stable = ratioHist.size >= 2 && t - ratioHist.first().first >= 900 &&
                (rs.max() - rs.min()) / rs.average() < 0.06
        if (stable && rpm >= 900) gears.learn(rs.average())
        val m = gears.match(r)
        val c = gears.centers
        when {
            m > 0 -> { gearNow = m; lastGear = m; lastGearT = t; gearTv.text = "${m}ª" }
            // rotação perto da lenta com o carro andando e sem bater com marcha nenhuma: embreagem ou ponto morto
            rpm < 1150 -> { gearNow = 0; gearTv.text = "N" }
            // oscilação rápida (troca de leitura, folga do câmbio): segura a última marcha por 1,5 s
            lastGear > 0 && t - lastGearT < 1500 && abs(c[lastGear - 1] - r) / c[lastGear - 1] < 0.15 -> {
                gearNow = lastGear; gearTv.text = "${lastGear}ª"
            }
            else -> { gearNow = 0; gearTv.text = "?" }
        }
        showGearInfo(r)
    }

    private fun showGearInfo(r: Double? = null) {
        val c = gears.centers
        gearInfo.text = (if (!gears.ready) "Aprendendo a escala das marchas (${gears.progress}): rode em marchas " +
                "diferentes, velocidade constante. Previsão" else if (Car.obd) "Câmbio (escala aprendida)"
                else "Câmbio de fábrica (dif. 4,36)") + ", km/h a cada 1000 rpm: " +
                c.mapIndexed { i, x -> "${i + 1}ª ${String.format(br, "%.1f", x)}" }.joinToString("  ") +
                (r?.let { String.format(br, "\nAgora: %.1f km/h /1000 rpm", it) } ?: "")
    }

    // ================= 0–100 =================
    private fun rearm() {
        if (st == St.OFF) { startGps(); return }
        st = St.WAIT_STOP
        splits.clear(); maxRpm = 0.0
        ui.removeCallbacks(tick)
        clockTv.text = "0,00 s"; showSplits()
        statusTv.text = "Pare o carro para armar."
    }

    private fun interp(t0: Double, v0: Double, t1: Double, v1: Double, target: Double): Double =
        if (v1 == v0) t1 else t0 + (target - v0) / (v1 - v0) * (t1 - t0)

    private val tick = object : Runnable {
        override fun run() {
            if (st != St.RUNNING) return
            clockTv.text = String.format(br, "%.2f s", (SystemClock.elapsedRealtime() - tStart) / 1000.0)
            ecuNow()["rpm"]?.let { maxRpm = max(maxRpm, it) }
            ui.postDelayed(this, 50)
        }
    }

    private fun run0to100(t: Double, v: Double, rpm: Double?) {
        when (st) {
            St.WAIT_STOP -> if (v < 1.0) {
                st = St.ARMED; statusTv.text = "PRONTO – pode acelerar!"; beep(false)
            }
            St.ARMED -> if (v >= START_KMH) {
                val tc = interp(prevT, prevV, t, v, START_KMH)
                val slope = (v - prevV) / max(1.0, t - prevT)
                tStart = max(prevT, tc - START_KMH / max(slope, 1e-4))
                st = St.RUNNING; splits.clear(); maxRpm = 0.0
                statusTv.text = "Medindo 0–100..."
                ui.post(tick)
            }
            St.RUNNING -> {
                for (target in TARGETS) if (target !in splits && v >= target) {
                    splits[target] = (interp(prevT, prevV, t, v, target.toDouble()) - tStart) / 1000.0
                    showSplits()
                }
                rpm?.let { maxRpm = max(maxRpm, it) }
                when {
                    100 in splits -> finish()
                    (t - tStart) > 60_000 -> abort("Passou de 60 s – cancelado.")
                    v < 1.0 && (t - tStart) > 2000 -> abort("Carro parou – cancelado.")
                }
            }
            else -> {}
        }
    }

    private fun finish() {
        st = St.DONE
        ui.removeCallbacks(tick)
        val t100 = splits[100]!!
        clockTv.text = String.format(br, "%.2f s", t100)
        statusTv.text = "0–100 concluído! Toque em “Nova medição” para repetir."
        beep(true)
        val line = SimpleDateFormat("dd/MM HH:mm", br).format(Date()) +
                String.format(br, "  0–60 %.2f  0–100 %.2f s", splits[60] ?: 0.0, t100) +
                if (maxRpm > 0) String.format(br, "  (máx %.0f rpm)", maxRpm) else ""
        val hist = (listOf(line) + (prefs.getString("hist", "") ?: "").split("\n").filter { it.isNotBlank() }).take(15)
        prefs.edit().putString("hist", hist.joinToString("\n")).apply()
        showHistory()
    }

    private fun abort(msg: String) {
        st = St.WAIT_STOP
        ui.removeCallbacks(tick)
        statusTv.text = "$msg Pare o carro para armar de novo."
    }

    private fun showSplits() {
        fun f(k: Int) = splits[k]?.let { String.format(br, "%.2f", it) } ?: "--"
        for ((t, v) in splitTvs) v.text = f(t)
    }

    private fun showHistory() {
        histTv.text = (prefs.getString("hist", "") ?: "").ifBlank { "Nenhuma medição ainda." }
    }

    // ================= gravação =================
    private fun toggleRec() {
        if (!recording) {
            rec.setLength(0); recRows = 0
            recKeys = Modules.known.map { it.key }
            rec.append("hora;t_s;vel_gps_kmh;acel_ms2;marcha;kmh_por_1000rpm;fase_0a100;")
            rec.append(recKeys.joinToString(";")).append("\n")
            recording = true
            btnRec.text = "■ Parar gravação"
            btnRec.setTextColor(Ui.RED)   // luz vermelha: está gravando
            statusTv.text = "Gravando sessão..."
            if (st == St.OFF) startGps()
        } else {
            recording = false
            btnRec.text = "● Gravar sessão"
            Ui.style(btnRec, Ui.Kind.GHOST)
            if (recRows == 0) { statusTv.text = "Gravação vazia (sem leituras do GPS)."; return }
            try {
                statusTv.text = "Sessão salva ($recRows linhas): " + save(rec.toString())
            } catch (e: Exception) {
                statusTv.text = "Erro ao salvar: ${e.message}"
            }
        }
    }

    private var recStart = 0.0

    private fun record(t: Double, v: Double, rpm: Double?, ecu: Map<String, Double>) {
        if (recRows == 0) recStart = t
        val t0rec = recStart
        val ratio = if (rpm != null && rpm > 500) v / (rpm / 1000.0) else null
        val hora = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        fun n(x: Double?, d: Int = 2) = x?.let { String.format(br, "%.${d}f", it) } ?: ""
        rec.append(hora).append(';').append(n((t - t0rec) / 1000.0, 3)).append(';')
            .append(n(v, 1)).append(';').append(n(accel, 3)).append(';')
            .append(if (gearNow > 0) gearNow.toString() else "").append(';')
            .append(n(ratio, 2)).append(';').append(st.name).append(';')
            .append(recKeys.joinToString(";") { n(ecu[it]) }).append("\n")
        recRows++
    }

    private fun save(text: String): String {
        val name = "sessao_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".csv"
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/LeitorECU")
            }
            val uri = act.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw Exception("não foi possível criar o arquivo")
            act.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            return "Downloads/LeitorECU/$name"
        }
        val dir = File(act.getExternalFilesDir(null), "sessoes").apply { mkdirs() }
        File(dir, name).writeBytes(bytes)
        return File(dir, name).absolutePath
    }

    private fun beep(done: Boolean) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 100)
            tg.startTone(if (done) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP, 300)
            ui.postDelayed({ tg.release() }, 500)
        } catch (_: Exception) {}
    }

    @Deprecated("API < 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) { statusTv.text = "GPS desligado no celular." }

    companion object {
        const val REQ = 2
        private const val START_KMH = 3.0
        private val TARGETS = listOf(60, 80, 100)
    }
}

/**
 * Marchas pelas relações do câmbio. km/h a cada 1000 rpm = K ÷ relação da marcha, onde K depende do pneu e do
 * diferencial.
 * - Clio 1.0 16V Hi-Power: relações de FÁBRICA (1ª 4,09 · 2ª 2,24 · 3ª 1,39 · 4ª 1,03 · 5ª 0,79 · dif. 4,36);
 *   identifica a marcha desde o começo e só ajusta K devagar com o uso.
 * - OBD2 padrão (Logan 2015 1.0 16V, câmbio JH): relações 3,73 · 2,05 · 1,39 · 1,03 · 0,76. O diferencial e o
 *   pneu variam conforme a versão (as fichas dão 4,07 ou 4,92), então K é DESCOBERTO: junta as relações estáveis
 *   vistas na rua e procura o K que faz mais delas caírem em cima de alguma marcha.
 */
class Gears(private val prefs: android.content.SharedPreferences) {
    companion object {
        val RATIOS = doubleArrayOf(4.09, 2.24, 1.39, 1.03, 0.79)
        val RATIOS_OBD = doubleArrayOf(3.73, 2.05, 1.39, 1.03, 0.76)
        const val DIFF = 4.36
        // pneu 185/60 R14: diâmetro 14×25,4 + 2×111 = 577,6 mm; volta rodando (pneu achatado pelo peso) ≈ 1,79 m
        // K = 60 × 1,79 ÷ 4,36 ≈ 24,6. Confere com o carro: 5ª a 3000 rpm = 93,5 km/h reais (painel do carro: 100).
        const val K_DEFAULT = 24.6
        // Logan: pneu 185/65 R15 (~1,90 m por volta) com dif. 4,07 dá ~28; com 4,92 dá ~23 -> chute no meio
        const val K_OBD_GUESS = 25.5
        private const val AUTO_MIN = 60
    }

    private val obd = Car.obd
    private val ratios = if (obd) RATIOS_OBD else RATIOS
    private val kDefault = if (obd) K_OBD_GUESS else K_DEFAULT

    var k = kDefault; private set
    private var updates = 0

    /** Escala já conhecida (no Clio sempre; no OBD2 depois de descobrir). */
    var ready = !obd || prefs.getBoolean("gear_k_auto", false); private set
    private val seen = ArrayList<Double>()
    val progress get() = "${minOf(seen.size, AUTO_MIN)}/$AUTO_MIN"

    init {
        val saved = prefs.getFloat("gear_k", 0f).toDouble()
        if (obd) {
            k = if (saved > 0) saved else kDefault
        } else {
            k = if (saved > 0) saved else fromOldLearning() ?: K_DEFAULT
            // o K aprendido antes da correção da velocidade (× 1 → × 1,053) ficou ~5 % baixo: volta ao valor do pneu
            if (!prefs.getBoolean("gear_k_tire_v1", false)) {
                if (abs(k - K_DEFAULT) / K_DEFAULT > 0.03) k = K_DEFAULT
                prefs.edit().putFloat("gear_k", k.toFloat()).putBoolean("gear_k_tire_v1", true).apply()
            }
        }
    }

    /** Aproveita as marchas que a versão anterior aprendeu (centros com várias leituras) para estimar K. */
    private fun fromOldLearning(): Double? {
        val ks = ArrayList<Pair<Double, Double>>()   // (K estimado, peso)
        prefs.getString("gears", "")?.split(",")?.forEach { e ->
            val q = e.split(":"); if (q.size != 2) return@forEach
            val c = q[0].toDoubleOrNull() ?: return@forEach
            val n = q[1].toDoubleOrNull() ?: return@forEach
            if (n < 10) return@forEach
            val best = RATIOS.map { c * it }.minByOrNull { abs(it - K_DEFAULT) } ?: return@forEach
            if (abs(best - K_DEFAULT) / K_DEFAULT < 0.15) ks.add(best to n)
        }
        if (ks.isEmpty()) return null
        val est = ks.sumOf { it.first * it.second } / ks.sumOf { it.second }
        prefs.edit().putFloat("gear_k", est.toFloat()).apply()
        return est
    }

    /** km/h a cada 1000 rpm de cada marcha (1ª..5ª). */
    val centers: List<Double> get() = ratios.map { k / it }

    /**
     * Procura o K (18 a 34) que põe mais relações vistas a menos de 3 % de alguma marcha. Exige que pelo menos 2
     * marchas diferentes apareçam e que ~70 % das amostras se encaixem; empate: mais perto do chute.
     */
    private fun searchK(): Boolean {
        var bestK = 0.0; var bestScore = -1; var bestGears = 0
        var kk = 18.0
        while (kk <= 34.0) {
            var score = 0
            val hit = HashSet<Int>()
            for (r in seen) {
                val i = ratios.indices.minByOrNull { abs(kk / ratios[it] - r) / (kk / ratios[it]) } ?: continue
                if (abs(kk / ratios[i] - r) / (kk / ratios[i]) < 0.03) { score++; hit.add(i) }
            }
            if (score > bestScore || (score == bestScore && abs(kk - kDefault) < abs(bestK - kDefault))) {
                bestScore = score; bestK = kk; bestGears = hit.size
            }
            kk += 0.05
        }
        if (bestGears < 2 || bestScore < seen.size * 0.7) return false
        // refina: média dos K de cada amostra que encaixou
        val ks = seen.mapNotNull { r ->
            val i = ratios.indices.minByOrNull { abs(bestK / ratios[it] - r) } ?: return@mapNotNull null
            if (abs(bestK / ratios[i] - r) / (bestK / ratios[i]) < 0.03) r * ratios[i] else null
        }
        k = ks.average()
        return true
    }

    /** Relação estável vista (marcha engatada): ajusta só a escala K, devagar (ou descobre K no OBD2). */
    fun learn(r: Double) {
        if (!ready) {
            seen.add(r)
            if (seen.size > 400) seen.removeAt(0)
            if (seen.size >= AUTO_MIN && seen.size % 10 == 0 && searchK()) {
                ready = true
                prefs.edit().putFloat("gear_k", k.toFloat()).putBoolean("gear_k_auto", true).apply()
            }
            return
        }
        val c = centers
        val i = c.indices.minByOrNull { abs(c[it] - r) / c[it] } ?: return
        if (abs(c[i] - r) / c[i] > 0.10) return            // embreagem/troca: ignora
        k = k * 0.97 + (r * ratios[i]) * 0.03
        if (++updates % 20 == 0) prefs.edit().putFloat("gear_k", k.toFloat()).apply()
    }

    /** Número da marcha (1..5) para a relação atual, ou 0 se não bate com nenhuma (embreagem/troca). */
    fun match(r: Double): Int {
        if (!ready) return 0
        val c = centers
        val i = c.indices.minByOrNull { abs(c[it] - r) / c[it] } ?: return 0
        return if (abs(c[i] - r) / c[i] < 0.07) i + 1 else 0
    }

    fun reset() {
        k = kDefault; updates = 0; seen.clear(); ready = !obd
        prefs.edit().remove("gear_k").remove("gears").remove("gear_k_auto").apply()
    }
}

/** Média da aceleração por faixa de rotação (250 rpm), separada por marcha. */
class GearCurve {
    val bins = HashMap<Int, HashMap<Int, DoubleArray>>()   // marcha -> faixa -> [soma, n]

    fun add(gear: Int, rpm: Double, a: Double) {
        val b = (rpm / 250).toInt()
        val perGear: HashMap<Int, DoubleArray> = bins.getOrPut(gear) { HashMap() }
        val s: DoubleArray = perGear.getOrPut(b) { doubleArrayOf(0.0, 0.0) }
        s[0] = s[0] + a
        s[1] = s[1] + 1.0
    }

    fun clear() = bins.clear()
}

/** Gráfico: aceleração (m/s²) × rotação, uma linha por marcha. */
class GearGraphView(ctx: Context, private val curve: GearCurve) : View(ctx) {
    // uma cor por marcha (categorias, não alertas), com o mesmo brilho para nenhuma marcha "gritar" mais que outra
    private val colors = listOf("#5AB4F0", "#4CC38A", "#F2B33D", "#E87A6E", "#B08CFF", "#4DD0E1").map { Color.parseColor(it) }
    // tamanhos em dp/sp convertidos para pixels (iguais em qualquer densidade de tela)
    private val d = ctx.resources.displayMetrics.density
    private val sd = ctx.resources.displayMetrics.scaledDensity
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint().apply { color = Ui.LINE; strokeWidth = 1f * d }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * sd; color = Ui.MUTED; typeface = Ui.NUM_REG; fontFeatureSettings = "tnum"
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        c.drawColor(Ui.SURFACE)
        val l = 30f * d; val r = width - 8f * d; val top = 26f * d; val b = height - 22f * d
        val rpmMin = 1000.0; val rpmMax = 6500.0
        var aMax = 0.5
        curve.bins.values.forEach { m -> m.values.forEach { if (it[1] > 0) aMax = max(aMax, it[0] / it[1]) } }
        aMax = (aMax * 1.15)
        for (k in 0..4) {
            val y = b - (b - top) * k / 4
            c.drawLine(l, y, r, y, grid)
            c.drawText(String.format(Locale("pt", "BR"), "%.1f", aMax * k / 4), 2f * d, y + 4f * d, txt)
        }
        for (rpm in listOf(2000, 3000, 4000, 5000, 6000)) {
            val x = (l + (r - l) * (rpm - rpmMin) / (rpmMax - rpmMin)).toFloat()
            c.drawLine(x, top, x, b, grid)
            c.drawText("${rpm / 1000}k", x - 6f * d, b + 16f * d, txt)
        }
        c.drawText("m/s²", 2f * d, 16f * d, txt)
        if (curve.bins.isEmpty()) {
            c.drawText("Acelere em cada marcha", l + 8f * d, (top + b) / 2, txt)
            c.drawText("para formar as curvas.", l + 8f * d, (top + b) / 2 + 16f * d, txt); return
        }
        var lx = l + 40f * d
        for ((g, m) in curve.bins.toSortedMap()) {
            val col = colors[(g - 1).coerceIn(0, colors.size - 1)]
            line.color = col; dot.color = col
            val pts = m.toSortedMap().filter { it.value[1] > 0 }.map { (bin, s) ->
                val rpm = bin * 250 + 125.0
                val x = (l + (r - l) * (rpm - rpmMin) / (rpmMax - rpmMin)).toFloat()
                val y = (b - (b - top) * ((s[0] / s[1]) / aMax)).toFloat()
                x to y
            }
            val path = Path()
            pts.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x, y) else path.lineTo(x, y); c.drawCircle(x, y, 3f * d, dot) }
            if (pts.size > 1) c.drawPath(path, line)
            txt.color = col
            c.drawText("${g}ª", lx, 16f * d, txt)
            txt.color = Ui.MUTED
            lx += 30f * d
        }
    }
}
