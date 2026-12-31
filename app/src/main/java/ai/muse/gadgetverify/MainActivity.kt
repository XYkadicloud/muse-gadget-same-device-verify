package ai.muse.gadgetverify

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File

/**
 * Simple verification app: uses the upstream Muse Gadget Python SDK on this
 * phone to advertise a Gadget over BLE and complete same-device pairing with
 * the Muse app installed on the same phone.
 */
class MainActivity : Activity() {

    companion object {
        private const val TAG = "GadgetVerify"
        private const val REQ_PERMS = 1
        private val BLE_PERMISSIONS =
            if (Build.VERSION.SDK_INT >= 31) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT,
                )
            } else {
                emptyArray()
            }
    }

    private lateinit var status: TextView
    private lateinit var bleNameView: TextView
    private lateinit var tokenInput: EditText
    private lateinit var logView: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var giveBackButton: Button

    @Volatile private var transport: BleTransport? = null
    @Volatile private var pendingToken: String = ""
    @Volatile private var pairing = false
    @Volatile private var closed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BluetoothName.giveBack()

        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "Muse Gadget SDK 同机配对验证"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "用手机内置的上游 Python SDK (musegadget) 模拟 Gadget，通过 BLE 与同一部手机上的 Muse app 配对。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(6), 0, dp(10))
        })

        bleNameView = TextView(this).apply {
            text = "BLE 名称: 初始化中…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
        }
        root.addView(bleNameView)

        root.addView(TextView(this).apply {
            text = "SDK Token (可选，mgst_...；留空也能完成配对验证)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(10), 0, dp(2))
        })
        tokenInput = EditText(this).apply {
            hint = "mgst_..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        root.addView(tokenInput)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        startButton = Button(this).apply {
            text = "开始配对广播"
            setOnClickListener { if (ensurePermissions()) startPairing() }
        }
        stopButton = Button(this).apply {
            text = "停止"
            isEnabled = false
            setOnClickListener { stopPairing() }
        }
        giveBackButton = Button(this).apply {
            text = "还原蓝牙名"
            setOnClickListener { BluetoothName.giveBack() }
        }
        row.addView(startButton)
        row.addView(stopButton)
        row.addView(giveBackButton)
        root.addView(row)

        status = TextView(this).apply {
            text = "就绪。点击“开始配对广播”。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        root.addView(status)

        root.addView(TextView(this).apply {
            text = "日志:"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, dp(2))
        })
        logView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply {
            addView(logView)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
        ))

        setContentView(root)

        Thread {
            try {
                ensurePython()
                val bridge = Python.getInstance().getModule("verify.sdk_bridge")
                val name = bridge.callAttr("get_ble_name", filesDir.absolutePath).toString()
                val summary = bridge.callAttr("pairing_summary", filesDir.absolutePath).toString()
                runOnUiThread {
                    if (closed) return@runOnUiThread
                    bleNameView.text = "BLE 名称: $name"
                    appendLog("SDK 就绪；$summary")
                    status.text = summary
                }
            } catch (e: Exception) {
                Log.e(TAG, "init failed", e)
                runOnUiThread { if (!closed) status.text = "初始化失败: ${e.javaClass.simpleName}: ${e.message}" }
            }
        }.start()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun ensurePython() {
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(applicationContext))
        }
    }

    private fun ensurePermissions(): Boolean {
        val missing = BLE_PERMISSIONS.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_PERMS)
            return false
        }
        return true
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        if (granted) startPairing() else setStatus("需要蓝牙权限 (BLUETOOTH_ADVERTISE / BLUETOOTH_CONNECT)")
    }

    private fun startPairing() {
        if (pairing) return
        pairing = true
        startButton.isEnabled = false
        stopButton.isEnabled = true
        pendingToken = tokenInput.text.toString().trim()
        setStatus("正在启动 BLE 广播…")
        Thread({ runPairing() }, "pairing").start()
    }

    private fun stopPairing() {
        appendLog("用户请求停止")
        try {
            transport?.shutdown()
        } catch (_: Exception) {
        }
    }

    private fun runPairing() {
        val filesDir = filesDir.absolutePath
        try {
            ensurePython()
            val py = Python.getInstance()
            val bridge = py.getModule("verify.sdk_bridge")

            val token = pendingToken
            if (token.isNotEmpty()) {
                bridge.callAttr("save_sdk_token", filesDir, token)
                appendLog("SDK token 已保存")
            }
            val sdkToken = bridge.callAttr("get_sdk_token", filesDir)?.toJava(String::class.java) ?: ""
            appendLog(if (sdkToken.isEmpty()) "未提供 SDK token（仍可验证配对握手）" else "已加载 SDK token")

            val bleName = bridge.callAttr("get_ble_name", filesDir).toString()
            runOnUiThread { if (!closed) bleNameView.text = "BLE 名称: $bleName" }

            val adapter = (getSystemService(android.bluetooth.BluetoothManager::class.java))?.adapter
            if (adapter == null) {
                setStatus("失败: 此设备没有蓝牙适配器")
                return
            }
            if (!adapter.isEnabled) {
                setStatus("失败: 蓝牙未开启")
                return
            }
            if (adapter.bluetoothLeAdvertiser == null) {
                setStatus("失败: 此设备不支持 BLE 外设广播")
                return
            }

            val t = BleTransport()
            transport = t
            t.open(this, bleName)
            appendLog("BLE 广播已开启: $bleName (适配器名称 ${t.adapterName(this)})")
            setStatus("广播中: $bleName\n请在 Muse app → Settings → Devices → Add Device 中选择它")

            val paired = bridge.callAttr("run_pairing", t, filesDir, sdkToken, 600)
                .toJava(Boolean::class.java)
            val summary = bridge.callAttr("pairing_summary", filesDir).toString()
            appendLog("run_pairing 返回: $paired；$summary")
            if (paired) {
                setStatus("配对成功！\n$summary")
            } else if (!t.is_open()) {
                setStatus("已停止/窗口关闭。\n$summary")
            } else {
                setStatus("配对窗口已结束（未完成）。\n$summary")
            }
        } catch (e: Exception) {
            Log.e(TAG, "pairing failed", e)
            val msg = e.message ?: e.javaClass.simpleName
            appendLog("异常: ${e.javaClass.simpleName}: $msg")
            setStatus("配对失败: ${e.javaClass.simpleName}: $msg")
        } finally {
            pairing = false
            try {
                transport?.shutdown()
            } catch (_: Exception) {
            }
            transport = null
            runOnUiThread {
                if (!closed) {
                    startButton.isEnabled = true
                    stopButton.isEnabled = false
                }
            }
        }
    }

    private fun setStatus(text: String) {
        runOnUiThread { if (!closed) status.text = text }
    }

    private fun appendLog(line: String) {
        val stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis())
        runOnUiThread {
            if (!closed) {
                logView.append("[$stamp] $line\n")
            }
        }
    }

    override fun onDestroy() {
        closed = true
        try {
            transport?.shutdown()
        } catch (_: Exception) {
        }
        BluetoothName.giveBack()
        super.onDestroy()
    }
}
