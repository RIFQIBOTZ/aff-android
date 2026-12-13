package id.rifqibotz.sharelink

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.RemoteViews
import android.widget.Toast

/**
 * Widget layar-utama: ketuk untuk nyalakan/matikan gelembung, tanpa buka app.
 * Memakai jalur yang sama dengan switch di app (BubbleService.start/stop + cek izin overlay),
 * supaya baik widget maupun app selalu menunjukkan status yang sama.
 *
 * Bisa di-resize: kecil (kotak, ikon + ON/OFF saja, mirip widget streak Duolingo) atau
 * lebar (baris dengan label lengkap, mirip widget Waktu Pemakaian). Ukuran tiap instance
 * widget dibaca dari AppWidgetManager, bukan dari satu layout tetap.
 */
class BubbleWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_TOGGLE = "id.rifqibotz.sharelink.WIDGET_TOGGLE"
        private const val COMPACT_MAX_WIDTH_DP = 110

        /** Panggil ini tiap kali status gelembung berubah (nyala/mati/dihapus), dari mana saja. */
        fun refresh(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, BubbleWidgetProvider::class.java))
            for (id in ids) mgr.updateAppWidget(id, buildViews(context, mgr.getAppWidgetOptions(id)))
        }

        private fun buildViews(context: Context, options: Bundle?): RemoteViews {
            val on = BubbleService.prefs(context).getBoolean("enabled", false)
            val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: Int.MAX_VALUE
            val compact = minW in 1 until COMPACT_MAX_WIDTH_DP
            val v = RemoteViews(context.packageName, if (compact) R.layout.widget_bubble_compact else R.layout.widget_bubble)
            v.setTextViewText(R.id.widget_label, if (compact) (if (on) "ON" else "OFF") else (if (on) "Gelembung: ON" else "Gelembung: OFF"))
            if (!compact) v.setTextViewText(R.id.widget_sub, if (on) "Ketuk untuk matikan" else "Ketuk untuk nyalakan")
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
        for (id in ids) mgr.updateAppWidget(id, buildViews(context, mgr.getAppWidgetOptions(id)))
    }

    /** Dipanggil sistem saat pengguna selesai menyeret resize handle widget ke ukuran baru. */
    override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle) {
        super.onAppWidgetOptionsChanged(context, mgr, id, newOptions)
        mgr.updateAppWidget(id, buildViews(context, newOptions))
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_TOGGLE) return
        val isOn = BubbleService.prefs(context).getBoolean("enabled", false)
        when {
            isOn -> BubbleService.stop(context)
            !Settings.canDrawOverlays(context) -> {
                Toast.makeText(context, "Izinkan dulu \"Tampil di atas aplikasi lain\" untuk Sharelink", Toast.LENGTH_LONG).show()
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            else -> {
                // Saat app sudah ditutup total, sebagian HP (biasanya yang "Autostart"/latar belakangnya
                // dibatasi) menolak menyalakan service dari widget. Ini tidak selalu bisa dideteksi lebih
                // awal, jadi ditangkap di sini dan dikasih tahu lewat Toast, bukan diam tanpa reaksi.
                try {
                    BubbleService.start(context)
                } catch (e: Exception) {
                    Toast.makeText(
                        context,
                        "Gagal nyalain dari widget. Buka app Sharelink sekali dulu, lalu cek izin Autostart/\"Tanpa batasan\" baterai untuk Sharelink di Setelan HP.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        refresh(context)
    }
}
