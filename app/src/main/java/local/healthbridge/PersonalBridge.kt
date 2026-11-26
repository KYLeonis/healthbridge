package local.healthbridge

import android.app.Activity
import android.content.Context
import android.os.Parcelable
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import com.samsung.android.sdk.health.data.HealthDataService
import com.samsung.android.sdk.health.data.data.HealthDataPoint
import com.samsung.android.sdk.health.data.device.DeviceGroup
import com.samsung.android.sdk.health.data.error.HealthDataException
import com.samsung.android.sdk.health.data.permission.AccessType
import com.samsung.android.sdk.health.data.permission.Permission
import com.samsung.android.sdk.health.data.request.DataType
import com.samsung.android.sdk.health.data.request.DataTypes
import com.samsung.android.sdk.health.data.request.InstantTimeFilter
import com.samsung.android.sdk.health.data.response.DataResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToLong

internal class PersonalBridge(context: Context) {
    class Unavailable(message: String) : IllegalStateException(message)

    private val app = context.applicationContext
    private val store by lazy { HealthDataService.getStore(app) }
    private val sleepWrite = HealthPermission.getWritePermission(SleepSessionRecord::class)
    private val heartRateWrite = HealthPermission.getWritePermission(HeartRateRecord::class)
    private val samsungPermissions = setOf(
        Permission.of(DataTypes.SLEEP, AccessType.READ),
        Permission.of(DataTypes.HEART_RATE, AccessType.READ)
    )

    data class Preview(
        val sleep: List<SleepSessionRecord>,
        val heartRate: List<HeartRateRecord>,
        val skippedSleep: Int,
        val skippedHeartRateRecords: Int,
        val skippedHeartRateSamples: Int
    ) {
        val records: List<Record> get() = buildList {
            addAll(sleep)
            addAll(heartRate)
        }
    }

    class WriteInterrupted(val acknowledged: Int, val total: Int, cause: Exception) :
        Exception(cause)

    suspend fun requestSamsung(activity: Activity): Boolean {
        val missing = samsungPermissions - store.getGrantedPermissions(samsungPermissions)
        return missing.isEmpty() || store.requestPermissions(missing, activity).containsAll(missing)
    }

    private suspend fun requireSamsungPermissions() {
        if (!store.getGrantedPermissions(samsungPermissions).containsAll(samsungPermissions)) {
            throw Unavailable("请先授予三星健康的睡眠和心率读取权限。")
        }
    }

    fun connectClient(): HealthConnectClient = when (HealthConnectClient.getSdkStatus(app)) {
        HealthConnectClient.SDK_AVAILABLE -> HealthConnectClient.getOrCreate(app)
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
            throw Unavailable("需要安装或更新 Health Connect，完成后再试。")
        else -> throw Unavailable("当前设备或用户配置无法使用 Health Connect。")
    }

    fun writePermissions(records: List<Record>? = null): Set<String> = buildSet {
        if (records == null || records.any { it is SleepSessionRecord }) add(sleepWrite)
        if (records == null || records.any { it is HeartRateRecord }) add(heartRateWrite)
    }

    suspend fun preview(from: Instant, until: Instant): Preview = withContext(Dispatchers.Default) {
        require(from < until)
        requireSamsungPermissions()
        val filter = InstantTimeFilter.of(from, until, true, false)
        val sleep = DataTypes.SLEEP.readDataRequestBuilder.setInstantTimeFilter(filter).setPageSize(100)
        val heart = DataTypes.HEART_RATE.readDataRequestBuilder.setInstantTimeFilter(filter).setPageSize(100)
        convert(
            readPages { store.readData(sleep.setPageToken(it).build()) },
            readPages { store.readData(heart.setPageToken(it).build()) },
            from,
            until
        )
    }

    suspend fun requireSyncPermissions() {
        requireSamsungPermissions()
        if (!connectClient().permissionController.getGrantedPermissions().containsAll(writePermissions())) {
            throw Unavailable("后台同步需要 Health Connect 的睡眠和心率写入权限。")
        }
    }

    suspend fun syncChanges(from: Instant, until: Instant): Int = withContext(Dispatchers.Default) {
        require(from < until)
        requireSyncPermissions()
        val filter = InstantTimeFilter.of(from, until, true, false)
        val sleep = DataTypes.SLEEP.changedDataRequestBuilder.setChangeTimeFilter(filter).setPageSize(100)
        val heart = DataTypes.HEART_RATE.changedDataRequestBuilder.setChangeTimeFilter(filter).setPageSize(100)
        val preview = convert(
            readPages { store.readChanges(sleep.setPageToken(it).build()) }.mapNotNull { it.upsertDataPoint },
            readPages { store.readChanges(heart.setPageToken(it).build()) }.mapNotNull { it.upsertDataPoint },
            from = null,
            until = Instant.now()
        )
        val records = preview.records
        if (records.isEmpty()) 0 else write(records)
    }

