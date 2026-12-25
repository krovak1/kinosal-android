package cz.marek.kinosal

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Hlídá nahrávání jednoho videa do cloudu i se zavřenou aplikací: průběh v oznámení a nakonec „Připraveno“. */
class AwayWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    companion object {
        const val EXTRA_MEDIA = "cz.marek.kinosal.MEDIA"
        private const val CH_RUN = "cloud_prubeh"
        private const val CH_READY = "cloud_pripraveno"

        /** Požadavek, jehož okno má uživatel právě otevřené (oznámení „Připraveno“ by bylo navíc). */
        @Volatile var visible: String? = null
        /** Aplikace je na obrazovce (v pozadí se oznámení pošle, i když okno zůstalo otevřené). */
        @Volatile var foreground = false

        fun start(ctx: Context, a: CloudAcc, rid: String, mediaId: Long, title: String) {
            val w = OneTimeWorkRequestBuilder<AwayWorker>()
                .setInputData(workDataOf("acc" to a.id, "rid" to rid, "media" to mediaId, "title" to title,
                    "since" to System.currentTimeMillis()))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("cloud-$rid", ExistingWorkPolicy.KEEP, w)
        }

        fun stop(ctx: Context, rid: String) { WorkManager.getInstance(ctx).cancelUniqueWork("cloud-$rid") }
    }

    private val rid get() = inputData.getString("rid").orEmpty()
    private val title get() = inputData.getString("title").orEmpty()
    private val nid get() = rid.hashCode()

    private fun channels() {
        val m = applicationContext.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel(CH_RUN, "Průběh nahrávání do cloudu", NotificationManager.IMPORTANCE_LOW))
        m.createNotificationChannel(NotificationChannel(CH_READY, "Video připravené k přehrání", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun open() = PendingIntent.getActivity(applicationContext, nid,
        Intent(applicationContext, MainActivity::class.java).putExtra(EXTRA_MEDIA, inputData.getLong("media", -1))
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun builder(ch: String, text: String) = NotificationCompat.Builder(applicationContext, ch)
        .setSmallIcon(R.drawable.ic_launcher_monochrome).setContentTitle(title).setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open())

    private fun running(st: AwayStatus?): Notification {
        val p = ((st?.progress ?: 0f) * 100).toInt()
        return builder(CH_RUN, st?.text() ?: "Čekám na server doma…").setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setProgress(100, p, st == null || st.state == "waiting").build()
    }

    private fun info(n: Notification) = if (Build.VERSION.SDK_INT >= 29)
        ForegroundInfo(nid, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(nid, n)

    override suspend fun getForegroundInfo(): ForegroundInfo { channels(); return info(running(null)) }

    private fun allowed() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        Clouds.init(applicationContext)
        channels()
        val a = Clouds.get(inputData.getString("acc").orEmpty()) ?: return@withContext Result.failure()
        val since = inputData.getLong("since", 0)
        var seen = false
        var gone = 0
        try { setForeground(info(running(null))) } catch (_: Exception) {}     // bez něj běží dál, jen kratší dobu
        while (System.currentTimeMillis() - since < 12 * 3600_000L) {
            val st = try { Away.status(a, rid) } catch (_: Exception) { delay(20_000); continue }
            if (st == null && seen && ++gone >= 3) return@withContext Result.success()          // zrušeno z jiného zařízení
            if (st != null) { seen = true; gone = 0 }
            if (st != null && (st.state == "ready" || st.state == "error")) {
                if (!(foreground && visible == rid) && allowed()) {
                    val n = builder(CH_READY, if (st.state == "ready") "Připraveno. Klepnutím spustíte." else st.text())
                        .setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build()
                    try { NotificationManagerCompat.from(applicationContext).notify(nid + 1, n) } catch (_: SecurityException) {}
                }
                return@withContext Result.success()
            }
            try { setForeground(info(running(st))) } catch (_: Exception) {}
            delay(if (seen) 10_000 else 6_000)
        }
        Result.success()
    }
}
