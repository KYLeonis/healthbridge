package local.healthbridge

import android.content.Context
import android.content.SharedPreferences
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

internal object BackgroundSync {
    private const val WORK_NAME = "samsung-health-background-sync"
    const val STARTED = "started"
    private const val THROUGH = "through"
    private const val STATUS = "status"

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences("background_sync", Context.MODE_PRIVATE)

    fun enabled(context: Context) = preferences(context).contains(STARTED)

    fun status(context: Context): String = if (enabled(context)) {
        preferences(context).getString(STATUS, null) ?: "等待系统调度。"
    } else {
        "后台同步已关闭。"
    }

    @Synchronized
    private fun setStart(context: Context, start: Long) {
        preferences(context).edit().putLong(STARTED, start).putLong(THROUGH, start)
            .putString(STATUS, "后台同步已启用，等待系统调度。")
            .apply()
    }

    @Synchronized
    private fun clear(context: Context) {
        preferences(context).edit().clear().apply()
    }

    suspend fun enable(context: Context) {
        val start = Instant.now().toEpochMilli()
        val work = PeriodicWorkRequestBuilder<BackgroundSyncWorker>(1, TimeUnit.HOURS)
            .setInputData(workDataOf(STARTED to start))
            .build()
        setStart(context, start)
        try {
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, work)
                .await()
        } catch (error: Exception) {
            clear(context)
            throw error
        }
    }

    suspend fun disable(context: Context) {
        clear(context)
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME).await()
    }

    @Synchronized
    fun cursor(context: Context, start: Long): Instant? {
        val prefs = preferences(context)
        if (start <= 0 || prefs.getLong(STARTED, 0) != start) return null
        return Instant.ofEpochMilli(prefs.getLong(THROUGH, start))
    }

    @Synchronized
    fun report(context: Context, start: Long, status: String, through: Instant? = null) {
        val prefs = preferences(context)
        if (prefs.getLong(STARTED, 0) != start) return
        val edit = prefs.edit().putString(STATUS, status)
        if (through != null) edit.putLong(THROUGH, through.toEpochMilli())
        edit.apply()
    }
}

class BackgroundSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val start = inputData.getLong(BackgroundSync.STARTED, 0)
        val from = BackgroundSync.cursor(applicationContext, start) ?: return Result.success()
        val now = Instant.ofEpochMilli(Instant.now().toEpochMilli())
        val until = minOf(now, from.plus(Duration.ofDays(1)))
        if (until <= from) return Result.success()
        return try {
            val imported = PersonalBridge(applicationContext).syncChanges(from, until)
            currentCoroutineContext().ensureActive()
            val status = if (imported == 0) {
                "后台核对完成，本次没有可导入的变更。"
            } else {
                "后台检查完成，Health Connect 确认了 $imported 条提交。"
            }
            BackgroundSync.report(applicationContext, start, status, until)
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: PersonalBridge.WriteInterrupted) {
            val status = "后台导入中断，已确认 ${error.acknowledged}/${error.total} 条。${errorDescription(error.cause)}"
            BackgroundSync.report(applicationContext, start, status)
            Result.retry()
        } catch (error: PersonalBridge.Unavailable) {
            BackgroundSync.report(applicationContext, start, errorDescription(error))
            Result.success()
        } catch (error: Exception) {
            BackgroundSync.report(applicationContext, start, errorDescription(error))
            Result.retry()
        }
    }
}
