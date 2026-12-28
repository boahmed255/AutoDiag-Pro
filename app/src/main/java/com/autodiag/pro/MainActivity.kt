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
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.media.ToneGenerator
import android.graphics.pdf.PdfDocument
import android.provider.MediaStore
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import java.io.FileOutputStream
import android.view.View
import android.view.Gravity
import android.widget.*
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.net.InetSocketAddress
import java.net.Socket

class MainActivity : Activity() {
    private var isArabicUi = true
    private var isLightTheme = true
    private var isColorTheme = true
    private val adapter by lazy { BluetoothAdapter.getDefaultAdapter() }
    private val dtcDatabase by lazy { DtcDatabase(this) }
    private var socket: BluetoothSocket? = null
    @Volatile private var ecuResponding = false
    private var wifiSocket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private lateinit var status: TextView
    private lateinit var results: TextView
    private lateinit var rpmGauge: DashboardGauge
    private lateinit var speedGauge: DashboardGauge
    private lateinit var sensorPanel: LinearLayout
    private lateinit var sensorRows: MutableList<CompactMetricGauge>
    private lateinit var alertSummary: TextView
    private val liveAlerts = mutableListOf<String>()
    private var toneGenerator: ToneGenerator? = null
    private var lastAlertToneAt = 0L
    private var lastAlertToneKey = ""
    // One audible notification per app session; live polling never repeats the beep.
    private var alertTonePlayedThisSession = false
    private var drivingSpeed: TextView? = null
    private var drivingRpm: TextView? = null
    private var drivingTemp: TextView? = null
    private var drivingAlert: TextView? = null
    private var lastUpdatedLabel: TextView? = null
    private var summaryTemp: TextView? = null
    private var summaryThrottle: TextView? = null
    private var summaryVoltage: TextView? = null
    private var summaryEngineOilTemp: TextView? = null
    private var drivingEngineOilTemp: TextView? = null
    private var drivingVoltage: CompactMetricGauge? = null
    private var drivingRpmGauge: CompactMetricGauge? = null
    private var drivingTempGauge: CompactMetricGauge? = null
    private var drivingOilGauge: CompactMetricGauge? = null
    private var homeThrottleGauge: CompactMetricGauge? = null
    private var homeTempGauge: CompactMetricGauge? = null
    private var homeOilGauge: CompactMetricGauge? = null
    private var homeVoltageGauge: CompactMetricGauge? = null
    private val readInProgress = AtomicBoolean(false)
    @Volatile private var diagnosticScanQueued = false
    private var tripFuelLiters = 0.0
    private var tripDistanceKm = 0.0
    private var lastFuelSampleMs = 0L
    private var latestFuelRateLph: Double? = null
    private var latestFuelInstantL100: Double? = null
    private var latestFuelAverageL100: Double? = null
    private var latestDiagnosticSnapshot = "لم يتم إجراء فحص بعد."
    private var vehicleVin: String? = null
    private var vehicleOdometerKm: Long? = null
    private val refreshHandler = Handler(Looper.getMainLooper())
    @Volatile private var autoRefreshEnabled = false
    @Volatile private var bluetoothConnectInProgress = false
    private var autoConnectAttemptedThisResume = false
    private val autoRefreshTask = object : Runnable {
        override fun run() {
            if (!autoRefreshEnabled) return
            if (isConnected()) {
                readLiveData()
            } else {
                lastUpdatedLabel?.text = "التحديث التلقائي: بانتظار اتصال OBD2"
                refreshHandler.postDelayed(this, 3000L)
            }
        }
    }
    private val sppUUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = getSharedPreferences("autodiag_settings", MODE_PRIVATE)
        isArabicUi = settings.getString("language", "ar") != "en"
        isLightTheme = settings.getBoolean("light_theme", false)
        isColorTheme = settings.getBoolean("color_dashboard", true)
        createScreen()
        requestBluetoothPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        autoConnectAttemptedThisResume = false
        refreshHandler.postDelayed({ tryAutoConnectSavedDevice() }, 500L)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            autoConnectAttemptedThisResume = false
            refreshHandler.postDelayed({ tryAutoConnectSavedDevice() }, 400L)
        }
    }

    private fun tryAutoConnectSavedDevice() {
        if (autoConnectAttemptedThisResume || isConnected() || bluetoothConnectInProgress) return
        autoConnectAttemptedThisResume = true
        val prefs = getSharedPreferences("autodiag_settings", MODE_PRIVATE)
        if (!prefs.getBoolean("auto_reconnect", true)) return
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val address = prefs.getString("last_obd_bluetooth_address", null) ?: return
        val bt = adapter ?: return
        try {
            if (!bt.isEnabled) {
                if (::status.isInitialized) status.text = if (isArabicUi) "فعّل Bluetooth للاتصال التلقائي" else "Enable Bluetooth for auto-connect"
                return
            }
            val device = bt.bondedDevices.firstOrNull { it.address == address } ?: return
            if (::status.isInitialized) status.text = if (isArabicUi) "جارٍ إعادة الاتصال بمحول OBD2 المحفوظ..." else "Reconnecting to saved OBD2 adapter..."
            connect(device)
        } catch (_: SecurityException) {
            if (::status.isInitialized) status.text = if (isArabicUi) "يلزم السماح بصلاحية Bluetooth" else "Bluetooth permission is required"
        }
    }

    private fun requestBluetoothPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 100)
        }
    }

    private fun createScreen() {
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Calm premium blue-grey workspace with dark instrument faces for strong readability.
        val navy = if (isLightTheme) Color.rgb(226, 234, 241) else Color.rgb(10, 17, 26)
        val card = if (isLightTheme) Color.rgb(250, 252, 254) else Color.rgb(23, 32, 43)
        val primaryText = Color.rgb(27, 48, 62)
        val secondaryText = Color.rgb(79, 103, 119)
        val cyan = Color.rgb(20, 126, 143)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(navy) }
        val scroll = ScrollView(this).apply { clipToPadding = true; isFillViewport = false; setPadding(0, 0, 0, dp(36)) }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(20)) }
        val brandHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(5))
        }
        val brandText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            addView(TextView(this@MainActivity).apply {
                text = "AUTODIAG PRO"; textSize = 20f
                typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
                setTextColor(if (isLightTheme) Color.rgb(24, 34, 48) else Color.rgb(242, 245, 249)); letterSpacing = 0.06f
            })
            addView(TextView(this@MainActivity).apply {
                text = if (isArabicUi) "تشخيص المركبات الذكي  ·  v1.4.0" else "SMART VEHICLE DIAGNOSTICS  ·  v1.4.0"
                textSize = 9f; letterSpacing = 0.08f
                setTextColor(if (isLightTheme) Color.rgb(76, 91, 108) else Color.rgb(151, 163, 178))
            })
        }
        brandHeader.addView(brandText, LinearLayout.LayoutParams(0, -2, 1f))
        brandHeader.addView(TextView(this).apply {
            text = "OBD-II"; textSize = 10f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(235, 126, 35))
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = rounded(Color.rgb(49, 37, 27), dp(20), Color.rgb(130, 79, 40), dp(1))
        })
        page.addView(brandHeader)
        page.addView(TextView(this).apply {
            text = if (isArabicUi) "مركز ذكي لمراقبة المركبة وتشخيص الأعطال" else "SMART VEHICLE DIAGNOSTICS CENTER"
            textSize = 13f; gravity = Gravity.START
            setTextColor(secondaryText); setPadding(0, dp(3), 0, dp(14))
        })
        // Compact one-line identity strip; reclaimed space is reserved for live vehicle data.
        page.addView(TextView(this).apply {
            text = if (isArabicUi) "مركز المركبة الذكي · بيانات OBD2 · تنبيهات" else "SMART VEHICLE CENTER  ·  OBD2 LIVE  ·  SMART ALERTS"
            textSize = 10f; gravity = Gravity.CENTER
            letterSpacing = 0.04f
            setTextColor(Color.rgb(235, 126, 35))
            setPadding(0, 0, 0, dp(8))
            maxLines = 1
        })
        val connectionCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(if (isLightTheme) Color.WHITE else Color.rgb(25, 31, 40), dp(18), if (isLightTheme) Color.rgb(205, 215, 226) else Color.rgb(86, 96, 108), dp(1))
        }
        connectionCard.addView(TextView(this).apply {
            text = if (isArabicUi) "اتصال المركبة" else "VEHICLE CONNECTION"; textSize = 10f; letterSpacing = 0.12f
            gravity = Gravity.CENTER; setTextColor(Color.rgb(147, 160, 176))
            setPadding(0, 0, 0, dp(7))
        })
        status = TextView(this).apply {
            text = if (isArabicUi) "● غير متصل" else "● DISCONNECTED"; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(190, 72, 67)); setPadding(0, 0, 0, dp(10))
        }
        connectionCard.addView(status)
        connectionCard.addView(Button(this).apply {
            text = if (isArabicUi) "اتصال بجهاز OBD2" else "CONNECT OBD2 DEVICE"; textSize = 14f; isAllCaps = false
            setTextColor(Color.WHITE); background = rounded(Color.rgb(197, 101, 29), dp(12))
            setOnClickListener { chooseConnection() }
        }, LinearLayout.LayoutParams(-1, dp(52)))
        page.addView(connectionCard)
        // Home feature grid inspired by the supplied reference: clear icon tiles, three columns.
        val featureGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(8))
        }
        fun featureTile(symbol: String, label: String, action: () -> Unit): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(5), dp(7), dp(5), dp(6))
                background = rounded(if (isLightTheme) Color.WHITE else Color.rgb(25, 33, 43), dp(16), if (isLightTheme) Color.rgb(205, 215, 226) else Color.rgb(66, 82, 99), dp(1))
                addView(TextView(this@MainActivity).apply {
                    text = symbol; textSize = 29f; gravity = Gravity.CENTER
                    setTextColor(Color.rgb(66, 190, 218))
                    includeFontPadding = false
                }, LinearLayout.LayoutParams(-1, dp(34)))
                addView(TextView(this@MainActivity).apply {
                    text = label; textSize = 14f; gravity = Gravity.CENTER
                    setTextColor(if (isLightTheme) Color.rgb(24, 34, 48) else Color.rgb(225, 231, 238))
                    maxLines = 2
                }, LinearLayout.LayoutParams(-1, dp(32)))
                contentDescription = label
                setOnClickListener { action() }
            }
        fun addFeatureRow(items: List<Triple<String, String, () -> Unit>>) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            items.forEachIndexed { index, item ->
                row.addView(featureTile(item.first, item.second, item.third),
                    LinearLayout.LayoutParams(0, dp(78), 1f).apply {
                        if (index > 0) marginStart = dp(7)
                    })
            }
            featureGrid.addView(row)
        }
        addFeatureRow(listOf(
            Triple("◉", if (isArabicUi) "لوحة القيادة الجديدة" else "Smart Cockpit", { startActivity(Intent(this, CockpitActivity::class.java)) }),
            Triple("⌕", if (isArabicUi) "فحص المركبة" else "Vehicle scan", { scanAllDiagnostics() }),
            Triple("▥", if (isArabicUi) "البيانات الحية" else "Live data", { readLiveData() })
        ))
        val featureSpacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) }
        featureGrid.addView(featureSpacer)
        addFeatureRow(listOf(
            Triple("▤", if (isArabicUi) "التقارير" else "Reports", { exportPdfReport() }),
            Triple("⌖", if (isArabicUi) "بيانات المركبة" else "Vehicle profile", { promptForVin() }),
            Triple("↻", if (isArabicUi) "إعادة ضبط الرحلة" else "Reset trip", { resetTripData() })
        ))
        page.addView(featureGrid)
        val overviewTitle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(13), 0, dp(9))
        }
        overviewTitle.addView(TextView(this).apply {
            text = if (isArabicUi) "لوحة القيادة الحية" else "LIVE COCKPIT"; textSize = 12f; letterSpacing = 0.13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(235, 126, 35))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        overviewTitle.addView(TextView(this).apply {
            text = if (isArabicUi) "لوحة القيادة" else "DASHBOARD"; textSize = 13f
            setTextColor(secondaryText)
        })
        page.addView(overviewTitle)
        // All live instruments are consolidated on the dedicated Live Data page.
        // Keep the existing diagnostic gauge models initialized for live OBD updates.
        rpmGauge = DashboardGauge(this, "RPM ×1000", 8000f, Color.rgb(235, 126, 35))
        speedGauge = DashboardGauge(this, "km/h", 240f, Color.rgb(65, 190, 225))
        // Compact four-dial cockpit requested for the MAIN dashboard (not only Simple Drive).
        val homeGaugePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = rounded(if (isLightTheme) Color.rgb(255, 255, 255) else Color.rgb(22, 28, 36), dp(18), if (isLightTheme) Color.rgb(205, 215, 226) else Color.rgb(82, 94, 108), dp(1))
        }
        homeThrottleGauge = CompactMetricGauge(this, if (isArabicUi) "الدواسة" else "THROTTLE", "-- %", Color.rgb(65, 190, 225))
        homeTempGauge = CompactMetricGauge(this, if (isArabicUi) "حرارة المحرك" else "COOLANT", "-- °C", Color.rgb(65, 210, 165))
        homeOilGauge = CompactMetricGauge(this, if (isArabicUi) "حرارة الزيت" else "OIL TEMP", "-- °C", Color.rgb(245, 190, 85))
        homeVoltageGauge = CompactMetricGauge(this, if (isArabicUi) "البطارية" else "BATTERY", "-- V", Color.rgb(160, 145, 235))
        // Four compact circular instruments in a balanced two-column cockpit.
        val homeGaugeRows = listOf(
            listOf(homeThrottleGauge!!, homeTempGauge!!),
            listOf(homeOilGauge!!, homeVoltageGauge!!)
        )
        homeGaugeRows.forEach { gauges ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            gauges.forEachIndexed { index, gauge ->
                row.addView(gauge, LinearLayout.LayoutParams(0, dp(100), 1f).apply {
                    if (index == 0) marginEnd = dp(4) else marginStart = dp(4)
                })
            }
            homeGaugePanel.addView(row, LinearLayout.LayoutParams(-1, dp(100)).apply { bottomMargin = dp(3) })
        }
        page.addView(homeGaugePanel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        // The four summary gauges are represented in the complete live-data matrix below.
        lastUpdatedLabel = TextView(this).apply {
            text = "التحديث التلقائي: ينتظر الاتصال بجهاز OBD2"
            textSize = 12f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(172, 182, 193)); setPadding(0, dp(10), 0, dp(4))
        }
        page.addView(lastUpdatedLabel)
        val quickStats = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, dp(3))
        }
        summaryTemp = TextView(this).apply { text = "-- °C"; textSize = 27f; gravity = Gravity.CENTER; setTextColor(primaryText) }
        summaryThrottle = TextView(this).apply { text = "-- %"; textSize = 27f; gravity = Gravity.CENTER; setTextColor(primaryText) }
        summaryVoltage = TextView(this).apply { text = "-- V"; textSize = 27f; gravity = Gravity.CENTER; setTextColor(primaryText) }
        summaryEngineOilTemp = TextView(this).apply { text = "-- °C"; textSize = 27f; gravity = Gravity.CENTER; setTextColor(primaryText) }
        val metricRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        metricRow1.gravity = Gravity.CENTER
        metricRow1.addView(quickMetric("حرارة المحرك", summaryTemp!!), LinearLayout.LayoutParams(0, dp(108), 1f))
        metricRow1.addView(quickMetric("دواسة الوقود", summaryThrottle!!), LinearLayout.LayoutParams(0, dp(108), 1f))
        val metricRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        metricRow2.gravity = Gravity.CENTER
        metricRow2.addView(quickMetric("جهد البطارية / الشحن", summaryVoltage!!), LinearLayout.LayoutParams(0, dp(108), 1f))
        metricRow2.addView(quickMetric("حرارة زيت المحرك", summaryEngineOilTemp!!), LinearLayout.LayoutParams(0, dp(108), 1f))
        quickStats.addView(metricRow1)
        quickStats.addView(metricRow2, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        // The four circular dials above replace the old oversized rectangular quick-stat tiles.
        val vehicleInfoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(if (isLightTheme) Color.WHITE else Color.rgb(23, 30, 39), dp(16), if (isLightTheme) Color.rgb(205, 215, 226) else Color.rgb(72, 84, 98), dp(1))
        }
        vehicleInfoCard.addView(TextView(this).apply {
            text = if (isArabicUi) "ملف المركبة" else "VEHICLE PROFILE"; textSize = 10f; letterSpacing = 0.13f
            setTextColor(Color.rgb(235, 126, 35))
        })
        vehicleInfoCard.addView(TextView(this).apply {
            text = if (isArabicUi) "رقم الهيكل VIN: " + (vehicleVin ?: "لم تتم إضافته بعد") else "VIN: " + (vehicleVin ?: "Not added yet")
            textSize = 13f; setTextColor(if (isLightTheme) Color.rgb(24, 34, 48) else Color.rgb(224, 230, 237))
            setPadding(0, dp(7), 0, dp(3))
        })
        vehicleInfoCard.addView(TextView(this).apply {
            text = if (isArabicUi) "عداد المسافة: " + (vehicleOdometerKm?.let { "$it كم" } ?: "غير متاح من وحدة التحكم") else "Odometer: " + (vehicleOdometerKm?.let { "$it km" } ?: "Not available from ECU")
            textSize = 12f; setTextColor(if (isLightTheme) Color.rgb(76, 91, 108) else Color.rgb(153, 166, 181))
        })
        page.addView(vehicleInfoCard)
        addButton(page, if (isArabicUi) "وضع القيادة المبسط" else "SIMPLE DRIVE VIEW", Color.rgb(35, 93, 112)) { createDrivingScreen() }
        page.addView(sectionTitle(if (isArabicUi) "حالة المركبة" else "VEHICLE HEALTH"))
        alertSummary = TextView(this).apply {
            text = "● بانتظار بيانات الحساسات | WAITING FOR DATA"; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(if (isLightTheme) Color.rgb(40, 56, 72) else Color.LTGRAY); setPadding(dp(14), dp(16), dp(14), dp(16))
            background = rounded(if (isLightTheme) Color.rgb(232, 239, 246) else Color.rgb(24, 43, 62), dp(14))
        }
        page.addView(alertSummary)
        sensorPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        sensorRows = mutableListOf(
            sensorLine("حرارة المحرك", "ENGINE COOLANT", "-- °C"),
            sensorLine("وضع دواسة الوقود", "THROTTLE", "-- %"),
            sensorLine("حرارة هواء السحب", "INTAKE AIR TEMP", "-- °C"),
            sensorLine("تدفق الهواء", "MASS AIR FLOW", "-- g/s"),
            sensorLine("ضغط مجمع السحب", "INTAKE MAP", "-- kPa"),
            sensorLine("فحص جهد البطارية", "BATTERY / MODULE VOLTAGE", "-- V"),
            sensorLine("تصحيح الوقود القصير", "SHORT FUEL TRIM", "-- %"),
            sensorLine("تصحيح الوقود الطويل", "LONG FUEL TRIM", "-- %"),
            sensorLine("حساس الأكسجين", "O2 SENSOR", "-- V"),
            sensorLine("حرارة زيت المحرك", "ENGINE OIL TEMPERATURE · PID 5C", "-- °C"),
             sensorLine("جهد الشحن (الدينمو)", "ALTERNATOR / CHARGING VOLTAGE", "يتطلب تشغيل المحرك"),
            sensorLine("استهلاك الوقود اللحظي", "ESTIMATED INSTANT FUEL · L/100 KM", "--"),
            sensorLine("متوسط استهلاك الرحلة", "TRIP FUEL AVERAGE · L/100 KM", "--"),
            sensorLine("نسبة الوقود في الخزان", "FUEL TANK LEVEL · PID 2F", "-- %"),
            sensorLine("ضغط الوقود", "FUEL PRESSURE · PID 0A", "-- kPa"),
            sensorLine("سرعة المركبة", "VEHICLE SPEED", "-- km/h"),
            sensorLine("دوران المحرك", "ENGINE RPM", "-- rpm")
        )
        // Compact three-column live instrument matrix: smaller circular dials,
        // reducing vertical scrolling while keeping every sensor in the same PID mapping.
        val displayOrder = listOf(16, 0, 15, 5, 9, 10, 1, 2, 3, 4, 6, 7, 8, 11, 12, 13, 14)
        var sensorIndex = 0
        while (sensorIndex < displayOrder.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            repeat(3) { column ->
                if (sensorIndex < displayOrder.size) {
                    row.addView(sensorRows[displayOrder[sensorIndex]], LinearLayout.LayoutParams(0, dp(104), 1f).apply {
                        if (column > 0) marginStart = dp(2)
                        if (column < 2) marginEnd = dp(2)
                    })
                    sensorIndex++
                } else {
                    row.addView(View(this), LinearLayout.LayoutParams(0, dp(104), 1f))
                }
            }
            sensorPanel.addView(row, LinearLayout.LayoutParams(-1, dp(108)))
        }
        page.addView(sensorPanel)
        // Marker separates the live-data dashboard from diagnostic actions.
        val diagnosticsContentMarker = View(this).apply { visibility = View.GONE }
        page.addView(diagnosticsContentMarker)
        page.addView(sectionTitle(if (isArabicUi) "أدوات التشخيص" else "DIAGNOSTICS"))
        addButton(page, if (isArabicUi) "▶ بدء الفحص الشامل OBD-II" else "▶ START FULL OBD-II SCAN", Color.rgb(17, 145, 125)) { scanAllDiagnostics() }
        addButton(page, if (isArabicUi) "تحديث البيانات الحية" else "REFRESH LIVE DATA", cyan) { readLiveData() }
        addButton(page, if (isArabicUi) "إدخال أو تعديل رقم الهيكل VIN" else "ENTER OR EDIT VIN", Color.rgb(62, 104, 135)) { promptForVin() }
        addButton(page, if (isArabicUi) "تصفير بيانات الرحلة والاستهلاك" else "RESET TRIP DATA", Color.rgb(93, 105, 119)) { resetTripData() }
        addButton(page, if (isArabicUi) "قراءة أكواد الأعطال" else "READ DTC", Color.rgb(28, 117, 190)) {
            execute("03") { response ->
                val codes = decodeCodes(response, "43")
                showResult(if (codes.isEmpty()) "لم يتم استلام أكواد أعطال عامة. تحقق من دعم السيارة." else codes.joinToString("\n\n") { "$it\n${describeCode(it)}" })
            }
        }
        addButton(page, if (isArabicUi) "مسح أكواد الأعطال" else "CLEAR DTC", Color.rgb(156, 65, 55)) {
            AlertDialog.Builder(this).setTitle(if (isArabicUi) "مسح أكواد الأعطال" else "Clear trouble codes")
                .setMessage(if (isArabicUi) "احفظ تقرير الفحص أولاً. مسح الأكواد لا يصلح سبب العطل. هل تريد المتابعة؟" else "Save the diagnostic report first. Clearing codes does not fix the underlying fault. Continue?")
                .setNegativeButton(if (isArabicUi) "إلغاء" else "Cancel", null)
                .setPositiveButton(if (isArabicUi) "مسح" else "Clear") { _, _ -> execute("04") { response -> showResult((if (isArabicUi) "استجابة أمر المسح: " else "Clear command response: ") + response) } }.show()
        }
        val reportPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(30))
        }
        reportPage.addView(TextView(this).apply {
            text = if (isArabicUi) "مركز التقارير" else "REPORT CENTER"; textSize = 23f; gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(primaryText); setPadding(0, 0, 0, dp(8))
        })
        reportPage.addView(TextView(this).apply {
            text = if (isArabicUi) "تقارير الفحص · تصدير PDF · مشاركة النتائج" else "DIAGNOSTIC REPORTS · PDF EXPORT · SHARE RESULTS"
            textSize = 14f; gravity = Gravity.CENTER
            setTextColor(secondaryText); setPadding(0, 0, 0, dp(18))
        })
        addButton(reportPage, if (isArabicUi) "إنشاء تقرير PDF" else "Create PDF report", Color.rgb(31, 105, 145)) { exportPdfReport() }
        addButton(reportPage, if (isArabicUi) "تصدير البيانات CSV" else "Export CSV data", Color.rgb(34, 116, 88)) { exportCsvReport() }
        addButton(reportPage, if (isArabicUi) "مشاركة تقرير الفحص" else "Share diagnostic report", Color.rgb(44, 75, 105)) { shareReport() }
        reportPage.addView(sectionTitle(if (isArabicUi) "سجل التشخيص" else "DIAGNOSTIC LOG"))
        results = TextView(this).apply {
            text = if (isArabicUi) "التطبيق جاهز. اتصل بمحول OBD2 لبدء التشخيص." else "Ready. Connect an OBD2 adapter to start diagnostics."; textSize = 14f
            setTextColor(if (isLightTheme) Color.rgb(30, 45, 61) else Color.rgb(220, 231, 242)); setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(if (isLightTheme) Color.rgb(242, 246, 250) else Color.rgb(13, 25, 41), dp(14), if (isLightTheme) Color.rgb(195, 207, 220) else Color.rgb(34, 54, 75), dp(1))
        }
        reportPage.addView(results)

        // Split the complete interface into two spacious sections.
        val diagnosticsPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(30))
        }
        diagnosticsPage.addView(TextView(this).apply {
            text = if (isArabicUi) "مركز التشخيص" else "DIAGNOSTICS CENTER"; textSize = 23f; gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(primaryText); setPadding(0, 0, 0, dp(8))
        })
        diagnosticsPage.addView(TextView(this).apply {
            text = if (isArabicUi) "الفحوصات المتقدمة · أكواد الأعطال · التقارير" else "ADVANCED TESTS · TROUBLE CODES · REPORTS"
            textSize = 15f; gravity = Gravity.CENTER
            setTextColor(secondaryText); setPadding(0, 0, 0, dp(18))
        })
        // Build a dedicated full-screen live-data page. All real sensor gauges
        // are moved together into one aligned matrix instead of being scattered
        // through the long home screen.
        val liveDataPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // Extra bottom clearance keeps the last row above the fixed bottom navigation.
            setPadding(dp(8), dp(12), dp(8), dp(104))
            setBackgroundColor(if (isLightTheme) Color.rgb(226, 234, 241) else Color.rgb(10, 17, 26))
        }
        liveDataPage.addView(TextView(this).apply {
            text = if (isArabicUi) "القراءات المباشرة" else "LIVE VEHICLE DATA"
            textSize = 20f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(if (isLightTheme) Color.rgb(25, 42, 58) else Color.rgb(245, 248, 250))
            setPadding(0, dp(2), 0, dp(3))
        })
        liveDataPage.addView(TextView(this).apply {
            text = if (isArabicUi) "عدادات دائرية واضحة · قراءات ECU الفعلية" else "CLEAR CIRCULAR GAUGES · REAL ECU READINGS"
            textSize = 12f
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
            setTextColor(if (isLightTheme) Color.rgb(80, 101, 120) else Color.rgb(174, 191, 204))
            setPadding(0, 0, 0, dp(5))
        })
        lastUpdatedLabel?.let {
            page.removeView(it)
            it.textSize = 10f
            it.setTextColor(if (isLightTheme) Color.rgb(80, 101, 120) else Color.rgb(174, 191, 204))
            it.setPadding(0, dp(2), 0, dp(6))
            liveDataPage.addView(it, LinearLayout.LayoutParams(-1, -2))
        }
        page.removeView(sensorPanel)
        liveDataPage.addView(sensorPanel, LinearLayout.LayoutParams(-1, -2))
        addButton(liveDataPage, if (isArabicUi) "قطع الاتصال بجهاز OBD2" else "DISCONNECT OBD2", Color.rgb(190, 74, 62)) {
            closeConnections()
            status.text = if (isArabicUi) "● غير متصل" else "● DISCONNECTED"
            Toast.makeText(this, if (isArabicUi) "تم قطع اتصال OBD2" else "OBD2 disconnected", Toast.LENGTH_SHORT).show()
        }
        addButton(liveDataPage, if (isArabicUi) "خروج من التطبيق" else "EXIT APP", Color.rgb(110, 55, 55)) {
            AlertDialog.Builder(this)
                .setTitle(if (isArabicUi) "الخروج من AutoDiag Pro" else "Exit AutoDiag Pro")
                .setMessage(if (isArabicUi) "سيتم إيقاف التحديث وقطع اتصال جهاز OBD2. هل تريد الخروج؟" else "Live updates will stop and the OBD2 connection will close. Exit now?")
                .setNegativeButton(if (isArabicUi) "إلغاء" else "Cancel", null)
                .setPositiveButton(if (isArabicUi) "خروج" else "Exit") { _, _ ->
                    closeConnections()
                    finish()
                }.show()
        }
        val liveDataScroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = true
            setPadding(0, 0, 0, dp(4))
            addView(liveDataPage)
        }

        // Move all diagnostic actions after the marker into their own section.
        val markerIndex = page.indexOfChild(diagnosticsContentMarker)
        while (markerIndex >= 0 && page.childCount > markerIndex) {
            val child = page.getChildAt(markerIndex)
            page.removeViewAt(markerIndex)
            if (child !== diagnosticsContentMarker) diagnosticsPage.addView(child)
        }
        // Attach the home content to its ScrollView.
        scroll.addView(page)
        // Keep diagnostic feedback on the diagnostics screen, where users trigger commands.
        reportPage.removeView(results)
        diagnosticsPage.addView(sectionTitle(if (isArabicUi) "سجل التشخيص" else "DIAGNOSTIC LOG"))
        diagnosticsPage.addView(results)
        // Keep the app to four swipeable sections by combining reports with diagnostics.
        while (reportPage.childCount > 0) {
            val child = reportPage.getChildAt(0)
            reportPage.removeViewAt(0)
            diagnosticsPage.addView(child)
        }
        val diagnosticsScroll = ScrollView(this).apply {
            visibility = View.GONE
            clipToPadding = true
            setPadding(0, 0, 0, dp(36))
            addView(diagnosticsPage)
        }
        val settingsPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(30))
        }
        settingsPage.addView(TextView(this).apply {
            text = if (isArabicUi) "الإعدادات والمركبة" else "SETTINGS & VEHICLE"; textSize = 23f; gravity = Gravity.CENTER
            setTextColor(primaryText); setPadding(0, 0, 0, dp(8))
        })
        settingsPage.addView(TextView(this).apply {
            text = if (isArabicUi) "إعدادات التطبيق والاتصال والمركبة" else "APP, CONNECTION & VEHICLE SETTINGS"; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(secondaryText); setPadding(0, 0, 0, dp(18))
        })
        settingsPage.addView(sectionTitle(if (isArabicUi) "الاتصال" else "CONNECTION"))
        addButton(settingsPage, if (isArabicUi) "اتصال بجهاز OBD2 عبر Bluetooth" else "Connect via Bluetooth OBD2", Color.rgb(197, 101, 29)) { chooseConnection() }
        addButton(settingsPage, if (isArabicUi) "اتصال Wi-Fi OBD2" else "Connect via Wi-Fi OBD2", Color.rgb(48, 102, 140)) { showWifiDialog() }
        addButton(settingsPage, if (isArabicUi) "قطع الاتصال" else "Disconnect", Color.rgb(130, 65, 58)) {
            closeConnections(); status.text = "● غير متصل | DISCONNECTED"; showResult("تم إغلاق اتصال OBD2")
        }
        val prefs = getSharedPreferences("autodiag_settings", MODE_PRIVATE)
        settingsPage.addView(Switch(this).apply {
            text = if (isArabicUi) "إعادة الاتصال تلقائياً بآخر محول OBD2" else "Automatically reconnect to last OBD2 adapter"
            textSize = 15f; setTextColor(primaryText)
            isChecked = prefs.getBoolean("auto_reconnect", true)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            setOnCheckedChangeListener { _, enabled ->
                prefs.edit().putBoolean("auto_reconnect", enabled).apply()
                if (enabled) {
                    autoConnectAttemptedThisResume = false
                    tryAutoConnectSavedDevice()
                }
            }
        })
        settingsPage.addView(sectionTitle(if (isArabicUi) "اللغة" else "LANGUAGE"))
        val languageRow = TextView(this).apply {
            text = if (isArabicUi) "لغة التطبيق: العربية  ▾" else "App language: English  ▾"
            textSize = 15f
            setTextColor(if (isLightTheme) Color.rgb(24, 34, 48) else Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(if (isLightTheme) Color.WHITE else Color.rgb(27, 32, 40), dp(14), Color.rgb(197, 101, 29), dp(1))
            setOnClickListener {
                val choices = arrayOf("العربية", "English")
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(if (isArabicUi) "اختر لغة التطبيق" else "Choose app language")
                    .setSingleChoiceItems(choices, if (isArabicUi) 0 else 1) { dialog, which ->
                        val arabic = which == 0
                        prefs.edit().putString("language", if (arabic) "ar" else "en").apply()
                        isArabicUi = arabic
                        dialog.dismiss()
                        createScreen()
                    }
                    .setNegativeButton(if (isArabicUi) "إلغاء" else "Cancel", null)
                    .show()
            }
        }
        settingsPage.addView(languageRow)
        settingsPage.addView(sectionTitle(if (isArabicUi) "التفضيلات" else "PREFERENCES"))
        val appearanceCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(if (isLightTheme) Color.WHITE else Color.rgb(23, 30, 39), dp(16), if (isLightTheme) Color.rgb(205, 215, 226) else Color.rgb(72, 84, 98), dp(1))
        }
        appearanceCard.addView(TextView(this).apply {
            text = if (isArabicUi) "مظهر التطبيق" else "App appearance"
            textSize = 16f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(primaryText); setPadding(0, 0, 0, dp(5))
        })
        appearanceCard.addView(TextView(this).apply {
            text = if (isArabicUi) "لوحة أزرق رمادي مريحة مع عدادات ملونة وأرقام عالية التباين" else "Comfortable blue-slate dashboard with colored gauges and high-contrast readings"
            textSize = 13f; setTextColor(secondaryText)
        })
        settingsPage.addView(appearanceCard)
        settingsPage.addView(Switch(this).apply {
            text = if (isArabicUi) "المظهر الهادئ (فاتح / داكن)" else "Comfortable appearance (light / dark)"
            textSize = 15f; setTextColor(primaryText); isChecked = isLightTheme
            setPadding(dp(8), dp(12), dp(8), dp(12))
            setOnCheckedChangeListener { _, enabled ->
                isLightTheme = enabled
                getSharedPreferences("autodiag_settings", MODE_PRIVATE).edit().putBoolean("light_theme", enabled).apply()
                createScreen()
            }
        })
        settingsPage.addView(Switch(this).apply {
            text = if (isArabicUi) "التحديث التلقائي للبيانات" else "Automatic data refresh"; textSize = 15f; setTextColor(primaryText)
            isChecked = prefs.getBoolean("auto_refresh", true)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            setOnCheckedChangeListener { _, enabled ->
                prefs.edit().putBoolean("auto_refresh", enabled).apply()
                if (enabled && isConnected()) startAutoRefresh() else if (!enabled) stopAutoRefresh()
            }
        })
        settingsPage.addView(Switch(this).apply {
            text = if (isArabicUi) "منع إطفاء الشاشة أثناء وضع القيادة" else "Keep screen on in driving mode"
            textSize = 15f; setTextColor(primaryText)
            isChecked = prefs.getBoolean("keep_screen_on_driving", true)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            setOnCheckedChangeListener { _, enabled ->
                prefs.edit().putBoolean("keep_screen_on_driving", enabled).apply()
                if (isDrivingScreenVisible()) {
                    if (enabled) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        })
        settingsPage.addView(Switch(this).apply {
            text = if (isArabicUi) "تنبيه صوتي واحد عند اكتشاف مشكلة" else "Single sound alert when a problem is detected"; textSize = 15f; setTextColor(primaryText)
            isChecked = prefs.getBoolean("alert_sound", true)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            setOnCheckedChangeListener { _, enabled -> prefs.edit().putBoolean("alert_sound", enabled).apply() }
        })
        settingsPage.addView(sectionTitle(if (isArabicUi) "بيانات المركبة" else "VEHICLE DATA"))
        addButton(settingsPage, if (isArabicUi) "إدخال أو تعديل رقم الهيكل VIN" else "Enter or edit VIN", Color.rgb(62, 104, 135)) { promptForVin() }
        addButton(settingsPage, if (isArabicUi) "تصفير بيانات الرحلة" else "Reset trip data", Color.rgb(93, 105, 119)) { resetTripData() }
        settingsPage.addView(sectionTitle(if (isArabicUi) "التقارير والمعلومات" else "REPORTS & ABOUT"))
        addButton(settingsPage, if (isArabicUi) "إنشاء تقرير PDF" else "Create PDF report", Color.rgb(31, 105, 145)) { exportPdfReport() }
        addButton(settingsPage, if (isArabicUi) "مشاركة تقرير الفحص" else "Share diagnostic report", Color.rgb(44, 75, 105)) { shareReport() }
        settingsPage.addView(TextView(this).apply {
            text = if (isArabicUi) "AutoDiag Pro 1.3.1\nيدعم محولات OBD-II المتوافقة مع ELM327 عبر Bluetooth أو Wi-Fi.\nقد تختلف الحساسات المتاحة حسب السيارة. القراءات إرشادية ولا تغني عن الفحص الفني المعتمد." else "AutoDiag Pro 1.3.1\nSupports ELM327-compatible OBD-II adapters over Bluetooth or Wi-Fi.\nAvailable sensors vary by vehicle. Readings are indicative and do not replace professional inspection."
            textSize = 13f; gravity = Gravity.CENTER; setTextColor(secondaryText)
            setPadding(dp(12), dp(18), dp(12), dp(18))
            background = rounded(if (isLightTheme) Color.WHITE else Color.rgb(27, 32, 40), dp(14), if (isLightTheme) Color.rgb(205, 215, 226) else Color.rgb(72, 81, 92), dp(1))
        })
        val settingsScroll = ScrollView(this).apply { addView(settingsPage) }
        val reportScroll = ScrollView(this).apply { addView(reportPage) }
        scroll.isFillViewport = true
        diagnosticsScroll.isFillViewport = true
        reportScroll.isFillViewport = true
        settingsScroll.isFillViewport = true

        // Four full-width, horizontally swipeable sections. Each section scrolls vertically
        // only when its own content is taller than the available viewport.
        // Open directly on the complete live sensor/gauge page at every app launch.
        var currentSection = 1
        var updateSectionNavigation: (Int) -> Unit = {}
        val pagesRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val sectionPages = listOf(scroll, liveDataScroll, diagnosticsScroll, settingsScroll)
        sectionPages.forEach { section ->
            section.visibility = View.VISIBLE
            pagesRow.addView(section, LinearLayout.LayoutParams(-1, -1))
        }
        // Keep the pager's mechanics LTR so Android's RTL scroll origin cannot
        // shift every page partly off-screen. Individual page content remains RTL for Arabic.
        pagesRow.layoutDirection = View.LAYOUT_DIRECTION_LTR
        sectionPages.forEach { it.layoutDirection = if (isArabicUi) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR }
        val pager = object : HorizontalScrollView(this) {
            private fun sizePages(viewportWidth: Int, viewportHeight: Int) {
                if (viewportWidth <= 0 || pagesRow.childCount == 0) return
                // Explicitly size every page to the actual visible viewport. Match-parent
                // children inside a horizontal row can otherwise be measured as half-width
                // on RTL devices, exposing two adjacent pages at the same time.
                pagesRow.layoutParams = pagesRow.layoutParams.apply {
                    width = viewportWidth * pagesRow.childCount
                    height = viewportHeight
                }
                for (i in 0 until pagesRow.childCount) {
                    val child = pagesRow.getChildAt(i)
                    child.layoutParams = child.layoutParams.apply {
                        width = viewportWidth
                        height = viewportHeight
                    }
                    child.minimumWidth = viewportWidth
                }
                pagesRow.requestLayout()
                requestLayout()
                post { scrollTo(currentSection * viewportWidth, 0) }
            }
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                sizePages(w, h)
            }
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                post { sizePages(width, height) }
            }
        }.apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            clipChildren = true
            clipToPadding = true
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isSmoothScrollingEnabled = true
            addView(pagesRow, android.widget.FrameLayout.LayoutParams(-2, -1))
        }

        // Bottom navigation doubles as a page selector; swiping updates its selected state.
        val navigation = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(7), dp(7), dp(7))
            background = rounded(if (isLightTheme) Color.rgb(232, 238, 245) else Color.rgb(17, 23, 31), dp(18), if (isLightTheme) Color.rgb(195, 207, 220) else Color.rgb(70, 82, 96), dp(1))
        }
        val navItems = mutableListOf<LinearLayout>()
        val navIcons = mutableListOf<TextView>()
        val navLabels = mutableListOf<TextView>()
        val navNames = if (isArabicUi)
            listOf("الرئيسية", "القراءات", "التشخيص", "الإعدادات")
        else listOf("Home", "Live Data", "Diagnostics", "Settings")
        val navSymbols = listOf("⌂", "⌕", "▤", "⚙")
        fun makeNavItem(index: Int): LinearLayout {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(3), dp(5), dp(3), dp(5))
                background = rounded(if (index == 0) Color.rgb(197, 101, 29) else if (isLightTheme) Color.rgb(242, 246, 250) else Color.rgb(39, 47, 58), dp(12))
            }
            val icon = TextView(this).apply {
                text = navSymbols[index]; textSize = 20f; gravity = Gravity.CENTER
                setTextColor(if (index == 0) Color.WHITE else if (isLightTheme) Color.rgb(69, 84, 101) else Color.rgb(164, 176, 190))
            }
            val label = TextView(this).apply {
                text = navNames[index]; textSize = 10f; gravity = Gravity.CENTER
                setTextColor(if (index == 0) Color.WHITE else if (isLightTheme) Color.rgb(69, 84, 101) else Color.rgb(164, 176, 190))
                maxLines = 1
            }
            item.addView(icon)
            item.addView(label)
            navIcons.add(icon)
            navLabels.add(label)
            navItems.add(item)
            item.contentDescription = navNames[index]
            item.setOnClickListener {
                currentSection = index
                pager.smoothScrollTo(index * pager.width, 0)
                updateSectionNavigation(index)
            }
            return item
        }
        fun addNavigationItems() {
            for (index in 0..3) {
                navigation.addView(makeNavItem(index), LinearLayout.LayoutParams(0, dp(62), 1f).apply {
                    if (index > 0) marginStart = dp(5)
                })
            }
        }
        fun selectSectionFromSwipe() {
            if (pager.width <= 0) return
            val selected = ((pager.scrollX.toFloat() / pager.width) + 0.5f).toInt().coerceIn(0, 3)
            if (selected != currentSection) {
                currentSection = selected
                updateSectionNavigation(selected)
            }
        }
        // Defined after the navigation views exist; keeps icons and labels synchronized.
        fun refreshNavigation(selected: Int) {
            navItems.forEachIndexed { index, item ->
                val active = index == selected
                item.background = rounded(
                    if (active) Color.rgb(197, 101, 29) else if (isLightTheme) Color.rgb(242, 246, 250) else Color.rgb(39, 47, 58),
                    dp(12),
                    if (active) Color.rgb(235, 145, 70) else if (isLightTheme) Color.rgb(190, 202, 214) else Color.rgb(65, 76, 90),
                    dp(1)
                )
                val tint = if (active) Color.WHITE else if (isLightTheme) Color.rgb(69, 84, 101) else Color.rgb(164, 176, 190)
                navIcons[index].setTextColor(tint)
                navLabels[index].setTextColor(tint)
                item.contentDescription = navNames[index] + if (active) {
                    if (isArabicUi) "، الصفحة الحالية" else ", selected"
                } else ""
            }
        }
        updateSectionNavigation = { selected -> refreshNavigation(selected) }
        addNavigationItems()
        refreshNavigation(currentSection)
        pager.setOnScrollChangeListener { _, _, _, _, _ -> selectSectionFromSwipe() }

        root.addView(pager, LinearLayout.LayoutParams(-1, 0, 1f))
        val navigationParams = LinearLayout.LayoutParams(-1, dp(72))
        root.addView(navigation, navigationParams)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bottomInset = insets.systemWindowInsetBottom.coerceAtLeast(0)
            navigationParams.height = dp(72) + bottomInset
            navigation.layoutParams = navigationParams
            insets
        }
        setContentView(root)
        // The root hosts a horizontally paged layout; keep it LTR and apply RTL
        // only to the page contents to prevent horizontal clipping on Arabic devices.
        root.layoutDirection = View.LAYOUT_DIRECTION_LTR
        navigation.layoutDirection = if (isArabicUi) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        applySingleLanguage(root)
    }

    private fun localizedLabel(value: String): String {
        val arToEn = mapOf(
            "اتصال المركبة" to "VEHICLE CONNECTION",
            "مركز ذكي لمراقبة المركبة وتشخيص الأعطال" to "Smart vehicle monitoring and diagnostics",
            "المحرك والأداء  ·  ENGINE" to "ENGINE & PERFORMANCE",
            "الكهرباء والشحن  ·  ELECTRICAL" to "ELECTRICAL & CHARGING",
            "الوقود والاحتراق  ·  FUEL" to "FUEL & COMBUSTION",
            "الحرارة والأنظمة  ·  SYSTEMS" to "TEMPERATURE & SYSTEMS",
            "استهلاك الوقود والخزان  ·  ECONOMY" to "FUEL ECONOMY & TANK",
            "حرارة المحرك" to "Engine temperature",
            "دواسة الوقود" to "Throttle",
            "جهد البطارية / الشحن" to "Battery / charging voltage",
            "حرارة زيت المحرك" to "Engine oil temperature",
            "اتصال Wi-Fi OBD2" to "Connect OBD2 via Wi-Fi",
            "قطع الاتصال" to "Disconnect",
            "واجهة التطبيق" to "App appearance",
            "المظهر الداكن المعدني مع مؤشرات برتقالية نشط." to "Dark metallic theme with orange indicators is active.",
            "التحديث التلقائي للبيانات" to "Automatic data refresh",
            "التنبيه الصوتي عند اكتشاف مشكلة" to "Sound alert when a problem is detected",
            "بيانات المركبة  /  VEHICLE" to "Vehicle data",
            "إدخال أو تعديل رقم الشاصي VIN" to "Enter or edit VIN",
            "تصفير بيانات الرحلة" to "Reset trip data",
            "التقارير والمعلومات  /  REPORTS & ABOUT" to "Reports & information",
            "إنشاء تقرير PDF" to "Create PDF report",
            "مشاركة تقرير الفحص" to "Share diagnostic report",
            "مركز القيادة" to "LIVE DASHBOARD",
            "لوحة القيادة" to "LIVE DASHBOARD",
            "حالة المركبة  /  HEALTH STATUS" to "VEHICLE HEALTH",
            "البيانات الحية  /  LIVE SENSORS" to "LIVE DATA",
            "أدوات التشخيص  /  DIAGNOSTICS" to "DIAGNOSTIC TOOLS",
            "وضع القيادة المبسط  ·  SIMPLE DRIVE VIEW" to "SIMPLE DRIVE VIEW",
            "▶ بدء الفحص الشامل OBD-II  ·  FULL SCAN" to "▶ START FULL OBD-II SCAN",
            "تحديث البيانات الحية  ·  REFRESH" to "REFRESH LIVE DATA",
            "إدخال / تعديل رقم الشاصي VIN" to "Enter / edit VIN",
            "تصفير بيانات الرحلة والاستهلاك" to "Reset trip and fuel data",
            "قراءة أكواد الأعطال  ·  READ DTC" to "READ DTC",
            "مسح أكواد الأعطال  ·  CLEAR DTC" to "CLEAR DTC",
            "تحديث القراءات" to "Refresh readings",
            "اتصال بجهاز OBD2" to "Connect OBD2 device",
            "العودة إلى لوحة الفحص" to "Back to dashboard",
            "🔎 فحص شامل" to "🔎 FULL SCAN",
            "↻ تحديث" to "↻ REFRESH",
            "📄 تقرير" to "📄 REPORT",
            "غير متصل" to "DISCONNECTED",
            "متصل" to "CONNECTED",
            "● غير متصل" to "● DISCONNECTED",
            "بانتظار بيانات السيارة" to "Waiting for vehicle data",
            "التحديث التلقائي: بانتظار الاتصال" to "Auto refresh: waiting for connection",
            "السرعة" to "Speed",
            "دوران المحرك" to "Engine RPM",
            "حرارة المحرك" to "Engine temperature",
            "العودة إلى لوحة الفحص" to "Back to dashboard"
        )
        val enToAr = arToEn.entries.associate { it.value to it.key }
        return if (isArabicUi) enToAr[value] ?: value else arToEn[value] ?: value
    }

    private fun applySingleLanguage(view: View) {
        if (view is TextView) {
            val original = view.text?.toString().orEmpty()
            val separators = listOf(" / ", " | ", " · ")
            val separator = separators.firstOrNull { original.contains(it) }
            if (separator != null) {
                val parts = original.split(separator).filter { it.isNotBlank() }
                val arabic = parts.firstOrNull { part -> part.any { it.code in 0x0600..0x06FF } }
                val english = parts.firstOrNull { part -> part.any { it in 'A'..'Z' || it in 'a'..'z' } }
                val selected = if (isArabicUi) arabic else english
                if (selected != null) view.text = selected.trim()
            }
            view.text = localizedLabel(view.text.toString())
            view.textDirection = if (isArabicUi) View.TEXT_DIRECTION_FIRST_STRONG_RTL else View.TEXT_DIRECTION_FIRST_STRONG_LTR
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) applySingleLanguage(view.getChildAt(i))
        }
    }

    private fun isDrivingScreenVisible(): Boolean = drivingSpeed != null

    private fun createDrivingScreen() {
        if (getSharedPreferences("autodiag_settings", MODE_PRIVATE).getBoolean("keep_screen_on_driving", true)) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(14), dp(18), dp(12))
            setBackgroundColor(if (isLightTheme) Color.rgb(241, 245, 249) else Color.rgb(8, 10, 14))
        }
        root.addView(TextView(this).apply {
            text = if (isArabicUi) "AUTODIAG PRO  ·  القيادة" else "AUTODIAG PRO  ·  DRIVE"; textSize = 12f
            gravity = Gravity.CENTER; letterSpacing = 0.12f
            setTextColor(Color.rgb(130, 160, 184))
        })
        status = TextView(this).apply {
            text = "● غير متصل"; textSize = 13f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(190, 202, 214)); setPadding(0, dp(10), 0, dp(3))
        }
        root.addView(status)
        lastUpdatedLabel = TextView(this).apply {
            text = "التحديث التلقائي: بانتظار الاتصال"; textSize = 11f
            gravity = Gravity.CENTER; setTextColor(Color.rgb(130, 160, 184))
            setPadding(0, dp(2), 0, dp(10))
        }
        root.addView(lastUpdatedLabel)
        val speedCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(10), dp(12), dp(10), dp(12))
            background = rounded(if (isLightTheme) Color.rgb(255, 255, 255) else Color.rgb(17, 27, 39), dp(22), if (isLightTheme) Color.rgb(205, 215, 226) else null, if (isLightTheme) dp(1) else 0)
        }
        speedCard.addView(TextView(this).apply {
            text = if (isArabicUi) "السرعة" else "SPEED"; textSize = 16f; gravity = Gravity.CENTER
            setTextColor(if (isLightTheme) Color.rgb(65, 82, 101) else Color.rgb(160, 180, 198))
        })
        drivingSpeed = TextView(this).apply {
            text = "—"; textSize = 64f; gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        speedCard.addView(drivingSpeed!!)
        speedCard.addView(TextView(this).apply {
            text = "km/h"; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(90, 190, 220))
        })
        root.addView(speedCard, LinearLayout.LayoutParams(-1, dp(190)).apply {
            topMargin = dp(8); bottomMargin = dp(12)
        })

        drivingRpmGauge = CompactMetricGauge(this, "RPM", "—", Color.rgb(65, 190, 225))
        drivingTempGauge = CompactMetricGauge(this, if (isArabicUi) "الحرارة" else "COOLANT", "— °C", Color.rgb(65, 210, 165))
        drivingOilGauge = CompactMetricGauge(this, if (isArabicUi) "حرارة الزيت" else "OIL TEMP", "— °C", Color.rgb(245, 190, 85))
        drivingVoltage = CompactMetricGauge(this, if (isArabicUi) "البطارية" else "BATTERY", "— V", Color.rgb(160, 145, 235))
        // Keep all four compact circular secondary readings visible in one row.
        val gaugeRows = listOf(
            listOf(drivingRpmGauge!!, drivingTempGauge!!, drivingOilGauge!!, drivingVoltage!!)
        )
        gaugeRows.forEach { rowGauges ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            rowGauges.forEachIndexed { index, gauge ->
                row.addView(gauge, LinearLayout.LayoutParams(0, dp(108), 1f).apply {
                    if (index > 0) marginStart = dp(2)
                    if (index < rowGauges.lastIndex) marginEnd = dp(2)
                })
            }
            root.addView(row, LinearLayout.LayoutParams(-1, dp(108)))
        }
        drivingAlert = TextView(this).apply {
            text = if (isArabicUi) "بانتظار بيانات السيارة" else "WAITING FOR VEHICLE DATA"; textSize = 12f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(170, 185, 198))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        root.addView(drivingAlert)
        addButton(root, if (isArabicUi) "تحديث القراءات" else "REFRESH READINGS", Color.rgb(27, 92, 125)) { readLiveData() }
        addButton(root, if (isArabicUi) "اتصال بجهاز OBD2" else "CONNECT OBD2", Color.rgb(31, 76, 104)) { chooseConnection() }
        addButton(root, if (isArabicUi) "العودة إلى لوحة الفحص" else "BACK TO DASHBOARD", Color.rgb(47, 58, 72)) {
            drivingSpeed = null; drivingRpm = null; drivingTemp = null; drivingEngineOilTemp = null; drivingAlert = null
            drivingVoltage = null; drivingRpmGauge = null; drivingTempGauge = null; drivingOilGauge = null
            createScreen()
        }
        setContentView(root)
        applySingleLanguage(root)
    }

    private fun rounded(color: Int, radius: Int, stroke: Int? = null, strokeWidth: Int = 0): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color); cornerRadius = radius.toFloat()
            if (stroke != null && strokeWidth > 0) setStroke(strokeWidth, stroke)
        }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun quickMetric(label: String, value: TextView): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        setPadding(dp(5), dp(7), dp(5), dp(7))
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(Color.rgb(29, 38, 49))
            setStroke(dp(1), Color.rgb(197, 101, 29))
        }
        addView(TextView(this@MainActivity).apply {
            text = label; textSize = 10f; gravity = Gravity.CENTER
            maxLines = 2
            setTextColor(Color.rgb(184, 194, 205))
        })
        value.textSize = 19f
        value.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        addView(value)
    }

    private fun sectionTitle(label: String): TextView = TextView(this).apply {
        text = label; textSize = 15f
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER_VERTICAL; setTextColor(Color.rgb(27, 125, 143))
        setPadding(dp(4), dp(22), dp(4), dp(10))
    }
    // Live sensor values are displayed as compact, colored circular dials.
    private fun sensorLine(ar: String, en: String, initial: String): CompactMetricGauge {
        val label = if (isArabicUi) ar else en
        val palette = intArrayOf(
            Color.rgb(65, 190, 225), Color.rgb(65, 210, 165),
            Color.rgb(245, 190, 85), Color.rgb(160, 145, 235),
            Color.rgb(235, 126, 85)
        )
        return CompactMetricGauge(this, label, initial, palette[(ar.hashCode().ushr(1)) % palette.size]).apply {
            contentDescription = "$label $initial"
        }
    }

    private fun updateSensor(index: Int, value: String, state: String = "normal", alert: String? = null) {
        if (sensorRows.size > index) {
            sensorRows[index].setStatus(value, state)
            if (alert != null) liveAlerts.add(alert)
        }
    }

    private fun sensorState(value: Float?, low: Float? = null, high: Float? = null, criticalHigh: Float? = null): String {
        if (value == null) return "unavailable"
        if (criticalHigh != null && value >= criticalHigh) return "high"
        if (high != null && value > high) return "warning"
        if (low != null && value < low) return "low"
        return "normal"
    }

    // Play exactly one short beep when a new active alert set appears.
    private fun playAlertToneIfNeeded() {
        if (!getSharedPreferences("autodiag_settings", MODE_PRIVATE).getBoolean("alert_sound", true)) return
        if (liveAlerts.isEmpty() || alertTonePlayedThisSession) return
        // One short beep for the first detected alert in this app session only.
        alertTonePlayedThisSession = true
        lastAlertToneAt = android.os.SystemClock.elapsedRealtime()
        try {
            if (toneGenerator == null) toneGenerator = ToneGenerator(AudioManager.STREAM_ALARM, 65)
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 300)
        } catch (_: Exception) { }
    }

    private fun refreshAlertSummary() {
        if (liveAlerts.isEmpty()) {
            alertSummary.text = "🟢 جميع القراءات المراقبة ضمن الحدود العامة | No active alerts"
            alertSummary.setTextColor(Color.rgb(100, 230, 150))
            alertSummary.setBackgroundColor(Color.rgb(18, 55, 42))
        } else {
            alertSummary.text = "⚠ تنبيهات تحتاج الانتباه | CHECK REQUIRED\n" + liveAlerts.distinct().joinToString("\n")
            alertSummary.setTextColor(Color.rgb(255, 190, 100))
            alertSummary.setBackgroundColor(Color.rgb(75, 42, 25))
        }
    }

    private fun addButton(root: LinearLayout, label: String, color: Int = Color.rgb(24, 110, 190), action: () -> Unit) {
        val symbol = when {
            label.contains("اتصال") || label.contains("CONNECT", true) -> "◉"
            label.contains("فحص") || label.contains("SCAN", true) -> "⌕"
            label.contains("تقرير") || label.contains("REPORT", true) -> "▤"
            label.contains("VIN", true) || label.contains("هيكل") -> "⌖"
            label.contains("مسح") || label.contains("CLEAR", true) -> "×"
            label.contains("تحديث") || label.contains("REFRESH", true) -> "↻"
            label.contains("رحلة") || label.contains("TRIP", true) -> "◷"
            label.contains("صيانة") || label.contains("MAINTENANCE", true) -> "⚒"
            else -> "◇"
        }
        val surface = if (isLightTheme) Color.rgb(255, 255, 255) else Color.rgb(25, 33, 43)
        val border = if (isLightTheme) Color.rgb(207, 217, 228) else Color.rgb(62, 77, 94)
        val foreground = if (isLightTheme) Color.rgb(28, 42, 58) else Color.rgb(232, 238, 245)
        val button = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(3), dp(14), dp(3))
            background = rounded(surface, dp(14), border, dp(1))
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { action() }
            addView(TextView(this@MainActivity).apply {
                text = symbol
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(color)
                includeFontPadding = false
            }, LinearLayout.LayoutParams(dp(34), -1))
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 15f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                gravity = if (isArabicUi) Gravity.CENTER_VERTICAL or Gravity.RIGHT else Gravity.CENTER_VERTICAL or Gravity.LEFT
                setTextColor(foreground)
                maxLines = 2
                setPadding(dp(8), 0, dp(8), 0)
            }, LinearLayout.LayoutParams(0, -1, 1f))
            addView(TextView(this@MainActivity).apply {
                text = if (isArabicUi) "‹" else "›"
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(if (isLightTheme) Color.rgb(126, 143, 162) else Color.rgb(130, 150, 170))
            }, LinearLayout.LayoutParams(dp(22), -1))
        }
        root.addView(button, LinearLayout.LayoutParams(-1, dp(52)).apply {
            topMargin = dp(5)
            bottomMargin = dp(5)
        })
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
                    sendCommand(it, if (it == "ATZ") 6000L else 1800L)
                    Thread.sleep(150)
                }
                val ecuProbe = sendCommand("0100", 8000L)
                ecuResponding = ecuProbe.replace(" ", "").contains("4100")
                runOnUiThread {
                    bluetoothConnectInProgress = false
                    status.text = if (ecuResponding) "المحول وكمبيوتر السيارة متصلان" else "المحول متصل · لا توجد استجابة من ECU"
                    if (ecuResponding) startAutoRefresh()
                    showResult(if (ecuResponding) "تم الاتصال بالمحول واستلمنا استجابة من كمبيوتر السيارة ECU."
                        else "اتصل الهاتف بالمحول، لكن كمبيوتر السيارة لم يستجب لطلب OBD-II 0100. تحقق من تشغيل المحرك/الإشعال وتوافق المحول ومنفذ OBD.")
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

    private fun startAutoRefresh() {
        if (!getSharedPreferences("autodiag_settings", MODE_PRIVATE).getBoolean("auto_refresh", true)) return
        autoRefreshEnabled = true
        refreshHandler.removeCallbacks(autoRefreshTask)
        lastUpdatedLabel?.text = "● التحديث التلقائي نشط · كل دورة بعد اكتمال القراءة"
        refreshHandler.post(autoRefreshTask)
    }

    private fun stopAutoRefresh() {
        autoRefreshEnabled = false
        refreshHandler.removeCallbacks(autoRefreshTask)
    }

    private fun closeConnections() {
        stopAutoRefresh()
        ecuResponding = false
        try { socket?.close() } catch (_: Exception) {}
        try { wifiSocket?.close() } catch (_: Exception) {}
        socket = null
        wifiSocket = null
        input = null
        output = null
    }

    private fun isConnected(): Boolean =
        (socket?.isConnected == true) ||
            (wifiSocket?.let { it.isConnected && !it.isClosed } == true)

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
        if (bluetoothConnectInProgress) return
        bluetoothConnectInProgress = true
        status.text = if (isArabicUi) "جار الاتصال..." else "Connecting..."
        Thread {
            try {
                socket?.close()
                val newSocket = device.createRfcommSocketToServiceRecord(sppUUID)
                newSocket.connect()
                socket = newSocket
                input = newSocket.inputStream
                output = newSocket.outputStream
                listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0").forEach {
                    sendCommand(it, if (it == "ATZ") 6000L else 1800L)
                    Thread.sleep(150)
                }
                val ecuProbe = sendCommand("0100", 8000L)
                ecuResponding = ecuProbe.replace(" ", "").contains("4100")
                runOnUiThread {
                    // Persist the successfully connected adapter for automatic reconnection.
                    getSharedPreferences("autodiag_settings", MODE_PRIVATE).edit()
                        .putString("last_obd_bluetooth_address", device.address)
                        .putBoolean("auto_reconnect", true)
                        .apply()
                    bluetoothConnectInProgress = false
                    status.text = if (ecuResponding) "المحول وكمبيوتر السيارة متصلان" else "المحول متصل · لا توجد استجابة من ECU"
                    if (ecuResponding) startAutoRefresh()
                    showResult(if (ecuResponding) "تم الاتصال بالمحول واستلمنا استجابة من كمبيوتر السيارة ECU."
                        else "تم الاتصال بالمحول فقط، لكن كمبيوتر السيارة لم يستجب لطلب OBD-II 0100. تحقق من تشغيل الإشعال وتوافق المحول.")
                }
            } catch (e: Exception) {
                try { socket?.close() } catch (_: Exception) {}
                bluetoothConnectInProgress = false
                runOnUiThread {
                    status.text = "فشل الاتصال"
                    showResult(e.message ?: "Connection error")
                }
            }
        }.start()
    }

    /**
     * Single-flight ELM command channel. The monitor is a fair-enough serialized
     * critical section for every caller (connect, scan and live polling), so a
     * reply can never be consumed by a different command.
     */
    @Synchronized
    private fun sendCommand(command: String, timeoutMs: Long = 1800L): String {
        val safeCommand = command.trim().uppercase()
        require(safeCommand.matches(Regex("(AT[A-Z0-9]+|[0-9A-F]{2,64})"))) {
            "Invalid ELM327 command"
        }
        val out = output ?: throw java.io.IOException("OBD adapter output is not connected")
        val stream = input ?: throw java.io.IOException("OBD adapter input is not connected")
        val timeout = timeoutMs.coerceIn(500L, 20000L)
        out.write((safeCommand + "\r").toByteArray(Charsets.US_ASCII))
        out.flush()

        val response = StringBuilder()
        val buffer = ByteArray(256)
        val deadline = android.os.SystemClock.elapsedRealtime() + timeout
        var promptReceived = false
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val available = stream.available()
            if (available > 0) {
                val count = stream.read(buffer, 0, minOf(buffer.size, available))
                if (count > 0) response.append(String(buffer, 0, count, Charsets.US_ASCII))
                if (response.indexOf(">") >= 0) {
                    promptReceived = true
                    break
                }
            } else {
                Thread.sleep(25L)
            }
        }

        val text = response.toString().replace(">", "").trim()
        if (!promptReceived) {
            throw java.net.SocketTimeoutException(
                if (text.isEmpty()) "ELM327 timeout: no response for $safeCommand"
                else "ELM327 timeout waiting for prompt after $safeCommand: $text"
            )
        }
        if (text.isEmpty()) throw java.io.IOException("Empty ELM327 response for $safeCommand")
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

    // Generic OBD-II scan: emissions/powertrain DTC modes supported by standard ELM327 adapters.
    // This does not claim access to manufacturer-specific ABS, airbag, body or transmission modules.
    private fun scanAllDiagnostics() {
        if (!isConnected()) {
            showResult("يرجى الاتصال بمحول OBD2 أولاً قبل بدء الفحص.")
            return
        }
        stopAutoRefresh()
        if (!readInProgress.compareAndSet(false, true)) {
            if (!diagnosticScanQueued) {
                diagnosticScanQueued = true
                status.text = "بانتظار انتهاء تحديث الحساسات لبدء الفحص الشامل..."
                showResult("تم طلب الفحص الشامل. سيبدأ تلقائياً فور انتهاء قراءة الحساسات الحالية.")
                refreshHandler.postDelayed({ tryStartQueuedDiagnosticScan() }, 500L)
            }
            return
        }
        diagnosticScanQueued = false
        runFullDiagnosticScan()
    }

    private fun tryStartQueuedDiagnosticScan() {
        if (!diagnosticScanQueued) return
        if (!isConnected()) {
            diagnosticScanQueued = false
            showResult("انقطع اتصال OBD2 قبل بدء الفحص. أعد الاتصال وحاول مجدداً.")
            return
        }
        if (!readInProgress.compareAndSet(false, true)) {
            refreshHandler.postDelayed({ tryStartQueuedDiagnosticScan() }, 500L)
            return
        }
        diagnosticScanQueued = false
        runFullDiagnosticScan()
    }

    private fun runFullDiagnosticScan() {
        status.text = "جارٍ فحص أنظمة OBD-II..."
        Thread {
                    try {
                        val readiness = runCatching { sendCommand("0101") }.getOrElse { "غير متاح: ${it.message}" }
                        val stored = runCatching { sendCommand("03") }.getOrElse { "خطأ: ${it.message}" }
                        val pending = runCatching { sendCommand("07") }.getOrElse { "خطأ: ${it.message}" }
                        val permanent = runCatching { sendCommand("0A") }.getOrElse { "خطأ: ${it.message}" }
                        // Capture standard freeze-frame and onboard-monitor replies as raw ECU data.
                        // Their availability and decoding vary by ECU; do not infer a result from unsupported replies.
                        val freezeFrame = runCatching { sendCommand("0202") }.getOrElse { "غير مدعوم: ${it.message}" }
                        val onboardMonitor = runCatching { sendCommand("0600") }.getOrElse { "غير مدعوم: ${it.message}" }
                        // Mode 09 PID 02: VIN. PID A6 is an optional odometer PID on supporting ECUs.
                        val vinResponse = runCatching { sendCommand("0902") }.getOrElse { "غير مدعوم: ${it.message}" }
                        val odometerResponse = runCatching { sendCommand("09A6") }.getOrElse { "غير مدعوم: ${it.message}" }
                        val detectedVin = parseVin(vinResponse)
                        val detectedOdometer = parseMode09Odometer(odometerResponse)
                        val storedCodes = decodeCodes(stored, "43")
                        val pendingCodes = decodeCodes(pending, "47")
                        val permanentCodes = decodeCodes(permanent, "4A")
                        val allCodes = (storedCodes + pendingCodes + permanentCodes).distinct()
                        if (detectedVin != null) vehicleVin = detectedVin
                        if (detectedOdometer != null) vehicleOdometerKm = detectedOdometer
                        val report = buildString {
                            appendLine("رقم الشاصي VIN: ${vehicleVin ?: "غير متاح — أدخله يدوياً إذا لم تدعمه السيارة"}")
                            appendLine("عداد المسافة: ${vehicleOdometerKm?.let { "$it km" } ?: "غير مدعوم من وحدة التحكم"}")
                            appendLine("اكتمل فحص OBD-II العام")
                            appendLine("حالة مراقبة الانبعاثات (Mode 01): $readiness")
                            appendLine("بيانات إطار التجميد (Mode 02 PID 02): $freezeFrame")
                            appendLine("نتائج مراقبة الأنظمة (Mode 06): $onboardMonitor")
                            appendLine("ملاحظة: بيانات Mode 02 وMode 06 معروضة كما وردت من وحدة التحكم؛ قد لا يدعمها المحول أو السيارة، ولم تُفسّر إلى نتائج قطعية.")
                            appendLine()
                            appendLine("الأعطال المخزنة:")
                            appendLine(if (storedCodes.isEmpty()) "لا توجد أكواد مستلمة أو أن الوحدة لا تدعم الطلب." else storedCodes.joinToString("\n") { "$it — ${describeCode(it)}" })
                            appendLine()
                            appendLine("الأعطال المعلقة:")
                            appendLine(if (pendingCodes.isEmpty()) "لا توجد أكواد مستلمة أو أن الوحدة لا تدعم الطلب." else pendingCodes.joinToString("\n") { "$it — ${describeCode(it)}" })
                            appendLine()
                            appendLine("الأعطال الدائمة:")
                            appendLine(if (permanentCodes.isEmpty()) "لا توجد أكواد مستلمة أو أن الوحدة لا تدعم الطلب." else permanentCodes.joinToString("\n") { "$it — ${describeCode(it)}" })
                            appendLine()
                            appendLine("إجمالي الأكواد الفريدة: ${allCodes.size}")
                            appendLine("ملاحظة: هذا فحص OBD-II العام لوحدة مجموعة الحركة/الانبعاثات، وليس فحصاً شاملاً لكل وحدات ABS والوسائد الهوائية والقير والهيكل.")
                        }
                        runOnUiThread {
                            status.text = "اكتمل فحص OBD-II"
                            showResult(report)
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            status.text = "تعذر إكمال الفحص"
                            showResult("حدث خطأ أثناء الفحص: ${e.message ?: "Communication error"}")
                        }
                    } finally {
                        readInProgress.set(false)
                        runOnUiThread { if (isConnected()) startAutoRefresh() }
                    }
        
        }.start()
    }

    private fun runObdFeature(title: String, command: String) {
        if (!isConnected()) {
            showResult(if (isArabicUi) "اتصل بمحول OBD2 أولاً لتشغيل $title" else "Connect an OBD2 adapter first to run $title")
            return
        }
        execute(command) { response ->
            val clean = response.replace(Regex("\\s+"), " ").trim()
            showResult("$title\\n$clean")
        }
    }

    private fun decodeCodes(response: String, marker: String): List<String> =
        ObdProtocol.decodeDtc(response, marker)

    private fun describeCode(code: String): String =
        dtcDatabase.describe(code, isArabicUi) ?: DtcDecoder.describeArabic(code)

    private fun parseVin(response: String): String? = ObdProtocol.parseVin(response)

    private fun parseMode09Odometer(response: String): Long? {
        val clean = response.uppercase().replace(Regex("[^0-9A-F]"), "")
        val index = clean.indexOf("49A6")
        if (index < 0 || clean.length < index + 12) return null
        val hex = clean.substring(index + 4, index + 12)
        val raw = hex.toLongOrNull(16) ?: return null
        // PID A6 commonly reports 0.1 km units where implemented; adapter/ECU support varies.
        return (raw / 10L).takeIf { it in 0..2_000_000L }
    }

    private fun promptForVin() {
        val field = EditText(this).apply {
            hint = "17-character VIN"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setText(vehicleVin.orEmpty())
            filters = arrayOf(android.text.InputFilter.AllCaps(), android.text.InputFilter.LengthFilter(17))
        }
        AlertDialog.Builder(this)
            .setTitle("إدخال رقم الشاصي VIN")
            .setMessage("أدخل رقم الشاصي المكوّن من 17 خانة. سيتم حفظه داخل تقرير الفحص.")
            .setView(field)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حفظ") { _, _ ->
                val vin = field.text.toString().trim().uppercase()
                if (vin.length != 17 || !vin.matches(Regex("[A-HJ-NPR-Z0-9]{17}"))) {
                    showResult("رقم VIN غير صحيح. يجب أن يتكون من 17 خانة دون I أو O أو Q.")
                } else {
                    vehicleVin = vin
                    showResult("تم حفظ رقم الشاصي: $vin")
                }
            }.show()
    }


    private fun showMaintenanceLog() {
        val prefs = getSharedPreferences("autodiag_maintenance", MODE_PRIVATE)
        fun loadEntries(): List<String> = prefs.getString("entries", "").orEmpty()
            .split("\\n").filter { it.isNotBlank() }
        fun display() {
            val entries = loadEntries()
            val body = if (entries.isEmpty()) {
                if (isArabicUi) "لا توجد سجلات صيانة محفوظة." else "No maintenance entries saved."
            } else entries.asReversed().joinToString("\\n\\n")
            AlertDialog.Builder(this)
                .setTitle(if (isArabicUi) "سجل صيانة المركبة" else "Vehicle maintenance log")
                .setMessage(body)
                .setPositiveButton(if (isArabicUi) "إضافة" else "Add") { _, _ ->
                    val field = android.widget.EditText(this).apply {
                        hint = if (isArabicUi) "وصف الصيانة وقراءة العداد بالكيلومتر" else "Service performed and odometer (km)"
                        minLines = 2
                    }
                    AlertDialog.Builder(this)
                        .setTitle(if (isArabicUi) "تفاصيل الصيانة" else "Maintenance details")
                        .setView(field)
                        .setNegativeButton(if (isArabicUi) "إلغاء" else "Cancel", null)
                        .setPositiveButton(if (isArabicUi) "حفظ" else "Save") { _, _ ->
                            val detail = field.text.toString().trim()
                            if (detail.isNotEmpty()) {
                                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                                val updated = (loadEntries() + "$stamp — $detail").takeLast(100)
                                prefs.edit().putString("entries", updated.joinToString("\\n")).apply()
                                display()
                            }
                        }.show()
                }
                .setNegativeButton(if (isArabicUi) "إغلاق" else "Close", null)
                .show()
        }
        display()
    }

    private fun showTripHistory() {
        val prefs = getSharedPreferences("autodiag_trip_history", MODE_PRIVATE)
        val history = prefs.getString("entries", "").orEmpty().split("\\n").filter { it.isNotBlank() }
        val current = buildString {
            append(if (isArabicUi) "الرحلة الحالية" else "Current trip")
            append("\\n")
            append(if (isArabicUi) "المسافة: " else "Distance: ")
            append("%.2f km".format(tripDistanceKm))
            append("\\n")
            append(if (isArabicUi) "الوقود التقديري: " else "Estimated fuel: ")
            append("%.3f L".format(tripFuelLiters))
            append("\\n")
            append(if (isArabicUi) "متوسط الاستهلاك: " else "Average consumption: ")
            append(latestFuelAverageL100?.let { "%.2f L/100km".format(it) }
                ?: if (isArabicUi) "غير متاح بعد" else "Not available yet")
            if (history.isNotEmpty()) {
                append("\\n\\n")
                append(if (isArabicUi) "الرحلات المحفوظة" else "Saved trips")
                append("\\n")
                append(history.asReversed().joinToString("\\n"))
            }
        }
        AlertDialog.Builder(this)
            .setTitle(if (isArabicUi) "سجل الرحلات" else "Trip history")
            .setMessage(current)
            .setPositiveButton(if (isArabicUi) "حفظ الرحلة الحالية" else "Save current trip") { _, _ ->
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                val record = "$stamp | %.2f km | %.3f L".format(tripDistanceKm, tripFuelLiters)
                val updated = (history + record).takeLast(50)
                prefs.edit().putString("entries", updated.joinToString("\\n")).apply()
                showResult(if (isArabicUi) "تم حفظ ملخص الرحلة على الجهاز." else "Trip summary saved on this device.")
            }
            .setNegativeButton(if (isArabicUi) "إغلاق" else "Close", null)
            .show()
    }

    private fun showDataLabInfo() {
        AlertDialog.Builder(this)
            .setTitle(if (isArabicUi) "مختبر البيانات" else "Data lab")
            .setMessage(if (isArabicUi)
                "يمكنك تصدير تقارير PDF وCSV ومراجعة القراءات المتاحة. لا تُعرض بيانات ECU الموسعة إلا عند دعم السيارة والمحول وتعريف البروتوكول المناسب."
                else "Export PDF and CSV reports and review available readings. Extended ECU data is shown only when the vehicle, adapter and protocol definition support it.")
            .setPositiveButton(if (isArabicUi) "حسناً" else "OK", null)
            .show()
    }

    private fun resetTripData() {
        AlertDialog.Builder(this)
            .setTitle("تصفير بيانات الرحلة")
            .setMessage("سيتم تصفير الوقود والمسافة ومتوسط الاستهلاك المحسوب لهذه الرحلة فقط. هل تريد المتابعة؟")
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("تصفير") { _, _ ->
                tripFuelLiters = 0.0
                tripDistanceKm = 0.0
                lastFuelSampleMs = 0L
                latestFuelRateLph = null
                latestFuelInstantL100 = null
                latestFuelAverageL100 = null
                updateSensor(11, "—", "unavailable")
                updateSensor(12, "تبدأ بعد تجميع بيانات القيادة", "unavailable")
                showResult("تم تصفير بيانات الرحلة. سيبدأ احتساب المتوسط من القراءات القادمة.")
            }.show()
    }

    private fun exportCsvReport() {
        try {
            fun csv(value: String): String = "\"" + value.replace("\"", "\"\"")
                .replace("\r", " ").replace("\n", " ") + "\""
            val timestamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date())
            val rows = mutableListOf(
                listOf("AutoDiag Pro", "Vehicle Diagnostic Report"),
                listOf("Date", timestamp),
                listOf("VIN", vehicleVin ?: "غير متاح"),
                listOf("Odometer km", vehicleOdometerKm?.toString() ?: "غير مدعوم"),
                listOf("Diagnostic snapshot", latestDiagnosticSnapshot),
                listOf("Latest log", results.text?.toString()?.trim().orEmpty().ifBlank { "لا توجد رسائل بعد" })
            )
            val csvText = "\uFEFF" + rows.joinToString("\r\n") { row -> row.joinToString(",") { csv(it) } }
            val fileName = "AutoDiag-Pro-Report-${System.currentTimeMillis()}.csv"
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw java.io.IOException("تعذر إنشاء ملف CSV")
                contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(csvText) }
                    ?: throw java.io.IOException("تعذر حفظ ملف CSV")
                showResult("تم حفظ ملف CSV في مجلد التنزيلات.")
            } else {
                val file = java.io.File(getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), fileName)
                file.parentFile?.mkdirs()
                file.writeText(csvText, Charsets.UTF_8)
                showResult("تم إنشاء ملف CSV: ${file.absolutePath}")
            }
        } catch (e: Exception) {
            showResult("تعذر تصدير CSV: ${e.message}")
        }
    }

    private fun exportPdfReport() {
        val pdf = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
            val page = pdf.startPage(pageInfo)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; textSize = 12f
            }
            val canvas = page.canvas
            var y = 48f
            paint.textSize = 19f; paint.isFakeBoldText = true
            canvas.drawText("AutoDiag Pro - Vehicle Diagnostic Report", 36f, y, paint)
            paint.textSize = 11f; paint.isFakeBoldText = false; y += 28f
            canvas.drawText("VIN: ${vehicleVin ?: "Not available"}", 36f, y, paint); y += 18f
            canvas.drawText("Odometer: ${vehicleOdometerKm?.let { "$it km" } ?: "Not supported"}", 36f, y, paint); y += 24f
            val body = (latestDiagnosticSnapshot + "\n\n" + results.text?.toString().orEmpty())
            val reportPaint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 11f
            }
            val reportLayout = android.text.StaticLayout.Builder
                .obtain(body, 0, body.length, reportPaint, 523)
                .setAlignment(android.text.Layout.Alignment.ALIGN_NORMAL)
                .setTextDirection(android.text.TextDirectionHeuristics.FIRSTSTRONG_RTL)
                .setIncludePad(false)
                .build()
            canvas.save()
            canvas.translate(36f, y)
            canvas.clipRect(0f, 0f, 523f, 700f)
            reportLayout.draw(canvas)
            canvas.restore()
            pdf.finishPage(page)
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "AutoDiag-Pro-Report-${System.currentTimeMillis()}.pdf")
                    put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw java.io.IOException("تعذر إنشاء ملف التقرير")
                contentResolver.openOutputStream(uri)?.use { pdf.writeTo(it) }
                    ?: throw java.io.IOException("تعذر حفظ ملف PDF")
                showResult("تم حفظ تقرير PDF في مجلد التنزيلات: $uri")
            } else {
                val file = java.io.File(getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "AutoDiag-Pro-Report.pdf")
                file.parentFile?.mkdirs(); FileOutputStream(file).use { pdf.writeTo(it) }
                showResult("تم إنشاء التقرير: ${file.absolutePath}")
            }
        } catch (e: Exception) {
            showResult("تعذر إنشاء PDF: ${e.message}")
        } finally { pdf.close() }
    }

    private fun readLiveData() {
        if (!isConnected()) { showResult("يرجى الاتصال بجهاز OBD2 أولاً"); return }
        if (!readInProgress.compareAndSet(false, true)) return
        status.text = "جار تحديث الحساسات تلقائياً..."
        Thread {
            try {
                // Query every PID independently. Many vehicles do not implement every
                // optional PID; one timeout/unsupported sensor must never cancel the entire
                // live-data cycle or leave every gauge blank.
                if (!ecuResponding) {
                    val probe = sendCommand("0100", 8000L).replace(" ", "")
                    ecuResponding = probe.contains("4100")
                    if (!ecuResponding) throw java.io.IOException("محول OBD2 متصل، لكن لا توجد استجابة من كمبيوتر السيارة ECU")
                }
                fun queryPid(command: String): String? =
                    runCatching { sendCommand(command, 1800L) }.getOrNull()
                val rpm = queryPid("010C")
                val speed = queryPid("010D")
                val coolant = queryPid("0105")
                val throttle = queryPid("0111")
                val intake = queryPid("010F")
                val maf = queryPid("0110")
                val map = queryPid("010B")
                val voltage = queryPid("0142")
                val stft = queryPid("0106")
                val ltft = queryPid("0107")
                val o2 = queryPid("0114")
                val engineOilTemp = queryPid("015C")
                val fuelLevel = queryPid("012F")
                val fuelPressure = queryPid("010A")
                val rpmValue = decodeNumber(rpm.orEmpty(), "410C")?.let { it / 4 }
                val speedValue = decodeNumber(speed.orEmpty(), "410D")
                val coolantValue = decodeNumber(coolant.orEmpty(), "4105")?.minus(40)
                val throttleValue = decodeNumber(throttle.orEmpty(), "4111")?.let { it * 100f / 255f }
                val intakeValue = decodeNumber(intake.orEmpty(), "410F")?.minus(40)
                val mafValue = decodeNumber(maf.orEmpty(), "4110")?.let { it / 100f }
                val mapValue = decodeNumber(map.orEmpty(), "410B")
                val voltageValue = decodeNumber(voltage.orEmpty(), "4142")?.let { it / 1000f }
                val stftValue = decodeNumber(stft.orEmpty(), "4106")?.let { (it - 128) * 100f / 128f }
                val ltftValue = decodeNumber(ltft.orEmpty(), "4107")?.let { (it - 128) * 100f / 128f }
                val o2Value = decodeNumber(o2.orEmpty(), "4114")?.let { it / 200f }
                // SAE J1979 Mode 01 PID 5C: engine oil temperature in °C = A - 40.
                val engineOilTempValue = decodeNumber(engineOilTemp.orEmpty(), "415C")?.minus(40)
                val fuelLevelValue = decodeNumber(fuelLevel.orEmpty(), "412F")?.let { it * 100f / 255f }
                val fuelPressureValue = decodeNumber(fuelPressure.orEmpty(), "410A")?.let { it * 3 }
                val validPidCount = listOf(
                    rpmValue, speedValue, coolantValue, throttleValue, intakeValue,
                    mafValue, mapValue, voltageValue, stftValue, ltftValue, o2Value,
                    engineOilTempValue, fuelLevelValue, fuelPressureValue
                ).count { it != null }
                runOnUiThread {
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    val mafForFuel = mafValue?.toDouble()
                    val fuelRate = mafForFuel?.let { it * 3600.0 / (14.7 * 745.0) }
                    val instantFuel = if (fuelRate != null && (speedValue ?: 0) > 0) fuelRate * 100.0 / speedValue!!.toDouble() else null
                    if (lastFuelSampleMs > 0L) {
                        val elapsedHours = ((nowMs - lastFuelSampleMs).coerceAtMost(10000L)).toDouble() / 3600000.0
                        if (elapsedHours > 0.0 && fuelRate != null && speedValue != null && speedValue > 0) {
                            tripFuelLiters += fuelRate * elapsedHours
                            tripDistanceKm += speedValue.toDouble() * elapsedHours
                        }
                    }
                    lastFuelSampleMs = nowMs
                    latestFuelRateLph = fuelRate
                    latestFuelInstantL100 = instantFuel
                    latestFuelAverageL100 = if (tripDistanceKm >= 0.1) tripFuelLiters * 100.0 / tripDistanceKm else null
                    liveAlerts.clear()
                    val rpmValid = rpmValue != null && rpmValue in 0..8000
                    val speedValid = speedValue != null && speedValue in 0..240
                    if (rpmValid) rpmGauge.setReading(rpmValue!!.toFloat(), "$rpmValue")
                    else {
                        if (rpmValue == null) rpmGauge.setUnavailable() else rpmGauge.setInvalid("CHECK")
                        if (rpmValue != null) liveAlerts.add("قراءة RPM غير منطقية ($rpmValue)؛ تحقق من اتصال محول OBD2.")
                    }
                    if (speedValid) speedGauge.setReading(speedValue!!.toFloat(), "$speedValue")
                    else {
                        if (speedValue == null) speedGauge.setUnavailable() else speedGauge.setInvalid("CHECK")
                        if (speedValue != null) liveAlerts.add("قراءة السرعة غير منطقية ($speedValue km/h)؛ تحقق من اتصال محول OBD2.")
                    }
                    speedValue?.let { drivingSpeed?.text = it.toString() }
                    rpmValue?.let { drivingRpm?.text = "$it rpm"; drivingRpmGauge?.setValue("$it", it / 8000f) }
                    coolantValue?.let {
                        drivingTemp?.text = "$it °C"; summaryTemp?.text = "$it °C"
                        drivingTempGauge?.setValue("$it °C", it / 120f)
                        homeTempGauge?.setValue("$it °C", it / 120f)
                    }
                    engineOilTempValue?.let {
                        drivingEngineOilTemp?.text = "$it °C"; summaryEngineOilTemp?.text = "$it °C"
                        drivingOilGauge?.setValue("$it °C", it / 150f)
                        homeOilGauge?.setValue("$it °C", it / 150f)
                    } ?: run {
                        drivingEngineOilTemp?.text = "N/A"; summaryEngineOilTemp?.text = "N/A"
                        drivingOilGauge?.setValue("N/A", 0f); homeOilGauge?.setValue("N/A", 0f)
                    }
                    voltageValue?.let {
                        drivingVoltage?.setValue("%.1f V".format(it), (it / 16f).coerceIn(0f, 1f))
                        homeVoltageGauge?.setValue("%.2f V".format(it), (it / 16f).coerceIn(0f, 1f))
                    }
                    throttleValue?.let {
                        summaryThrottle?.text = "%.1f %%".format(it)
                        homeThrottleGauge?.setValue("%.1f %%".format(it), (it / 100f).coerceIn(0f, 1f))
                    }
                    if (throttleValue == null) homeThrottleGauge?.setValue("N/A", 0f)
                    if (coolantValue == null) homeTempGauge?.setValue("N/A", 0f)
                    if (voltageValue == null) homeVoltageGauge?.setValue("N/A", 0f)

                    val coolantState = sensorState(coolantValue?.toFloat(), high = 105f, criticalHigh = 115f)
                    updateSensor(0, coolantValue?.let { "$it °C" } ?: "غير مدعوم", coolantState,
                        if (coolantState == "high") "حرارة المحرك مرتفعة جداً: $coolantValue °C — أوقف السيارة بأمان." else if (coolantState == "warning") "حرارة المحرك مرتفعة: $coolantValue °C" else null)
                    updateSensor(1, throttleValue?.let { "%.1f %%".format(it) } ?: "غير مدعوم",
                        if (throttleValue == null) "unavailable" else "normal")
                    val intakeState = sensorState(intakeValue?.toFloat(), high = 60f, criticalHigh = 80f)
                    updateSensor(2, intakeValue?.let { "$it °C" } ?: "غير مدعوم", intakeState,
                        if (intakeState == "high" || intakeState == "warning") "حرارة هواء السحب مرتفعة: $intakeValue °C" else null)
                    updateSensor(3, mafValue?.let { "%.2f g/s".format(it) } ?: "غير مدعوم",
                        if (mafValue == null) "unavailable" else "normal")
                    updateSensor(4, mapValue?.let { "$it kPa" } ?: "غير مدعوم",
                        if (mapValue == null) "unavailable" else "normal")

                    // PID 01 42 reports control-module voltage, not a complete battery load/health test.
                    // Use different guidance with the engine running.
                    val engineRunning = (rpmValue ?: 0) > 500
                    val batteryState = when {
                        voltageValue == null -> "unavailable"
                        !engineRunning && voltageValue < 11.8f -> "low"
                        !engineRunning && voltageValue < 12.2f -> "warning"
                        else -> "normal"
                    }
                    val batteryAlert = when (batteryState) {
                        "low" -> "جهد البطارية منخفض جداً (%.2f V). اشحنها وافحصها؛ استبدلها إذا فشلت في اختبار الحمل.".format(voltageValue)
                        "warning" -> "جهد البطارية منخفض (%.2f V) والمحرك متوقف. افحصها قريباً وقد تحتاج إلى استبدال.".format(voltageValue)
                        else -> null
                    }
                    updateSensor(5, voltageValue?.let { "%.2f V".format(it) } ?: "غير مدعوم", batteryState, batteryAlert)

                    val alternatorState = when {
                        voltageValue == null -> "unavailable"
                        !engineRunning -> "unavailable"
                        voltageValue < 13.2f -> "low"
                        voltageValue >= 15.0f -> "high"
                        else -> "normal"
                    }
                    val alternatorAlert = when (alternatorState) {
                        "low" -> "جهد الشحن منخفض (%.2f V) أثناء تشغيل المحرك. افحص الدينمو ومنظم الشحن والسير والتوصيلات.".format(voltageValue)
                        "high" -> "جهد الشحن مرتفع (%.2f V). افحص منظم شحن الدينمو فوراً.".format(voltageValue)
                        else -> null
                    }
                    val alternatorDisplay = when {
                        voltageValue == null -> "غير مدعوم"
                        !engineRunning -> "شغّل المحرك للفحص"
                        else -> "%.2f V".format(voltageValue)
                    }
                    updateSensor(10, alternatorDisplay, alternatorState, alternatorAlert)
                    val fuelInstantText = instantFuel?.let { "%.1f L/100km".format(it) } ?: "غير متاح عند التوقف/غياب MAF"
                    val fuelAverageText = latestFuelAverageL100?.let { "%.1f L/100km".format(it) } ?: "تُحسب أثناء القيادة"
                    updateSensor(11, fuelInstantText, if (instantFuel == null) "unavailable" else "normal")
                    updateSensor(12, fuelAverageText, if (latestFuelAverageL100 == null) "unavailable" else "normal")
                    updateSensor(13, fuelLevelValue?.let { "%.1f %%".format(it) } ?: "غير مدعوم", if (fuelLevelValue == null) "unavailable" else "normal")
                    updateSensor(14, fuelPressureValue?.let { "$it kPa" } ?: "غير مدعوم", if (fuelPressureValue == null) "unavailable" else "normal")
                    updateSensor(15, speedValue?.let { "$it km/h" } ?: "غير مدعوم", if (speedValue == null) "unavailable" else "normal")
                    updateSensor(16, rpmValue?.let { "$it rpm" } ?: "غير مدعوم", if (rpmValue == null) "unavailable" else "normal")
                    latestDiagnosticSnapshot = buildString {
                        appendLine("تقرير AutoDiag Pro الشامل")
                        appendLine("عدد القراءات الصالحة المستلمة: $validPidCount من 14")
                        appendLine("السرعة: ${speedValue?.let { "$it km/h" } ?: "غير متاح"}")
                        appendLine("دوران المحرك: ${rpmValue?.let { "$it rpm" } ?: "غير متاح"}")
                        appendLine("حرارة المحرك: ${coolantValue?.let { "$it °C" } ?: "غير متاح"}")
                        appendLine("حرارة زيت المحرك: ${engineOilTempValue?.let { "$it °C" } ?: "غير مدعوم"}")
                        appendLine("تدفق الهواء MAF: ${mafValue?.let { "%.2f g/s".format(it) } ?: "غير مدعوم"}")
                        appendLine("جهد البطارية/الشحن: ${voltageValue?.let { "%.2f V".format(it) } ?: "غير متاح"}")
                        appendLine("نسبة الوقود في الخزان: ${fuelLevelValue?.let { "%.1f %%".format(it) } ?: "غير مدعوم"}")
                        appendLine("ضغط الوقود: ${fuelPressureValue?.let { "$it kPa" } ?: "غير مدعوم"}")
                        appendLine("استهلاك الوقود اللحظي التقديري: ${instantFuel?.let { "%.2f L/100km".format(it) } ?: "غير متاح"}")
                        appendLine("متوسط استهلاك الرحلة التقديري: ${latestFuelAverageL100?.let { "%.2f L/100km".format(it) } ?: "تُجمع البيانات أثناء القيادة"}")
                        appendLine("وقود الرحلة التقديري: %.3f L".format(tripFuelLiters))
                        appendLine("مسافة الرحلة المحسوبة: %.2f km".format(tripDistanceKm))
                        appendLine("التنبيهات الحالية: ${liveAlerts.size}")
                        liveAlerts.forEach { appendLine("• $it") }
                        appendLine("\nملاحظة: تقدير الوقود تقريبي لمحركات البنزين باستخدام MAF وافتراض نسبة هواء/وقود 14.7 وكثافة بنزين 745 g/L؛ قد تختلف الدقة ولا يمثل قياساً مباشراً من خزان الوقود.")
                    }
                    val stftState = sensorState(stftValue, low = -10f, high = 10f)
                    updateSensor(6, stftValue?.let { "%+.1f %%".format(it) } ?: "غير مدعوم", stftState,
                        if (stftState != "normal" && stftState != "unavailable") "تصحيح الوقود القصير خارج النطاق الإرشادي: %.1f %%".format(stftValue) else null)
                    val ltftState = sensorState(ltftValue, low = -10f, high = 10f)
                    updateSensor(7, ltftValue?.let { "%+.1f %%".format(it) } ?: "غير مدعوم", ltftState,
                        if (ltftState != "normal" && ltftState != "unavailable") "تصحيح الوقود الطويل خارج النطاق الإرشادي: %.1f %%".format(ltftValue) else null)
                    updateSensor(8, o2Value?.let { "%.3f V".format(it) } ?: "غير مدعوم",
                        if (o2Value == null) "unavailable" else "normal")
                    val transmissionState = sensorState(engineOilTempValue?.toFloat(), high = 120f, criticalHigh = 130f)
                    updateSensor(9, engineOilTempValue?.let { "$it °C" } ?: "غير مدعوم", transmissionState,
                        if (transmissionState == "high") "درجة حرارة زيت المحرك مرتفعة جداً: $engineOilTempValue °C — أوقف السيارة بأمان وافحص النظام." else if (transmissionState == "warning") "درجة حرارة زيت المحرك مرتفعة: $engineOilTempValue °C — راجع مواصفات الشركة المصنعة." else null)

                    refreshAlertSummary()
                    playAlertToneIfNeeded()
                    drivingAlert?.apply {
                        val critical = liveAlerts.firstOrNull { it.contains("مرتفعة جداً") }
                        text = critical ?: if (liveAlerts.isEmpty()) "القراءات ضمن الحدود الإرشادية" else "يوجد تنبيه يحتاج إلى فحص بعد التوقف"
                        setTextColor(if (critical != null) Color.rgb(255, 115, 105) else if (liveAlerts.isEmpty()) Color.rgb(100, 210, 160) else Color.rgb(235, 180, 95))
                    }
                    val updatedAt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
                    if (validPidCount == 0) {
                        status.text = "المحول متصل — لا توجد استجابة من ECU"
                        lastUpdatedLabel?.text = "لم تصل قراءات من كمبيوتر السيارة"
                        showResult("تم الاتصال بالمحول، لكن لم تصل أي قراءة صالحة من كمبيوتر السيارة ECU. تحقق من تشغيل السويتش على ON أو تشغيل المحرك، وتوافق المحول مع OBD-II، ومنفذ الاتصال. لم يتم إنشاء نتائج فحص وهمية.")
                    } else {
                        status.text = "متصل | تحديث تلقائي"
                        lastUpdatedLabel?.text = "● تم استلام $validPidCount قراءة · آخر تحديث: $updatedAt"
                        showResult(if (liveAlerts.isEmpty()) "اكتملت القراءة: $validPidCount قراءة صالحة. لا توجد تنبيهات ضمن حدود المراقبة العامة." else "اكتملت القراءة: $validPidCount قراءة صالحة مع ${liveAlerts.size} تنبيه/تنبيهات. راجع لوحة التنبيهات.")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "تعذر تحديث البيانات"; showResult(e.message ?: "Sensor read error") }
            } finally {
                readInProgress.set(false)
                if (autoRefreshEnabled) {
                    refreshHandler.removeCallbacks(autoRefreshTask)
                    refreshHandler.postDelayed(autoRefreshTask, 3000L)
                }
            }
        }.start()
    }
    private fun decodeNumber(response: String, marker: String): Int? =
        ObdProtocol.decodeMode01(response, marker)

    private fun shareReport() {
        val report = results.text?.toString()?.trim().orEmpty()
        if (report.isEmpty()) {
            showResult("لا توجد نتائج لمشاركتها")
            return
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "AutoDiag Pro - Diagnostic Report")
            putExtra(Intent.EXTRA_TEXT, "AutoDiag Pro\n\n$latestDiagnosticSnapshot\n\nآخر رسالة تشخيصية:\n$report\n\nملاحظة: تقرير أولي، ويجب تأكيد النتائج بأداة فحص معتمدة.")
        }
        startActivity(Intent.createChooser(shareIntent, "مشاركة تقرير الفحص"))
    }

    private fun showResult(message: String) { results.text = localizeStatus(message) }

    private fun localizeStatus(message: String): String {
        val parts = message.split(" | ", " / ")
        if (parts.size > 1) {
            val arabic = parts.firstOrNull { part -> part.any { it.code in 0x0600..0x06FF } }
            val english = parts.firstOrNull { part -> part.any { it in 'A'..'Z' || it in 'a'..'z' } }
            if (isArabicUi && arabic != null) return arabic.trim()
            if (!isArabicUi && english != null) return english.trim()
        }
        return localizedLabel(message)
    }

    @Deprecated("Deprecated in Android API; retained for devices using the legacy back callback")
    override fun onBackPressed() {
        AlertDialog.Builder(this)
            .setTitle(if (isArabicUi) "الخروج من AutoDiag Pro" else "Exit AutoDiag Pro")
            .setMessage(if (isArabicUi) "سيتم إيقاف التحديثات وقطع اتصال محول OBD2 قبل الخروج. هل تريد المتابعة؟" else "Live updates will stop and the OBD2 adapter will disconnect before exit. Continue?")
            .setNegativeButton(if (isArabicUi) "البقاء" else "Stay", null)
            .setPositiveButton(if (isArabicUi) "خروج" else "Exit") { _, _ ->
                closeConnections()
                finish()
            }
            .show()
    }

    override fun onDestroy() {
        stopAutoRefresh()
        closeConnections()
        toneGenerator?.release()
        toneGenerator = null
        super.onDestroy()
    }
}

