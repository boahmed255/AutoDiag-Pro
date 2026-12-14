package com.autodiag.pro

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.graphics.Color
import android.view.Gravity
import android.widget.*
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.net.InetSocketAddress
import java.net.Socket

class MainActivity : Activity() {
    private val adapter by lazy { BluetoothAdapter.getDefaultAdapter() }
    private var socket: BluetoothSocket? = null
    private var wifiSocket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private lateinit var status: TextView
    private lateinit var results: TextView
    private val sppUUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createScreen()
        requestBluetoothPermissionIfNeeded()
    }

    private fun requestBluetoothPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 100)
        }
    }

    private fun createScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 25, 22, 20)
            setBackgroundColor(Color.rgb(15, 25, 38))
        }
        val title = TextView(this).apply {
            text = "AutoDiag Pro\nفحص وتشخيص السيارات"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, 15, 0, 25)
        }
        status = TextView(this).apply {
            text = "غير متصل | Disconnected"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.YELLOW)
            setPadding(0, 15, 0, 20)
        }
        results = TextView(this).apply {
            text = "مرحباً بك في AutoDiag Pro\nجاهز لفحص السيارة"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(12, 20, 12, 20)
        }
        root.addView(title)
        root.addView(status)
        addButton(root, "اتصال بجهاز OBD2 | Bluetooth / Wi-Fi") { chooseConnection() }
        addButton(root, "قراءة الأعطال | Read DTC") {
            execute("03") { response ->
                val codes = decodeCodes(response, "43")
                showResult(if (codes.isEmpty()) {
                    "لا توجد أكواد عامة مستلمة\nNo standard codes received"
                } else codes.joinToString("\n\n") { "$it\n${describeCode(it)}" })
            }
        }
        addButton(root, "مسح الأعطال | Clear DTC") {
            AlertDialog.Builder(this)
                .setTitle("مسح أكواد الأعطال")
                .setMessage("احفظ بيانات الفحص أولاً. هل تريد إرسال أمر المسح؟")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("مسح") { _, _ ->
                    execute("04") { response ->
                        showResult("استجابة أمر المسح:\n$response\n\nجارٍ التحقق بإعادة قراءة الأكواد...")
                        execute("03") { verifyResponse ->
                            val remaining = decodeCodes(verifyResponse, "43")
                            showResult(
                                if (remaining.isEmpty()) {
                                    "اكتمل طلب المسح. لم يستجب الجهاز بأكواد أعطال عامة حالياً. أطفئ وشغّل المحرك ثم أعد الفحص للتأكد."
                                } else {
                                    "تم إرسال أمر المسح، لكن ما زالت هناك أكواد ظاهرة:\n" +
                                        remaining.joinToString("\\n") { "$it - ${describeCode(it)}" } +
                                        "\\nقد تكون الأعطال نشطة أو أن وحدة التحكم لم تقبل المسح."
                                }
                            )
                        }
                    }
                }.show()
        }
        addButton(root, "البيانات الحية | Live Data") { readLiveData() }
        addButton(root, "مشاركة التقرير | Share Report") { shareReport() }
        val scroll = ScrollView(this).apply { addView(results) }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
    }

    private fun addButton(root: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(24, 110, 190))
            setOnClickListener { action() }
        }
        root.addView(button)
    }

    private fun chooseConnection() {
        AlertDialog.Builder(this).setTitle("طريقة الاتصال")
            .setItems(arrayOf("Bluetooth Classic", "Wi-Fi OBD2")) { _, choice ->
                if (choice == 0) showDevices() else showWifiDialog()
            }.show()
    }

    private fun showWifiDialog() {
        val host = EditText(this).apply { setSingleLine(true); setText("192.168.0.10"); hint = "IP address" }
        val port = EditText(this).apply { setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText("35000"); hint = "Port" }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 8, 40, 0)
            addView(host); addView(port)
        }
        AlertDialog.Builder(this).setTitle("اتصال Wi-Fi")
            .setMessage("اتصل أولاً بشبكة محول OBD2 من إعدادات الهاتف. أدخل عنوان IP والمنفذ الموجودين في دليل المحول. القيم الافتراضية قد تختلف.")
            .setView(panel).setNegativeButton("إلغاء", null)
            .setPositiveButton("اتصال") { _, _ ->
                val address = host.text.toString().trim()
                val portNumber = port.text.toString().toIntOrNull()
                if (address.isBlank() || portNumber == null || portNumber !in 1..65535) {
                    showResult("عنوان IP أو المنفذ غير صحيح")
                } else connectWifi(address, portNumber)
            }.show()
    }

    private fun connectWifi(host: String, port: Int) {
        status.text = "جار الاتصال عبر Wi-Fi..."
        Thread {
            try {
                closeConnections()
                val s = Socket()
                s.connect(InetSocketAddress(host, port), 7000)
                s.soTimeout = 5000
                wifiSocket = s
                input = s.getInputStream()
                output = s.getOutputStream()
                listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0").forEach {
                    sendCommand(it); Thread.sleep(150)
                }
                runOnUiThread {
                    status.text = "متصل عبر Wi-Fi"
                    showResult("تم الاتصال بمحول OBD2 عبر Wi-Fi: \$host:\$port")
                }
            } catch (e: Exception) {
                closeConnections()
                runOnUiThread {
                    status.text = "فشل الاتصال"
                    showResult("تعذر اتصال Wi-Fi. تأكد من شبكة المحول وIP والمنفذ.\n${e.message ?: ""}")
                }
            }
        }.start()
    }

    private fun closeConnections() {
        try { socket?.close() } catch (_: Exception) {}
        try { wifiSocket?.close() } catch (_: Exception) {}
        socket = null
        wifiSocket = null
        input = null
        output = null
    }

    private fun isConnected(): Boolean =
        socket?.isConnected == true || wifiSocket?.isConnected == true

    private fun showDevices() {
        val bt = adapter
        if (bt == null) {
            showResult("هذا الهاتف لا يدعم Bluetooth")
            return
        }
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestBluetoothPermissionIfNeeded()
            showResult("امنح التطبيق صلاحية Bluetooth ثم أعد المحاولة")
            return
        }
        try {
            if (!bt.isEnabled) {
                showResult("يرجى تشغيل Bluetooth")
                return
            }
            val devices = bt.bondedDevices.toList()
            if (devices.isEmpty()) {
                showResult("لا توجد أجهزة مقترنة. اربط جهاز OBD2 من إعدادات الهاتف أولاً.")
                return
            }
            val names = devices.map { "${it.name ?: "OBD Device"} - ${it.address}" }.toTypedArray()
            AlertDialog.Builder(this).setTitle("اختر جهاز الفحص")
                .setItems(names) { _, index -> connect(devices[index]) }.show()
        } catch (_: SecurityException) {
            showResult("يرجى السماح بصلاحية Bluetooth")
        }
    }

    private fun connect(device: BluetoothDevice) {
        status.text = "جار الاتصال..."
        Thread {
            try {
                socket?.close()
                val newSocket = device.createRfcommSocketToServiceRecord(sppUUID)
                newSocket.connect()
                socket = newSocket
                input = newSocket.inputStream
                output = newSocket.outputStream
                listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0").forEach {
                    sendCommand(it)
                    Thread.sleep(150)
                }
                runOnUiThread {
                    status.text = "متصل | Connected"
                    showResult("تم الاتصال بجهاز OBD2 بنجاح")
                }
            } catch (e: Exception) {
                try { socket?.close() } catch (_: Exception) {}
                runOnUiThread {
                    status.text = "فشل الاتصال"
                    showResult(e.message ?: "Connection error")
                }
            }
        }.start()
    }

    @Synchronized
    private fun sendCommand(command: String): String {
        val out = output ?: throw Exception("Not connected")
        val stream = input ?: throw Exception("Not connected")
        out.write((command + "\r").toByteArray())
        out.flush()
        val response = StringBuilder()
        val buffer = ByteArray(256)
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            val available = stream.available()
            if (available > 0) {
                val count = stream.read(buffer, 0, minOf(buffer.size, available))
                if (count > 0) response.append(String(buffer, 0, count))
                if (response.contains(">")) break
            } else {
                Thread.sleep(50)
            }
        }
        val text = response.toString().replace(">", "").trim()
        if (text.isEmpty()) throw java.io.IOException("No response from OBD adapter")
        return text
    }

    private fun execute(command: String, callback: (String) -> Unit) {
        if (!isConnected()) {
            showResult("يرجى الاتصال بجهاز OBD2 أولاً")
            return
        }
        status.text = "جار التنفيذ..."
        Thread {
            try {
                val response = sendCommand(command)
                runOnUiThread {
                    status.text = "متصل | Connected"
                    callback(response)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "خطأ في الاتصال"
                    showResult(e.message ?: "Communication error")
                }
            }
        }.start()
    }

    private fun decodeCodes(response: String, marker: String): List<String> {
        val clean = response.uppercase().replace(Regex("[^0-9A-F]"), "")
        val start = clean.indexOf(marker)
        if (start < 0) return emptyList()
        val payload = clean.substring(start + marker.length)
        if (payload.length < 2) return emptyList()
        // Mode 03 begins with a one-byte DTC count; skip it before decoding code pairs.
        val data = payload.substring(2)
        val codes = mutableListOf<String>()
        var i = 0
        while (i + 4 <= data.length) {
            val a = data.substring(i, i + 2).toIntOrNull(16) ?: break
            val b = data.substring(i + 2, i + 4).toIntOrNull(16) ?: break
            i += 4
            if (a == 0 && b == 0) continue
            val prefix = listOf("P", "C", "B", "U")[(a shr 6) and 3]
            val digit = (a shr 4) and 3
            codes.add(String.format("%s%d%02X%02X", prefix, digit, a and 15, b))
        }
        return codes.distinct()
    }

    private fun describeCode(code: String): String = when (code) {
        "P0100" -> "عطل دائرة حساس الهواء MAF"
        "P0101" -> "خلل أداء حساس الهواء"
        "P0115" -> "عطل حساس حرارة المحرك"
        "P0128" -> "حرارة المحرك أو الثرموستات"
        "P0171" -> "خليط الوقود فقير"
        "P0174" -> "خليط الوقود فقير Bank 2"
        "P0300" -> "اختلال احتراق عشوائي"
        "P0301" -> "اختلال احتراق الأسطوانة الأولى"
        "P0420" -> "انخفاض كفاءة المحول الحفاز"
        "P0442" -> "تسريب صغير في نظام EVAP"
        "P0455" -> "تسريب كبير في نظام EVAP"
        "P0500" -> "عطل حساس سرعة السيارة"
        "P0700" -> "وجود عطل في نظام القير"
        else -> "الوصف غير متوفر في القاموس الأولي"
    }

    private fun readLiveData() {
        if (!isConnected()) {
            showResult("يرجى الاتصال بجهاز OBD2 أولاً")
            return
        }
        Thread {
            try {
                val rpm = sendCommand("010C")
                val speed = sendCommand("010D")
                val coolant = sendCommand("0105")
                val report = """
                    بيانات المحرك الحية

                    RPM: ${decodePid(rpm, "410C")}
                    السرعة: ${decodePid(speed, "410D")}
                    حرارة المحرك: ${decodePid(coolant, "4105")}
                """.trimIndent()
                runOnUiThread {
                    status.text = "متصل | Connected"
                    showResult(report)
                }
            } catch (e: Exception) {
                runOnUiThread { showResult(e.message ?: "Read error") }
            }
        }.start()
    }

    private fun decodePid(response: String, marker: String): String {
        val clean = response.uppercase().replace(Regex("[^0-9A-F]"), "")
        val index = clean.indexOf(marker)
        if (index < 0) return "لا توجد بيانات"
        val start = index + marker.length
        return when (marker) {
            "410C" -> {
                if (start + 4 > clean.length) return "بيانات غير مكتملة"
                val a = clean.substring(start, start + 2).toInt(16)
                val b = clean.substring(start + 2, start + 4).toInt(16)
                "${(a * 256 + b) / 4} RPM"
            }
            "410D", "4105" -> {
                if (start + 2 > clean.length) return "بيانات غير مكتملة"
                val a = clean.substring(start, start + 2).toInt(16)
                if (marker == "410D") "$a km/h" else "${a - 40} °C"
            }
            else -> "غير مدعوم"
        }
    }

    private fun shareReport() {
        val report = results.text?.toString()?.trim().orEmpty()
        if (report.isEmpty()) {
            showResult("لا توجد نتائج لمشاركتها")
            return
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "AutoDiag Pro - Diagnostic Report")
            putExtra(Intent.EXTRA_TEXT, "AutoDiag Pro\nDiagnostic report\n\n$report\n\nملاحظة: تقرير أولي، ويجب تأكيد النتائج بأداة فحص معتمدة.")
        }
        startActivity(Intent.createChooser(shareIntent, "مشاركة تقرير الفحص"))
    }

    private fun showResult(message: String) { results.text = message }

    override fun onDestroy() {
        closeConnections()
        super.onDestroy()
    }
}