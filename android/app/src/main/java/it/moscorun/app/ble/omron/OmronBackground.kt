package it.moscorun.app.ble.omron

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import it.moscorun.app.settings.KeystoreTokenCipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Filtered BLE PendingIntent wakes the process on advertisements; periodic work is a recovery path, not a timer guarantee. */
object OmronBackground {
    private const val PERIODIC = "omron-periodic"
    private const val EVENT = "omron-advertisement"
    private const val ACTION = "it.moscorun.app.OMRON_ADVERTISEMENT"

    fun schedule(context: Context) {
        if (Build.VERSION.SDK_INT < 31) return
        val p = OmronCoordinator(context).activeProfile()
        val manager = WorkManager.getInstance(context)
        if (p == null || p.confirmedAt == null || p.revoked) {
            manager.cancelUniqueWork(PERIODIC)
            stopScan(context)
            return
        }
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<OmronWorker>(15, TimeUnit.MINUTES).build())
        if (p.automatic) registerScan(context, p.address) else stopScan(context)
    }

    fun trigger(context: Context) {
        if (Build.VERSION.SDK_INT < 31) return
        WorkManager.getInstance(context).enqueueUniqueWork(EVENT, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<OmronWorker>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
    }

    fun clearLocal(context: Context) {
        if (Build.VERSION.SDK_INT >= 31) stopScan(context)
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(context).cancelUniqueWork(EVENT)
        context.deleteDatabase("omron.db")
        context.getSharedPreferences("omron-status", Context.MODE_PRIVATE).edit().clear().commit()
        runCatching { KeystoreTokenCipher("moscorun-omron-key").forget() }
    }

    @RequiresApi(31)
    @SuppressLint("MissingPermission")
    private fun registerScan(context: Context, address: String) {
        if (!OmronCoordinator.hasPermissions(context)) return
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        val pending = pending(context)
        val filter = ScanFilter.Builder().setDeviceAddress(address).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).setReportDelay(0).build()
        val code = scanner.startScan(listOf(filter), settings, pending)
        check(code == 0 || code == ScanCallback.SCAN_FAILED_ALREADY_STARTED) { "Scansione OMRON in background non disponibile." }
    }

    @RequiresApi(31)
    @SuppressLint("MissingPermission")
    private fun stopScan(context: Context) {
        if (!OmronCoordinator.hasPermissions(context)) return
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        runCatching { scanner.stopScan(pending(context)) }
    }

    @RequiresApi(31)
    private fun pending(context: Context) = PendingIntent.getBroadcast(context, 7322,
        Intent(context, OmronScanReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

    class OmronScanReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION) trigger(context)
        }
    }
}

class OmronWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 31) return@withContext Result.success()
        try {
            val result = OmronCoordinator(applicationContext).sync(read = true, background = true)
            runCatching { OmronBackground.schedule(applicationContext) }
            if (result.retry && runAttemptCount < 4) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (runAttemptCount < 4) Result.retry() else Result.failure()
        }
    }
}