private class DashboardGauge(context: android.content.Context, private val unit: String, private val maximum: Float, private val accent: Int) : View(context) {
    private val ringTrack = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(73, 82, 94); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val ringProgress = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(28, 50, 68) }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(111, 122, 135); strokeWidth = 1.6f; strokeCap = Paint.Cap.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(75, 99, 116); textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    // Larger, clean regular-weight numerals for readability without a heavy/bold appearance.
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(244, 246, 249); textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    }
    private val scalePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(180, 188, 198); textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    }
    private var value = 0f
    private var valueLabel = "—"
    private var alertState = false
    private var invalidState = false
    private val alertColor = Color.rgb(220, 55, 55)

    fun setReading(next: Float, label: String) {
        value = next.coerceIn(0f, maximum)
        valueLabel = label
        alertState = false
        invalidState = false
        invalidate()
    }

    fun setInvalid(label: String) {
        valueLabel = label
        alertState = true
        invalidState = true
        invalidate()
    }

    fun setUnavailable() {
        valueLabel = "N/A"
        alertState = false
        invalidState = true
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = minOf(width, height).toFloat()
        if (side <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val radius = side * 0.435f
        val stroke = (side * 0.058f).coerceIn(7f, 12f)
        val bounds = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        val activeColor = if (alertState) alertColor else accent

        canvas.drawCircle(cx, cy, radius - stroke * 0.55f, facePaint)
        ringTrack.strokeWidth = stroke
        ringProgress.strokeWidth = stroke
        ringProgress.color = activeColor
        canvas.drawArc(bounds, 135f, 270f, false, ringTrack)
        // Fine scale marks make the circular readout easier to interpret at a glance.
        for (tick in 0..20) {
            val angle = Math.toRadians((135.0 + tick * 13.5))
            val outer = radius - stroke * 1.18f
            val inner = radius - stroke * (if (tick % 5 == 0) 2.05f else 1.65f)
            val x1 = cx + kotlin.math.cos(angle).toFloat() * inner
            val y1 = cy + kotlin.math.sin(angle).toFloat() * inner
            val x2 = cx + kotlin.math.cos(angle).toFloat() * outer
            val y2 = cy + kotlin.math.sin(angle).toFloat() * outer
            canvas.drawLine(x1, y1, x2, y2, tickPaint)
            if (tick % 5 == 0) {
                scalePaint.textSize = (side * 0.060f).coerceIn(9f, 11f)
                val labelRadius = radius - stroke * 2.75f
                val lx = cx + kotlin.math.cos(angle).toFloat() * labelRadius
                val ly = cy + kotlin.math.sin(angle).toFloat() * labelRadius + scalePaint.textSize * 0.34f
                val scaleValue = (maximum * tick / 20f).toInt()
                val scaleLabel = if (unit.equals("km/h", true)) scaleValue.toString() else (scaleValue / 1000).toString()
                canvas.drawText(scaleLabel, lx, ly, scalePaint)
            }
        }
        val ratio = (value / maximum).coerceIn(0f, 1f)
        if (!invalidState && ratio > 0f) canvas.drawArc(bounds, 135f, 270f * ratio, false, ringProgress)

        labelPaint.textSize = (side * 0.082f).coerceIn(11f, 15f)
        valuePaint.textSize = (side * 0.275f).coerceIn(38f, 56f)
        valuePaint.color = if (alertState) alertColor else Color.rgb(244, 246, 249)
        unitPaint.color = activeColor
        unitPaint.textSize = (side * 0.075f).coerceIn(10f, 13f)
        canvas.drawText(if (unit.equals("km/h", true)) "SPEED" else "ENGINE RPM", cx, cy - side * 0.19f, labelPaint)

        val available = side * 0.76f
        while (valuePaint.measureText(valueLabel) > available && valuePaint.textSize > 22f) {
            valuePaint.textSize -= 1f
        }
        canvas.drawText(valueLabel, cx, cy + side * 0.055f, valuePaint)
        canvas.drawText(if (unit.equals("km/h", true)) "KM/H" else "RPM", cx, cy + side * 0.20f, unitPaint)
    }
}

