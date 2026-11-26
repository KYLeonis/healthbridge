package local.healthbridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val bridge by lazy { PersonalBridge(this) }
    private val buttons = mutableListOf<Button>()
    private lateinit var writeButton: Button
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var backgroundButton: Button
    private lateinit var backgroundStatus: TextView
    private val backgroundPreferences by lazy { BackgroundSync.preferences(this) }
    private val backgroundListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        refreshBackground()
    }
    private var preview: PersonalBridge.Preview? = null
    private var permissionsPending = false
    private var requestedPermissions = emptySet<String>()
    private val dateFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss XXX")

    private val healthPermissionLauncher = registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted ->
        permissionsPending = false
        if (requestedPermissions.isEmpty()) {
            status.text = "授权流程已返回，写入前会检查当前权限。"
        } else if (granted.containsAll(requestedPermissions)) {
            status.text = "已获得本次请求的 Health Connect 写入权限。"
        } else {
            status.text = "Health Connect 写入权限未全部授予。请在系统权限页查看。"
        }
        updateButtons(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = paddedPage()
        page.addView(TextView(this).apply {
            text = "Health Bridge"
            textSize = 26f
            setAccessibilityHeading(true)
        })
        page.addView(TextView(this).apply {
            text = "三星健康的睡眠与心率 · 本机手动导入"
            textSize = 16f
        })

        page.addView(action("三星健康读取授权") {
            execute("正在检查三星健康读取权限…") {
                status.text = if (bridge.requestSamsung(this)) {
                    "睡眠和心率读取权限已授予。"
                } else {
                    "三星健康的睡眠和心率读取权限未全部授予。"
                }
            }
        })
        page.addView(action("预览最近 48 小时") {
            execute("正在读取三星健康…") {
                preview = null
                details.text = ""
                val until = Instant.now()
                val result = bridge.preview(until.minus(Duration.ofHours(48)), until)
                preview = result
                details.text = describe(result)
                status.text = if (result.records.isEmpty()) {
                    "这次读取没有可导入记录。"
                } else {
                    "预览完成。确认导入后才会写入 Health Connect。"
                }
            }
        })
        page.addView(action("Health Connect 写入授权") {
            execute("正在检查 Health Connect 写入权限…") {
                val client = bridge.connectClient()
                val records = preview?.records?.takeIf { it.isNotEmpty() }
                requestedPermissions = bridge.writePermissions(records) -
                    client.permissionController.getGrantedPermissions()
                if (requestedPermissions.isEmpty()) {
                    status.text = "所需的 Health Connect 写入权限已授予。"
                } else {
                    permissionsPending = true
                    try {
                        healthPermissionLauncher.launch(requestedPermissions)
                    } catch (error: Exception) {
                        permissionsPending = false
                        throw error
                    }
                }
            }
        })
        writeButton = action("确认导入") { preview?.let(::confirmWrite) }
        page.addView(writeButton)
        status = TextView(this).apply {
            text = "先授予三星健康读取权限，再预览。"
            textSize = 16f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(12), 0, dp(8))
        }
        page.addView(status)
        backgroundButton = action("启用后台同步") { toggleBackground() }
        page.addView(backgroundButton)
        backgroundStatus = TextView(this).apply {
            textSize = 15f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, 0, 0, dp(12))
        }
        page.addView(backgroundStatus)
        details = TextView(this).apply { textSize = 15f }
        page.addView(details)
        updateButtons(false)
        setContentView(ScrollView(this).apply { addView(page) })
    }

    override fun onStart() {
        super.onStart()
        backgroundPreferences.registerOnSharedPreferenceChangeListener(backgroundListener)
        refreshBackground()
    }

    override fun onStop() {
        backgroundPreferences.unregisterOnSharedPreferenceChangeListener(backgroundListener)
        super.onStop()
    }

    private fun refreshBackground() {
        backgroundButton.text = if (BackgroundSync.enabled(this)) "关闭后台同步" else "启用后台同步"
        backgroundStatus.text = BackgroundSync.status(this)
    }

    private fun toggleBackground() {
        if (BackgroundSync.enabled(this)) {
            execute("正在关闭后台同步…") {
                BackgroundSync.disable(this)
                status.text = "已取消后台同步计划。"
            }
            return
        }
        AlertDialog.Builder(this)
            .setTitle("启用后台同步")
            .setMessage("启用后，系统约每小时检查一次三星健康的新记录和更新，并写入本机 Health Connect。历史记录可用手动导入。")
            .setNegativeButton("取消", null)
            .setPositiveButton("启用") { _, _ ->
                execute("正在检查后台同步权限…") {
                    bridge.requireSyncPermissions()
                    BackgroundSync.enable(this)
                    status.text = "已安排后台同步。"
                }
            }
            .show()
    }

    private fun action(label: String, run: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { run() }
        buttons += this
    }

    private fun updateButtons(busy: Boolean) {
        for (button in buttons) button.isEnabled = !busy && !permissionsPending
        writeButton.isEnabled = writeButton.isEnabled && preview?.records?.isNotEmpty() == true
    }

    private fun execute(progress: String, run: suspend () -> Unit) {
        updateButtons(true)
        status.text = progress
        lifecycleScope.launch {
            try {
                run()
            } catch (error: CancellationException) {
                throw error
            } catch (error: PersonalBridge.WriteInterrupted) {
                status.text = "导入中断，Health Connect 已确认 ${error.acknowledged}/${error.total} 条。" +
                    "\n当前批次结果待核对，可以重新提交。\n${errorDescription(error.cause)}"
            } catch (error: Exception) {
                status.text = errorDescription(error)
            } finally {
                updateButtons(false)
            }
        }
    }

    private fun confirmWrite(result: PersonalBridge.Preview) {
        val smallBatch = listOfNotNull<Record>(
            result.sleep.firstOrNull(),
            result.heartRate.firstOrNull { it.samples.size <= 10 }
        )
        val records = result.records
        val dialog = AlertDialog.Builder(this)
            .setTitle("导入到 Health Connect")
            .setMessage("将提交 ${counts(records)}。相同源记录可重复提交。")
            .setNegativeButton("取消", null)
            .setPositiveButton("导入全部") { _, _ -> write(records) }
        if (smallBatch.isNotEmpty() && smallBatch.size < records.size) {
            dialog.setNeutralButton("少量测试") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("确认少量测试")
                    .setMessage(smallBatchDetails(smallBatch)).setNegativeButton("取消", null)
                    .setPositiveButton("导入") { _, _ -> write(smallBatch) }.show()
            }
        }
        dialog.show()
    }

    private fun smallBatchDetails(records: List<Record>) = buildString {
        appendLine("将提交 ${counts(records)}。")
        records.filterIsInstance<SleepSessionRecord>().firstOrNull()?.let { sleep ->
            appendLine("睡眠 ${format(sleep.startTime, sleep.startZoneOffset)} 至 ${format(sleep.endTime, sleep.endZoneOffset)}")
        }
        records.filterIsInstance<HeartRateRecord>().firstOrNull()?.let { heartRate ->
            for (sample in heartRate.samples) {
                appendLine("${format(sample.time, heartRate.startZoneOffset)}  ${sample.beatsPerMinute} bpm")
            }
        }
    }

    private fun write(records: List<Record>) = execute("正在写入 Health Connect…") {
        val acknowledged = bridge.write(records)
        status.text = "Health Connect 已确认全部 $acknowledged 条提交。可在系统中核对记录。"
    }

    private fun counts(records: List<Record>): String {
        val sleep = records.count { it is SleepSessionRecord }
        val heartRate = records.filterIsInstance<HeartRateRecord>()
        return "$sleep 段睡眠和 ${heartRate.size} 组心率（${heartRate.sumOf { it.samples.size }} 个采样点）"
    }

    private fun describe(result: PersonalBridge.Preview) = buildString {
        appendLine(counts(result.records))
        appendLine("睡眠分期 ${result.sleep.sumOf { it.stages.size }} 段")
        appendLine("跳过 ${result.skippedSleep} 项睡眠、${result.skippedHeartRateRecords} 组心率、${result.skippedHeartRateSamples} 个无效或重复采样点")
        for (sleep in result.sleep.take(3)) {
            appendLine()
            appendLine("睡眠 ${format(sleep.startTime, sleep.startZoneOffset)} 至")
            appendLine("${format(sleep.endTime, sleep.endZoneOffset)}（${sleep.stages.size} 段分期）")
            for (stage in sleep.stages.take(8)) {
                val label = when (stage.stage) {
                    SleepSessionRecord.STAGE_TYPE_AWAKE -> "清醒"
                    SleepSessionRecord.STAGE_TYPE_LIGHT -> "浅睡"
                    SleepSessionRecord.STAGE_TYPE_DEEP -> "深睡"
                    SleepSessionRecord.STAGE_TYPE_REM -> "快速眼动"
                    else -> "原始分期未定义"
                }
                appendLine("$label ${format(stage.startTime, sleep.startZoneOffset)} 至 ${format(stage.endTime, sleep.endZoneOffset)}")
            }
            if (sleep.stages.size > 8) appendLine("其余分期可在导入后于 Health Connect 查看。")
        }
        result.heartRate.firstOrNull()?.let { heartRate ->
            appendLine()
            appendLine("最近一组心率的最后几条采样")
            for (sample in heartRate.samples.takeLast(5)) {
                appendLine("${format(sample.time, heartRate.startZoneOffset)}  ${sample.beatsPerMinute} bpm")
            }
        }
    }

    private fun format(time: Instant, offset: ZoneOffset?): String = if (offset != null) {
        dateFormat.format(time.atOffset(offset))
    } else {
        dateFormat.format(time.atZone(ZoneId.systemDefault())) + "（本机时区）"
    }
}

class PermissionsRationaleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = paddedPage()
        page.addView(TextView(this).apply {
            textSize = 18f
            text = "Health Bridge 在本机读取三星健康的睡眠和带时间戳的心率样本。" +
                "\n\n预览暂存在内存中。你确认导入或主动启用后台同步后，应用会将记录保存到本机 Health Connect。" +
                "\n\n应用没有联网权限，可以在三星健康与 Health Connect 中撤销授权。"
        })
        page.addView(Button(this).apply {
            text = "返回"
            setOnClickListener { finish() }
        })
        setContentView(ScrollView(this).apply { addView(page) })
    }
}

private fun Context.dp(dp: Int): Int = (dp * resources.displayMetrics.density + 0.5f).toInt()

private fun Context.paddedPage() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    val padding = dp(20)
    setPadding(padding, padding, padding, padding)
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        view.setPadding(padding + bars.left, padding + bars.top, padding + bars.right, padding + bars.bottom)
        insets
    }
}
