package id.rifqibotz.sharelink

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.RemoteViews
import android.widget.Toast

/**
 * Widget layar-utama 1 baris: ketuk untuk nyalakan/matikan gelembung, tanpa buka app.
 * Memakai jalur yang sama dengan switch di app (BubbleService.start/stop + cek izin overlay),
 * supaya baik widget maupun app selalu menunjukkan status yang sama.
 */
class BubbleWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_TOGGLE = "id.rifqibotz.sharelink.WIDGET_TOGGLE"

        /** Panggil ini tiap kali status gelembung berubah (nyala/mati/dihapus), dari mana saja. */
        fun refresh(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, BubbleWidgetProvider::class.java))
            if (ids.isNotEmpty()) mgr.updateAppWidget(ids, buildViews(context))
        }

        private fun buildViews(context: Context): RemoteViews {
            val on = BubbleService.prefs(context).getBoolean("enabled", false)
            val v = RemoteViews(context.packageName, R.layout.widget_bubble)
            v.setTextViewText(R.id.widget_label, if (on) "Gelembung: ON" else "Gelembung: OFF")
            v.setTextViewText(R.id.widget_sub, if (on) "Ketuk untuk matikan" else "Ketuk untuk nyalakan")
            v.setInt(R.id.widget_dot, "setBackgroundResource", if (on) R.drawable.widget_dot_on else R.drawable.widget_dot_off)
            val pi = PendingIntent.getBroadcast(
                context, 0, Intent(context, BubbleWidgetProvider::class.java).setAction(ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            v.setOnClickPendingIntent(R.id.widget_root, pi)
            return v
        }
    }

    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        mgr.updateAppWidget(ids, buildViews(context))
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_TOGGLE) return
        val isOn = BubbleService.prefs(context).getBoolean("enabled", false)
        if (isOn) {
            BubbleService.stop(context)
        } else if (!Settings.canDrawOverlays(context)) {
            Toast.makeText(context, "Izinkan dulu \"Tampil di atas aplikasi lain\" untuk Sharelink", Toast.LENGTH_LONG).show()
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } else {
            BubbleService.start(context)
        }
        refresh(context)
    }
}