private class CompactMetricGauge(
    context: android.content.Context,
    private val label: String,
    initialValue: String,
    accent: Int
) : View(context) {
    private val baseAccentColor = accent
    private var accentColor = accent
    private val face = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bezel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val innerBezel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(73, 83, 94) }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Color.rgb(48, 55, 64) }
    private val progress = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val ticks = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(196, 207, 219); textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
        setShadowLayer(3f, 0f, 1f, Color.argb(110, 0, 0, 0))
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(135, 151, 168); textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    }
    private var valueText = initialValue
    private var ratio = 0f
    private var unavailable = true

    fun setValue(value: String, fraction: Float) {
        valueText = value
        ratio = fraction.coerceIn(0f, 1f)
        unavailable = value.contains("--") || value.equals("N/A", true)
        invalidate()
    }

    fun setStatus(value: String, state: String) {
        valueText = value
        unavailable = state == "unavailable" || value.contains("--") || value.equals("N/A", true)
        accentColor = when (state) {
            "high" -> Color.rgb(255, 76, 88)
            "low", "warning" -> Color.rgb(255, 177, 61)
            "normal" -> baseAccentColor
            else -> Color.rgb(112, 139, 164)
        }
        val numeric = Regex("-?\\d+(?:\\.\\d+)?").find(value)?.value?.toFloatOrNull()
        ratio = if (numeric == null) 0f else (kotlin.math.abs(numeric) / 100f).coerceIn(0.08f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = minOf(width, height).toFloat()
        if (side < 24f) return
        val cx = width / 2f
        val cy = height / 2f
        val radius = side * 0.455f
        val ringWidth = (side * 0.075f).coerceIn(4f, 7f)
        val arcRadius = radius - ringWidth * 0.75f
        val arcBounds = RectF(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius)
        val tint = if (unavailable) Color.rgb(105, 126, 145) else accentColor

        // Layered metallic bezel and deep graphite instrument face.
        bezel.strokeWidth = (side * 0.026f).coerceAtLeast(1.4f)
        bezel.color = Color.rgb(156, 169, 181)
        canvas.drawCircle(cx, cy, radius, bezel)
        face.shader = android.graphics.RadialGradient(
            cx - radius * 0.22f, cy - radius * 0.28f, radius * 1.5f,
            intArrayOf(Color.rgb(48, 57, 68), Color.rgb(20, 25, 32), Color.rgb(12, 16, 22)),
            floatArrayOf(0f, 0.48f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius - ringWidth * 0.48f, face)
        face.shader = null
        innerBezel.strokeWidth = (side * 0.009f).coerceAtLeast(0.8f)
        canvas.drawCircle(cx, cy, radius - ringWidth * 1.08f, innerBezel)

        // Recessed scale with a luminous colored progress sweep.
        track.strokeWidth = ringWidth
        progress.strokeWidth = ringWidth
        canvas.drawArc(arcBounds, 135f, 270f, false, track)
        progress.color = tint
        progress.shader = android.graphics.SweepGradient(
            cx, cy,
            intArrayOf(Color.rgb(50, 205, 225), tint, Color.rgb(100, 232, 183)),
            floatArrayOf(0f, 0.55f, 1f)
        ).also {
            it.setLocalMatrix(android.graphics.Matrix().apply { postRotate(-135f, cx, cy) })
        }
        if (!unavailable && ratio > 0f) canvas.drawArc(arcBounds, 135f, 270f * ratio, false, progress)
        progress.shader = null

        // Fine scale marks, with stronger five-step markers.
        for (i in 0..24) {
            val angle = Math.toRadians(135.0 + i * 270.0 / 24.0)
            val major = i % 4 == 0
            val outerR = radius - ringWidth * 1.55f
            val innerR = outerR - if (major) side * 0.045f else side * 0.022f
            ticks.color = if (major) Color.rgb(205, 216, 226) else Color.rgb(104, 119, 134)
            ticks.strokeWidth = if (major) 1.5f else 0.8f
            canvas.drawLine(
                cx + kotlin.math.cos(angle).toFloat() * innerR,
                cy + kotlin.math.sin(angle).toFloat() * innerR,
                cx + kotlin.math.cos(angle).toFloat() * outerR,
                cy + kotlin.math.sin(angle).toFloat() * outerR,
                ticks
            )
        }

        // Keep Arabic labels and long status messages inside the dial face.
        labelPaint.textSize = (side * 0.115f).coerceIn(11f, 15f)
        while (labelPaint.measureText(label) > side * 0.78f && labelPaint.textSize > 9f) {
            labelPaint.textSize -= 0.5f
        }
        canvas.drawText(label, cx, cy - side * 0.17f, labelPaint)
        valuePaint.textSize = (side * 0.30f).coerceIn(25f, 38f)
        while (valuePaint.measureText(valueText) > side * 0.82f && valuePaint.textSize > 13f) {
            valuePaint.textSize -= 0.5f
        }
        canvas.drawText(valueText, cx, cy + side * 0.075f, valuePaint)
        unitPaint.textSize = (side * 0.105f).coerceIn(10f, 13f)
        val unit = when {
            valueText.contains("rpm", true) -> "RPM"
            valueText.contains("km/h", true) -> "km/h"
            valueText.contains("°c", true) -> "°C"
            valueText.contains(" V", true) -> "VOLTS"
            valueText.contains("%") -> "PERCENT"
            valueText.contains("g/s", true) -> "g/s"
            valueText.contains("kpa", true) -> "kPa"
            else -> if (unavailable) "NO DATA" else "LIVE"
        }
        canvas.drawText(unit, cx, cy + side * 0.205f, unitPaint)
        val statusDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (unavailable) Color.rgb(112, 124, 140) else tint
            setShadowLayer(side * 0.035f, 0f, 0f, color)
        }
        canvas.drawCircle(cx, cy + side * 0.29f, (side * 0.022f).coerceAtLeast(1.8f), statusDot)
    }
}
