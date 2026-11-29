package br.leitorecu

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.widget.RemoteViews

/**
 * Mantém o app vivo em segundo plano (multimídia com o GPS ou a música na frente): o Android não fecha um app
 * com serviço em primeiro plano. A leitura continua na tela principal, que fica aberta atrás; o widget e a
 * notificação mostram os valores.
 */
class CarService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = notification(this, intent?.getStringExtra("text") ?: "Aguardando o carro…")
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(ID, n)
        } catch (_: Exception) {
            // sem permissão de Bluetooth ainda (Android 14): segue sem primeiro plano
            stopSelf()
        }
        return START_STICKY
    }

    companion object {
        private const val ID = 7
        private const val CH = "conexao"

        private fun channel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                if (nm.getNotificationChannel(CH) == null)
                    nm.createNotificationChannel(NotificationChannel(CH, "Conexão com o carro", NotificationManager.IMPORTANCE_LOW))
            }
        }

        private fun notification(ctx: Context, text: String): Notification {
            channel(ctx)
            val pi = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CH) else @Suppress("DEPRECATION") Notification.Builder(ctx)
            return b.setContentTitle("LeitorECU").setContentText(text).setSmallIcon(R.drawable.ic_launcher)
                .setOngoing(true).setContentIntent(pi).build()
        }

        fun start(ctx: Context, text: String = "Aguardando o carro…") {
            try {
                val i = Intent(ctx, CarService::class.java).putExtra("text", text)
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (_: Exception) {
                // Android 12+: não pode iniciar em segundo plano; inicia quando o app vier para a frente
            }
        }

        /** Troca o texto da notificação (sem reiniciar o serviço). */
        fun update(ctx: Context, text: String) {
            try { ctx.getSystemService(NotificationManager::class.java).notify(ID, notification(ctx, text)) } catch (_: Exception) {}
        }

        fun stop(ctx: Context) { try { ctx.stopService(Intent(ctx, CarService::class.java)) } catch (_: Exception) {} }
    }
}

/**
 * Abre o app quando a multimídia liga (ignição). Muitas multimídias não desligam de verdade: dormem com a chave
 * desligada e acordam com ela; nesse caso o app continua aberto e reconecta sozinho (Conectar sozinho).
 * No Android 10+ abrir uma tela "sozinho" exige a permissão "Sobrepor a outros apps" (pedida no menu).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val cfg = ctx.getSharedPreferences("cfg", 0)
        if (!cfg.getBoolean("boot_open", true)) return
        CarService.start(ctx)
        try {
            ctx.startActivity(Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_BOOT, true))
        } catch (_: Exception) {
        }
    }
}

/**
 * Widget da tela inicial: 1 valor grande e 3 pequenos (escolhidos no menu ⋮ → Widget), mais o estado da conexão.
 * Os valores vêm da leitura do app (a cada ~2 s) e ficam guardados para aparecer mesmo depois de reiniciar.
 */
class CarWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = render(ctx, mgr, ids)

    companion object {
        val DEFAULT_KEYS = listOf("cons_kml", "trip_kml", "cons_lh", "agua")
        private val V = intArrayOf(R.id.w_v0, R.id.w_v1, R.id.w_v2, R.id.w_v3)
        private val L = intArrayOf(R.id.w_l0, R.id.w_l1, R.id.w_l2, R.id.w_l3)
        private val U = intArrayOf(R.id.w_u0, R.id.w_u1, R.id.w_u2, R.id.w_u3)

        fun keys(ctx: Context): List<String> {
            val s = ctx.getSharedPreferences("cfg", 0).getString("widget_keys", null)
            val l = s?.split(",")?.filter { it.isNotBlank() } ?: DEFAULT_KEYS
            return (l + DEFAULT_KEYS).take(4)
        }

        fun saveKeys(ctx: Context, k: List<String>) =
            ctx.getSharedPreferences("cfg", 0).edit().putString("widget_keys", k.joinToString(",")).apply()

        /** Guarda os textos e redesenha todos os widgets. [cells] = (nome, valor, unidade). */
        fun push(ctx: Context, status: String, cells: List<Triple<String, String, String>>) {
            val e = ctx.getSharedPreferences("widget", 0).edit().putString("status", status)
            cells.forEachIndexed { i, (l, v, u) -> e.putString("l$i", l).putString("v$i", v).putString("u$i", u) }
            e.apply()
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, CarWidget::class.java))
            if (ids.isNotEmpty()) render(ctx, mgr, ids)
        }

        /** Só o estado (ex.: desconectado): valores ficam "--". */
        fun status(ctx: Context, status: String) {
            val p = ctx.getSharedPreferences("widget", 0)
            push(ctx, status, (0..3).map { Triple(p.getString("l$it", "") ?: "", "--", p.getString("u$it", "") ?: "") })
        }

        private fun render(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
            val p = ctx.getSharedPreferences("widget", 0)
            val rv = RemoteViews(ctx.packageName, R.layout.widget_car)
            for (i in 0..3) {
                rv.setTextViewText(V[i], p.getString("v$i", "--"))
                rv.setTextViewText(L[i], (p.getString("l$i", null) ?: Modules.byKey(keys(ctx)[i])?.name ?: "").uppercase())
                rv.setTextViewText(U[i], p.getString("u$i", ""))
            }
            rv.setTextViewText(R.id.w_status, p.getString("status", "Toque para abrir o LeitorECU"))
            val pi = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            rv.setOnClickPendingIntent(R.id.w_root, pi)
            mgr.updateAppWidget(ids, rv)
        }
    }
}