    private suspend fun convert(
        sleepPoints: List<HealthDataPoint>,
        heartRatePoints: List<HealthDataPoint>,
        from: Instant?,
        until: Instant
    ): Preview {
        val sleep = mutableListOf<SleepSessionRecord>()
        val heartRate = mutableListOf<HeartRateRecord>()
        var skippedSleep = 0
        var skippedHeartRateRecords = 0
        var skippedHeartRateSamples = 0
        val devices = mutableMapOf<String, Device?>()

        suspend fun deviceFor(point: HealthDataPoint): Device? {
            val id = point.dataSource?.deviceId ?: return null
            if (id !in devices) {
                devices[id] = store.getDeviceManager().getDevice(id)?.let { source ->
                    val type = when (source.deviceType) {
                        DeviceGroup.WATCH -> Device.TYPE_WATCH
                        DeviceGroup.MOBILE -> Device.TYPE_PHONE
                        else -> Device.TYPE_UNKNOWN
                    }
                    Device(manufacturer = source.manufacturer, model = source.model, type = type)
                }
            }
            return devices[id]
        }

        for (point in sleepPoints) {
            val sessions = point.getValue(DataType.SleepType.SESSIONS).orEmpty()
            if (sessions.isEmpty()) skippedSleep++
            for (session in sessions) {
                val start = session.startTime
                val end = session.endTime
                val stages = session.stages.orEmpty().sortedBy { it.startTime }
                if (point.uid.isBlank() || end <= start || end > until || (from != null && end <= from) ||
                    stages.any { it.startTime < start || it.endTime > end || it.endTime <= it.startTime } ||
                    stages.zipWithNext().any { (first, second) -> first.endTime > second.startTime }
                ) {
                    skippedSleep++
                    continue
                }
                sleep += SleepSessionRecord(
                    startTime = start,
                    endTime = end,
                    startZoneOffset = point.zoneOffset,
                    endZoneOffset = point.zoneOffset,
                    title = "Samsung Health",
                    stages = stages.map { stage ->
                        SleepSessionRecord.Stage(stage.startTime, stage.endTime, when (stage.stage) {
                            DataType.SleepType.StageType.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
                            DataType.SleepType.StageType.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
                            DataType.SleepType.StageType.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
                            DataType.SleepType.StageType.REM -> SleepSessionRecord.STAGE_TYPE_REM
                            else -> SleepSessionRecord.STAGE_TYPE_UNKNOWN
                        })
                    },
                    metadata = metadata("sleep", "${point.uid}|$start", point, deviceFor(point))
                )
            }
        }

        for (point in heartRatePoints) {
            val series = point.getValue(DataType.HeartRateType.SERIES_DATA).orEmpty()
            val samples = series.asSequence()
                .filter { it.startTime >= point.startTime && it.heartRate in 1f..300f }
                .map { HeartRateRecord.Sample(it.startTime, it.heartRate.roundToLong()) }
                .distinct()
                .sortedBy { it.time }
                .toList()
            skippedHeartRateSamples += series.size - samples.size
            if (point.uid.isBlank() || samples.isEmpty() ||
                (from != null && samples.first().time < from) || samples.last().time >= until
            ) {
                skippedHeartRateRecords++
            } else {
                heartRate += HeartRateRecord(
                    startTime = samples.first().time,
                    endTime = samples.last().time,
                    startZoneOffset = point.zoneOffset,
                    endZoneOffset = point.zoneOffset,
                    samples = samples,
                    metadata = metadata("hr", point.uid, point, deviceFor(point))
                )
            }
        }

        return Preview(sleep.sortedByDescending { it.startTime }, heartRate.sortedByDescending { it.endTime },
            skippedSleep, skippedHeartRateRecords, skippedHeartRateSamples)
    }

    private suspend fun <T : Parcelable> readPages(read: suspend (String?) -> DataResponse<T>): List<T> {
        val records = mutableListOf<T>()
        var token: String? = null
        val seen = mutableSetOf<String>()
        do {
            val page = read(token)
            records += page.dataList
            token = page.pageToken?.takeIf { it.isNotEmpty() }
            if (token != null && !seen.add(token)) throw Unavailable("三星健康返回了重复的分页标记。")
        } while (token != null)
        return records
    }

    private fun metadata(kind: String, key: String, point: HealthDataPoint, device: Device?): Metadata {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val version = (point.updateTime ?: point.startTime).toEpochMilli().coerceAtLeast(0)
        return Metadata.unknownRecordingMethod(
            clientRecordId = "shealth_${kind}_$digest", clientRecordVersion = version, device = device
        )
    }

    suspend fun write(records: List<Record>): Int {
        require(records.isNotEmpty())
        requireSamsungPermissions()
        val client = connectClient()
        if (!client.permissionController.getGrantedPermissions().containsAll(writePermissions(records))) {
            throw Unavailable("请先授予本次所选记录的 Health Connect 写入权限。")
        }
        var acknowledged = 0
        for (batch in records.chunked(50)) {
            coroutineContext.ensureActive()
            try {
                if (client.insertRecords(batch).recordIdsList.size != batch.size) {
                    throw Unavailable("Health Connect 返回的确认数量与提交数量不一致。")
                }
                acknowledged += batch.size
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                throw WriteInterrupted(acknowledged, records.size, error)
            }
        }
        return acknowledged
    }
}

internal fun errorDescription(error: Throwable?): String = when (error) {
    is PersonalBridge.Unavailable -> error.message.orEmpty()
    is HealthDataException -> "三星健康请求失败（${error.javaClass.simpleName}，代码 ${error.errorCode ?: "未知"}）。"
    is SecurityException -> "系统拒绝访问。请检查 Health Bridge 的授权。"
    is IOException -> "本机数据服务通信失败，请重试。"
    else -> "操作失败（${error?.javaClass?.simpleName ?: "未知错误"}）。"
}
