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
    private var isLightTheme = false
    private val adapter by lazy { BluetoothAdapter.getDefaultAdapter() }
    private var socket: BluetoothSocket? = null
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
    private var drivingSpeedDial: DashboardGauge? = null
    private var drivingRpmDial: DashboardGauge? = null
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
        val vehicleData = getSharedPreferences("autodiag_vehicle_data", MODE_PRIVATE)
        tripFuelLiters = vehicleData.getString("trip_fuel_liters", "0")?.toDoubleOrNull() ?: 0.0
        tripDistanceKm = vehicleData.getString("trip_distance_km", "0")?.toDoubleOrNull() ?: 0.0
        vehicleVin = vehicleData.getString("vehicle_vin", null)
        vehicleOdometerKm = vehicleData.getLong("vehicle_odometer_km", -1L).takeIf { it >= 0L }
        latestDiagnosticSnapshot = vehicleData.getString("latest_diagnostic_snapshot", "لم يتم إجراء فحص بعد.") ?: "لم يتم إجراء فحص بعد."
        latestFuelAverageL100 = if (tripDistanceKm >= 0.1) tripFuelLiters * 100.0 / tripDistanceKm else null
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
        // Dark metallic dashboard palette with orange highlights, matching the supplied visual reference.
        val navy = if (isLightTheme) Color.rgb(241, 245, 249) else Color.rgb(10, 14, 20)
        val card = if (isLightTheme) Color.rgb(255, 255, 255) else Color.rgb(27, 32, 40)
        val primaryText = if (isLightTheme) Color.rgb(24, 34, 48) else Color.rgb(242, 245, 249)
        val secondaryText = if (isLightTheme) Color.rgb(76, 91, 108) else Color.rgb(176, 191, 207)
        val cyan = Color.rgb(235, 126, 35)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(navy) }
        val scroll = ScrollView(this).apply { clipToPadding = true; isFillViewport = false; setPadding(0, 0, 0, dp(36)) }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(20), dp(18), dp(24)) }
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
                text = if (isArabicUi) "تشخيص المركبات الذكي  ·  v1.3.1" else "SMART VEHICLE DIAGNOSTICS  ·  v1.3.1"
                textSize = 9f; letterSpacing = 0.08f
                setTextColor(if (isLightTheme) Color.rgb(76, 91, 108) else Color.rgb(151, 163, 178))
            })
        }
        brandHeader.addView(brandText, LinearLayout.LayoutParams(0, -2, 1f))
        brandHeader.addView(TextView(this).apply {
            text = "● LIVE"; textSize = 10f; gravity = Gravity.CENTER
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
                setPadding(dp(5), dp(12), dp(5), dp(10))
                background = rounded(if (isLightTheme) Color.WHITE else Color.rgb(25, 33, 43), dp(16), if (isLightTheme) Color.rgb(205, 215, 226) else Color.rgb(66, 82, 99), dp(1))
                addView(TextView(this@MainActivity).apply {
                    text = symbol; textSize = 29f; gravity = Gravity.CENTER
                    setTextColor(Color.rgb(66, 190, 218))
                    includeFontPadding = false
                }, LinearLayout.LayoutParams(-1, dp(42)))
                addView(TextView(this@MainActivity).apply {
                    text = label; textSize = 12f; gravity = Gravity.CENTER
                    setTextColor(if (isLightTheme) Color.rgb(24, 34, 48) else Color.rgb(225, 231, 238))
                    maxLines = 2
                }, LinearLayout.LayoutParams(-1, dp(38)))
                contentDescription = label
                setOnClickListener { action() }
            }
        fun addFeatureRow(items: List<Triple<String, String, () -> Unit>>) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            items.forEachIndexed { index, item ->
                row.addView(featureTile(item.first, item.second, item.third),
                    LinearLayout.LayoutParams(0, dp(98), 1f).apply {
                        if (index > 0) marginStart = dp(7)
                    })
            }
            featureGrid.addView(row)
        }
        addFeatureRow(listOf(
            Triple("◉", if (isArabicUi) "لوحة القيادة" else "Dashboard", { createDrivingScreen() }),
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
        addFeatureRow(listOf(
            Triple("⚒", if (isArabicUi) "سجل الصيانة" else "Maintenance", { showMaintenanceLog() }),
            Triple("◷", if (isArabicUi) "سجل الرحلات" else "Trip history", { showTripHistory() }),
            Triple("▦", if (isArabicUi) "مختبر البيانات" else "Data lab", { showDataLabInfo() })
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
        page.addView(sectionTitle(if (isArabicUi) "مؤشرات الأداء الرئيسية" else "KEY PERFORMANCE INDICATORS"))
        // Keep the existing diagnostic gauge models initialized for live OBD updates.
        rpmGauge = DashboardGauge(this, "RPM ×1000", 8000f, Color.rgb(235, 126, 35))
        speedGauge = DashboardGauge(this, "km/h", 240f, Color.rgb(65, 190, 225))
        // Compact four-dial cockpit requested for the MAIN dashboard (not only Simple Drive).
        val homeGaugePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(7), dp(5), dp(7))
            background = rounded(if (isLightTheme) Color.rgb(255, 255, 255) else Color.rgb(22, 28, 36), dp(18), if (isLightTheme) Color.rgb(205, 215, 226) else Color.rgb(82, 94, 108), dp(1))
        }
        homeThrottleGauge = CompactMetricGauge(this, if (isArabicUi) "دواسة الوقود" else "THROTTLE", "-- %", Color.rgb(65, 190, 225))
        homeTempGauge = CompactMetricGauge(this, if (isArabicUi) "حرارة المحرك" else "ENGINE TEMP", "-- °C", Color.rgb(65, 210, 165))
        homeOilGauge = CompactMetricGauge(this, if (isArabicUi) "حرارة الزيت" else "OIL TEMP", "-- °C", Color.rgb(245, 190, 85))
        homeVoltageGauge = CompactMetricGauge(this, if (isArabicUi) "جهد البطارية" else "BATTERY", "-- V", Color.rgb(160, 145, 235))
        // Two-by-two cockpit layout: larger circular dials with readable live values.
        val homeGaugeRows = listOf(
            listOf(homeThrottleGauge!!, homeTempGauge!!),
            listOf(homeOilGauge!!, homeVoltageGauge!!)
        )
        homeGaugeRows.forEach { gauges ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            gauges.forEachIndexed { index, gauge ->
                row.addView(gauge, LinearLayout.LayoutParams(0, dp(142), 1f).apply {
                    if (index == 0) marginEnd = dp(5) else marginStart = dp(5)
                })
            }
            homeGaugePanel.addView(row, LinearLayout.LayoutParams(-1, dp(142)))
        }
        page.addView(homeGaugePanel)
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
        page.addView(sectionTitle(if (isArabicUi) "البيانات الحية" else "LIVE DATA"))
        sensorPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, dp(16), Color.rgb(72, 81, 92), dp(1))
            setPadding(dp(10), dp(10), dp(10), dp(5))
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
            sensorLine("فحص الدينمو والشحن", "ALTERNATOR CHARGING VOLTAGE", "شغّل المحرك للفحص"),
            sensorLine("استهلاك الوقود اللحظي", "ESTIMATED INSTANT FUEL · L/100 KM", "--"),
            sensorLine("متوسط استهلاك الرحلة", "TRIP FUEL AVERAGE · L/100 KM", "--"),
            sensorLine("نسبة الوقود في الخزان", "FUEL TANK LEVEL · PID 2F", "-- %"),
            sensorLine("ضغط الوقود", "FUEL PRESSURE · PID 0A", "-- kPa"),
            sensorLine("حمل المحرك", "ENGINE LOAD · PID 04", "-- %"),
            sensorLine("توقيت الإشعال", "TIMING ADVANCE · PID 0E", "-- °"),
            sensorLine("نسبة صمام EGR", "COMMANDED EGR · PID 2C", "-- %"),
            sensorLine("حرارة الجو الخارجية", "AMBIENT AIR TEMP · PID 46", "-- °C"),
            sensorLine("الضغط الجوي", "BAROMETRIC PRESSURE · PID 33", "-- kPa"),
            sensorLine("مدة تشغيل المحرك", "ENGINE RUN TIME · PID 1F", "-- min")
        )
        fun addSensorGroup(title: String, start: Int, end: Int) {
            sensorPanel.addView(TextView(this).apply {
                text = title
                textSize = 11f
                letterSpacing = 0.08f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(235, 150, 75))
                setPadding(dp(5), dp(12), dp(5), dp(8))
            })
            var index = start
            while (index < end) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                }
                val rowEnd = minOf(index + 2, end)
                while (index < rowEnd) {
                    row.addView(sensorRows[index], LinearLayout.LayoutParams(0, dp(132), 1f).apply {
                        if (index % 2 != 0) marginStart = dp(4)
                        if (index % 2 == 0) marginEnd = dp(4)
                    })
                    index++
                }
                val count = row.childCount
                repeat(2 - count) { row.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f)) }
                sensorPanel.addView(row, LinearLayout.LayoutParams(-1, dp(134)))
            }
        }
        addSensorGroup(if (isArabicUi) "المحرك والأداء" else "ENGINE & PERFORMANCE", 0, 5)
        addSensorGroup(if (isArabicUi) "الكهرباء والشحن" else "ELECTRICAL & CHARGING", 5, 6)
        addSensorGroup(if (isArabicUi) "الوقود والاحتراق" else "FUEL & COMBUSTION", 6, 9)
        addSensorGroup(if (isArabicUi) "الحرارة والأنظمة" else "TEMPERATURE & SYSTEMS", 9, 11)
        addSensorGroup(if (isArabicUi) "استهلاك الوقود والخزان" else "FUEL ECONOMY & TANK", 11, 15)
        addSensorGroup(if (isArabicUi) "أداء المحرك والبيئة" else "ENGINE LOAD & ENVIRONMENT", 15, 21)
        page.addView(sensorPanel)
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
        addButton(reportPage, "إنشاء تقرير PDF  ·  EXPORT PDF", Color.rgb(31, 105, 145)) { exportPdfReport() }
        addButton(reportPage, "تصدير البيانات CSV  ·  EXPORT CSV", Color.rgb(34, 116, 88)) { exportCsvReport() }
        addButton(reportPage, "مشاركة تقرير الفحص  ·  SHARE REPORT", Color.rgb(44, 75, 105)) { shareReport() }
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
        val sensorEnd = page.indexOfChild(sensorPanel) + 1
        while (page.childCount > sensorEnd) {
            val child = page.getChildAt(sensorEnd)
            page.removeViewAt(sensorEnd)
            diagnosticsPage.addView(child)
        }
        // Keep diagnostic feedback on the diagnostics screen, where users trigger commands.
        reportPage.removeView(results)
        diagnosticsPage.addView(sectionTitle(if (isArabicUi) "سجل التشخيص" else "DIAGNOSTIC LOG"))
        diagnosticsPage.addView(results)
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
            text = if (isLightTheme) { if (isArabicUi) "الوضع الفاتح مفعل" else "Light theme is active" }
            else { if (isArabicUi) "الوضع الداكن مفعل" else "Dark theme is active" }
            textSize = 13f; setTextColor(secondaryText)
        })
        settingsPage.addView(appearanceCard)
        settingsPage.addView(Switch(this).apply {
            text = if (isArabicUi) "استخدام الخلفية الفاتحة" else "Use light background"
            textSize = 15f; setTextColor(primaryText); isChecked = isLightTheme
            setPadding(dp(8), dp(12), dp(8), dp(12))
            setOnCheckedChangeListener { _, enabled ->
                getSharedPreferences("autodiag_settings", MODE_PRIVATE).edit().putBoolean("light_theme", enabled).apply()
                isLightTheme = enabled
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
        val settingsScroll = ScrollView(this).apply { visibility = View.GONE; addView(settingsPage) }
        val reportScroll = ScrollView(this).apply { visibility = View.GONE; addView(reportPage) }
        scroll.addView(page)

        // Larger bottom navigation with separate icon and readable label.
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
            listOf("الرئيسية", "الفحص", "التقارير", "الإعدادات")
        else listOf("Home", "Scan", "Reports", "Settings")
        val navSymbols = listOf("⌂", "⌕", "▤", "⚙")
        fun makeNavItem(index: Int): LinearLayout {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(2), dp(5), dp(2), dp(5))
                background = rounded(if (isLightTheme) Color.rgb(220, 228, 237) else Color.rgb(48, 55, 65), dp(12))
                contentDescription = navNames[index]
            }
            val symbol = TextView(this).apply {
                text = navSymbols[index]
                textSize = 22f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(secondaryText)
            }
            val label = TextView(this).apply {
                text = navNames[index]
                textSize = 11f
                gravity = Gravity.CENTER
                maxLines = 1
                includeFontPadding = false
                setTextColor(secondaryText)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            }
            item.addView(symbol, LinearLayout.LayoutParams(-1, dp(27)))
            item.addView(label, LinearLayout.LayoutParams(-1, dp(20)))
            navItems.add(item)
            navIcons.add(symbol)
            navLabels.add(label)
            return item
        }
        for (index in 0..3) {
            navigation.addView(makeNavItem(index), LinearLayout.LayoutParams(0, dp(62), 1f).apply {
                if (index > 0) marginStart = dp(5)
            })
        }
        fun selectTab(selected: Int) {
            scroll.visibility = if (selected == 0) View.VISIBLE else View.GONE
            diagnosticsScroll.visibility = if (selected == 1) View.VISIBLE else View.GONE
            reportScroll.visibility = if (selected == 2) View.VISIBLE else View.GONE
            settingsScroll.visibility = if (selected == 3) View.VISIBLE else View.GONE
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
        navItems.forEachIndexed { index, item -> item.setOnClickListener { selectTab(index) } }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(diagnosticsScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(reportScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(settingsScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val navigationParams = LinearLayout.LayoutParams(-1, dp(82))
        root.addView(navigation, navigationParams)
        // Reserve the system gesture/navigation area outside the bar so its labels remain visible.
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bottomInset = insets.systemWindowInsetBottom.coerceAtLeast(0)
            navigationParams.height = dp(82) + bottomInset
            navigation.layoutParams = navigationParams
            navigation.setPadding(dp(7), dp(7), dp(7), dp(7))
            insets
        }
        setContentView(root)
        root.layoutDirection = if (isArabicUi) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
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

    private fun createDrivingScreen() {
        val backgroundColor = if (isLightTheme) Color.rgb(241, 245, 249) else Color.rgb(8, 10, 14)
        val cardColor = if (isLightTheme) Color.WHITE else Color.rgb(17, 27, 39)
        val primary = if (isLightTheme) Color.rgb(24, 34, 48) else Color.rgb(242, 245, 249)
        val muted = if (isLightTheme) Color.rgb(76, 91, 108) else Color.rgb(151, 169, 186)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(0, 0, 0, dp(18))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setPadding(dp(14), dp(12), dp(14), dp(18))
        }
        content.addView(TextView(this).apply {
            text = if (isArabicUi) "AUTODIAG PRO  ·  لوحة القيادة" else "AUTODIAG PRO  ·  LIVE DASHBOARD"
            textSize = 14f; gravity = Gravity.CENTER; letterSpacing = 0.08f
            setTextColor(Color.rgb(235, 126, 35))
        })
        status = TextView(this).apply {
            text = if (isArabicUi) "● غير متصل" else "● DISCONNECTED"
            textSize = 13f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(190, 72, 67))
            setPadding(0, dp(7), 0, dp(2))
        }
        content.addView(status)
        lastUpdatedLabel = TextView(this).apply {
            text = if (isArabicUi) "التحديث التلقائي: بانتظار الاتصال" else "AUTO REFRESH: WAITING FOR CONNECTION"
            textSize = 10f; gravity = Gravity.CENTER; setTextColor(muted)
            setPadding(0, 0, 0, dp(8))
        }
        content.addView(lastUpdatedLabel)

        val primaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(cardColor, dp(20), if (isLightTheme) Color.rgb(205, 215, 226) else Color.rgb(58, 73, 90), dp(1))
            setPadding(dp(6), dp(10), dp(6), dp(10))
        }
        drivingSpeedDial = DashboardGauge(this, "km/h", 240f, Color.rgb(34, 190, 225))
        drivingRpmDial = DashboardGauge(this, "rpm", 8000f, Color.rgb(235, 126, 35))
        primaryRow.addView(drivingSpeedDial, LinearLayout.LayoutParams(0, dp(174), 1f))
        primaryRow.addView(drivingRpmDial, LinearLayout.LayoutParams(0, dp(174), 1f))
        content.addView(primaryRow, LinearLayout.LayoutParams(-1, dp(194)).apply {
            bottomMargin = dp(10)
        })

        drivingRpmGauge = null
        drivingTempGauge = CompactMetricGauge(this, if (isArabicUi) "حرارة المحرك" else "ENGINE TEMP", "-- °C", Color.rgb(40, 218, 151))
        drivingOilGauge = CompactMetricGauge(this, if (isArabicUi) "حرارة الزيت" else "OIL TEMP", "-- °C", Color.rgb(245, 174, 55))
        drivingVoltage = CompactMetricGauge(this, if (isArabicUi) "جهد البطارية" else "BATTERY VOLTAGE", "-- V", Color.rgb(135, 145, 245))
        drivingEngineOilTemp = null
        val metrics = listOf(drivingTempGauge!!, drivingOilGauge!!, drivingVoltage!!)
        val metricRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        metrics.forEachIndexed { index, gauge ->
            metricRow.addView(gauge, LinearLayout.LayoutParams(0, dp(126), 1f).apply {
                if (index > 0) marginStart = dp(5)
            })
        }
        content.addView(metricRow)

        drivingAlert = TextView(this).apply {
            text = if (isArabicUi) "بانتظار بيانات السيارة" else "WAITING FOR VEHICLE DATA"
            textSize = 11f; gravity = Gravity.CENTER
            setTextColor(muted)
            setPadding(dp(8), dp(10), dp(8), dp(8))
        }
        content.addView(drivingAlert)
        addButton(content, if (isArabicUi) "تحديث القراءات" else "REFRESH READINGS", Color.rgb(27, 92, 125)) { readLiveData() }
        addButton(content, if (isArabicUi) "اتصال بجهاز OBD2" else "CONNECT OBD2", Color.rgb(31, 76, 104)) { chooseConnection() }
        addButton(content, if (isArabicUi) "العودة إلى لوحة الفحص" else "BACK TO HOME", Color.rgb(47, 58, 72)) {
            drivingSpeed = null; drivingSpeedDial = null; drivingRpmDial = null
            drivingRpm = null; drivingTemp = null; drivingEngineOilTemp = null; drivingAlert = null
            drivingVoltage = null; drivingRpmGauge = null; drivingTempGauge = null; drivingOilGauge = null
            createScreen()
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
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
        val button = Button(this).apply {
            text = label; textSize = 13f; isAllCaps = false
            setTextColor(Color.WHITE); background = rounded(color, dp(12))
            setOnClickListener { action() }
        }
        root.addView(button, LinearLayout.LayoutParams(-1, dp(52)).apply {
            topMargin = dp(5); bottomMargin = dp(5)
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
                    sendCommand(it); Thread.sleep(150)
                }
                runOnUiThread {
                    status.text = "متصل عبر Wi-Fi · تحديث تلقائي"
                    startAutoRefresh()
                    showResult("تم الاتصال بمحول OBD2 عبر Wi-Fi: $host:$port")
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
                    status.text = "متصل | تحديث تلقائي"
                    startAutoRefresh()
                    showResult("تم الاتصال بجهاز OBD2 بنجاح. سيبدأ تحديث القراءات تلقائياً.")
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
                        // SAE J1979 supported-PID bitmap discovery (01 00, 20, 40).
                        val supportedPidReplies = listOf("0100", "0120", "0140").map { command ->
                            command to runCatching { sendCommand(command) }.getOrNull()
                        }
                        val supportedPids = supportedPidReplies.flatMap { (command, response) ->
                            response?.let { parseSupportedPidBitmap(it, command.drop(2)) }.orEmpty()
                        }.distinct().sorted()
                        val stored = runCatching { sendCommand("03") }.getOrElse { "خطأ: ${it.message}" }
                        val pending = runCatching { sendCommand("07") }.getOrElse { "خطأ: ${it.message}" }
                        val permanent = runCatching { sendCommand("0A") }.getOrElse { "خطأ: ${it.message}" }
                        // Capture standard freeze-frame and onboard-monitor replies as raw ECU data.
                        // Their availability and decoding vary by ECU; do not infer a result from unsupported replies.
                        val freezeFrame = runCatching { sendCommand("0202") }.getOrElse { "غير مدعوم: ${it.message}" }
                        // Standard Mode 02 freeze-frame PIDs. Each value is decoded only if the ECU returns it.
                        val freezeLoad = runCatching { sendCommand("0204") }.getOrNull()
                        val freezeCoolant = runCatching { sendCommand("0205") }.getOrNull()
                        val freezeRpm = runCatching { sendCommand("020C") }.getOrNull()
                        val freezeSpeed = runCatching { sendCommand("020D") }.getOrNull()
                        val freezeIntake = runCatching { sendCommand("020F") }.getOrNull()
                        val freezeMaf = runCatching { sendCommand("0210") }.getOrNull()
                        val freezeMap = runCatching { sendCommand("020B") }.getOrNull()
                        val onboardMonitor = runCatching { sendCommand("0600") }.getOrElse { "غير مدعوم: ${it.message}" }
                        val freezeFrameSummary = buildList {
                            freezeLoad?.let { decodePositiveNumber(it, "4204")?.let { v -> add("حمل المحرك: %.1f %%".format(v * 100f / 255f)) } }
                            freezeCoolant?.let { decodePositiveNumber(it, "4205")?.let { v -> add("حرارة سائل التبريد: ${v - 40} °C") } }
                            freezeRpm?.let { decodePositiveNumber(it, "420C", 2)?.let { v -> add("سرعة المحرك: %.0f rpm".format(v / 4f)) } }
                            freezeSpeed?.let { decodePositiveNumber(it, "420D")?.let { v -> add("سرعة المركبة: ${v} km/h") } }
                            freezeIntake?.let { decodePositiveNumber(it, "420F")?.let { v -> add("حرارة هواء السحب: ${v - 40} °C") } }
                            freezeMaf?.let { decodePositiveNumber(it, "4210", 2)?.let { v -> add("تدفق الهواء: %.2f g/s".format(v / 100f)) } }
                            freezeMap?.let { decodePositiveNumber(it, "420B")?.let { v -> add("ضغط مجمع السحب: ${v} kPa") } }
                        }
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
                        persistVehicleAndTripState()
                        val report = buildString {
                            appendLine("رقم الشاصي VIN: ${vehicleVin ?: "غير متاح — أدخله يدوياً إذا لم تدعمه السيارة"}")
                            appendLine("عداد المسافة: ${vehicleOdometerKm?.let { "$it km" } ?: "غير مدعوم من وحدة التحكم"}")
                            appendLine("اكتمل فحص OBD-II العام")
                            appendLine("حالة مراقبة الانبعاثات (Mode 01): $readiness")
                            appendLine("PIDs القياسية التي أعلنت وحدة التحكم دعمها: ${if (supportedPids.isEmpty()) "لم يتمكن المحول من تأكيدها" else supportedPids.joinToString(", ") { "%02X".format(it) }}")
                            appendLine("ملاحظة: إعلان الدعم لا يضمن أن كل PID سيعيد قيمة صالحة في كل ظروف التشغيل.")
                            appendLine("بيانات إطار التجميد (Mode 02):")
                            appendLine(if (freezeFrameSummary.isEmpty()) "لا توجد قيم إطار تجميد مفككة؛ قد لا تكون محفوظة أو لا يدعمها ECU." else freezeFrameSummary.joinToString("\\n"))
                            appendLine("استجابة PID 02: $freezeFrame")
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
                            latestDiagnosticSnapshot = report
                            persistVehicleAndTripState()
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

    private fun decodePositiveNumber(response: String, marker: String, byteCount: Int = if (marker.endsWith("0C") || marker.endsWith("10")) 2 else 1): Int? {
        val clean = response.uppercase().replace(Regex("[^0-9A-F]"), "")
        val index = clean.indexOf(marker)
        if (index < 0) return null
        val start = index + marker.length
        val end = start + byteCount * 2
        if (end > clean.length) return null
        return clean.substring(start, end).toLongOrNull(16)?.toInt()
    }

    private fun parseSupportedPidBitmap(response: String, requestedBase: String): List<Int> {
        val clean = response.uppercase().replace(Regex("[^0-9A-F]"), "")
        val marker = "41" + requestedBase.uppercase()
        val index = clean.indexOf(marker)
        if (index < 0) return emptyList()
        val start = index + marker.length
        if (clean.length < start + 8) return emptyList()
        val bitmap = clean.substring(start, start + 8).chunked(2).mapNotNull { it.toIntOrNull(16) }
        if (bitmap.size != 4) return emptyList()
        val base = requestedBase.toIntOrNull(16) ?: return emptyList()
        val result = mutableListOf<Int>()
        bitmap.forEachIndexed { byteIndex, byte ->
            for (bit in 7 downTo 0) {
                if ((byte and (1 shl bit)) != 0) result += base + byteIndex * 8 + (8 - bit)
            }
        }
        return result
    }

    private fun decodeCodes(response: String, marker: String): List<String> =
        ObdProtocol.decodeDtc(response, marker)

    private fun describeCode(code: String): String = DtcDecoder.describeArabic(code)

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

    private fun persistVehicleAndTripState() {
        getSharedPreferences("autodiag_vehicle_data", MODE_PRIVATE).edit()
            .putString("trip_fuel_liters", tripFuelLiters.toString())
            .putString("trip_distance_km", tripDistanceKm.toString())
            .putString("vehicle_vin", vehicleVin)
            .putLong("vehicle_odometer_km", vehicleOdometerKm ?: -1L)
            .putString("latest_diagnostic_snapshot", latestDiagnosticSnapshot)
            .apply()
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
                persistVehicleAndTripState()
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
                listOf("Trip distance km", "%.2f".format(java.util.Locale.US, tripDistanceKm)),
                listOf("Estimated trip fuel L", "%.3f".format(java.util.Locale.US, tripFuelLiters)),
                listOf("Average fuel consumption L/100km", latestFuelAverageL100?.let { "%.2f".format(java.util.Locale.US, it) } ?: "غير متاح"),
                listOf("Current fuel rate L/h", latestFuelRateLph?.let { "%.2f".format(java.util.Locale.US, it) } ?: "غير متاح"),
                listOf("Current fuel consumption L/100km", latestFuelInstantL100?.let { "%.2f".format(java.util.Locale.US, it) } ?: "غير متاح"),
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
            canvas.drawText("Odometer: ${vehicleOdometerKm?.let { "$it km" } ?: "Not supported"}", 36f, y, paint); y += 18f
            canvas.drawText("Trip distance: %.2f km   Estimated fuel: %.3f L".format(java.util.Locale.US, tripDistanceKm, tripFuelLiters), 36f, y, paint); y += 18f
            canvas.drawText("Average consumption: %s L/100km".format(latestFuelAverageL100?.let { "%.2f".format(java.util.Locale.US, it) } ?: "N/A"), 36f, y, paint); y += 22f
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
                val rpm = sendCommand("010C"); val speed = sendCommand("010D"); val coolant = sendCommand("0105")
                val throttle = sendCommand("0111"); val intake = sendCommand("010F"); val maf = sendCommand("0110")
                val map = sendCommand("010B"); val voltage = sendCommand("0142"); val stft = sendCommand("0106")
                val ltft = sendCommand("0107"); val o2 = sendCommand("0114")
                val engineOilTemp = sendCommand("015C")
                // Additional SAE J1979 standard Mode 01 PIDs; unsupported values remain unavailable.
                val engineLoad = runCatching { sendCommand("0104") }.getOrNull()
                val timingAdvance = runCatching { sendCommand("010E") }.getOrNull()
                val commandedEgr = runCatching { sendCommand("012C") }.getOrNull()
                val ambientTemp = runCatching { sendCommand("0146") }.getOrNull()
                val barometricPressure = runCatching { sendCommand("0133") }.getOrNull()
                val engineRunTime = runCatching { sendCommand("011F") }.getOrNull()
                val fuelLevel = runCatching { sendCommand("012F") }.getOrNull()
                val fuelPressure = runCatching { sendCommand("010A") }.getOrNull()
                val rpmValue = decodeNumber(rpm, "410C")?.let { it / 4 }
                val speedValue = decodeNumber(speed, "410D")
                val coolantValue = decodeNumber(coolant, "4105")?.minus(40)
                val throttleValue = decodeNumber(throttle, "4111")?.let { it * 100f / 255f }
                val intakeValue = decodeNumber(intake, "410F")?.minus(40)
                val mafValue = decodeNumber(maf, "4110")?.let { it / 100f }
                val mapValue = decodeNumber(map, "410B")
                val voltageValue = decodeNumber(voltage, "4142")?.let { it / 1000f }
                val stftValue = decodeNumber(stft, "4106")?.let { (it - 128) * 100f / 128f }
                val ltftValue = decodeNumber(ltft, "4107")?.let { (it - 128) * 100f / 128f }
                val o2Value = decodeNumber(o2, "4114")?.let { it / 200f }
                // SAE J1979 Mode 01 PID 5C: engine oil temperature in °C = A - 40.
                val engineOilTempValue = decodeNumber(engineOilTemp, "415C")?.minus(40)
                val engineLoadValue = decodeNumber(engineLoad.orEmpty(), "4104")?.let { it * 100f / 255f }
                val timingAdvanceValue = decodeNumber(timingAdvance.orEmpty(), "410E")?.let { it / 2f - 64f }
                val commandedEgrValue = decodeNumber(commandedEgr.orEmpty(), "412C")?.let { it * 100f / 255f }
                val ambientTempValue = decodeNumber(ambientTemp.orEmpty(), "4146")?.minus(40)
                val barometricPressureValue = decodeNumber(barometricPressure.orEmpty(), "4133")
                val engineRunTimeValue = decodeNumber(engineRunTime.orEmpty(), "411F", 2)
                val fuelLevelValue = decodeNumber(fuelLevel.orEmpty(), "412F")?.let { it * 100f / 255f }
                val fuelPressureValue = decodeNumber(fuelPressure.orEmpty(), "410A")?.let { it * 3 }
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
                    persistVehicleAndTripState()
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
                    speedValue?.let { drivingSpeed?.text = it.toString(); drivingSpeedDial?.setReading(it.toFloat(), "$it") }
                    rpmValue?.let { drivingRpm?.text = "$it rpm"; drivingRpmGauge?.setValue("$it", it / 8000f); drivingRpmDial?.setReading(it.toFloat(), "$it") }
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
                    updateSensor(15, engineLoadValue?.let { "%.1f %%".format(it) } ?: "غير مدعوم", if (engineLoadValue == null) "unavailable" else "normal")
                    updateSensor(16, timingAdvanceValue?.let { "%.1f °".format(it) } ?: "غير مدعوم", if (timingAdvanceValue == null) "unavailable" else "normal")
                    updateSensor(17, commandedEgrValue?.let { "%.1f %%".format(it) } ?: "غير مدعوم", if (commandedEgrValue == null) "unavailable" else "normal")
                    updateSensor(18, ambientTempValue?.let { "$it °C" } ?: "غير مدعوم", if (ambientTempValue == null) "unavailable" else "normal")
                    updateSensor(19, barometricPressureValue?.let { "$it kPa" } ?: "غير مدعوم", if (barometricPressureValue == null) "unavailable" else "normal")
                    updateSensor(20, engineRunTimeValue?.let { "%d min".format(it / 60) } ?: "غير مدعوم", if (engineRunTimeValue == null) "unavailable" else "normal")
                    latestDiagnosticSnapshot = buildString {
                        appendLine("تقرير AutoDiag Pro الشامل")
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
                    status.text = "متصل | تحديث تلقائي"
                    val updatedAt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
                    lastUpdatedLabel?.text = "● تحديث تلقائي نشط · آخر قراءة: $updatedAt"
                    showResult(if (liveAlerts.isEmpty()) "اكتملت القراءة: لا توجد تنبيهات ضمن حدود المراقبة العامة." else "اكتملت القراءة مع ${liveAlerts.size} تنبيه/تنبيهات. راجع لوحة التنبيهات.")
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
    private fun decodeNumber(response: String, marker: String, byteCount: Int = if (marker.endsWith("0C") || marker.endsWith("10") || marker.endsWith("42") || marker.endsWith("1F")) 2 else 1): Int? =
        ObdProtocol.parseMode01(response, marker.substring(2), byteCount)?.raw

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
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(35, 41, 50) }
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
    private var accentColor: Int = accent
    private val face = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(18, 27, 39) }
    private val outer = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(67, 82, 99) }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Color.rgb(51, 65, 81) }
    private val progress = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(126, 145, 163); strokeCap = Paint.Cap.ROUND }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(176, 191, 207); textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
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
            "high" -> Color.rgb(255, 82, 82)
            "low", "warning" -> Color.rgb(255, 174, 55)
            "normal" -> Color.rgb(40, 218, 151)
            else -> Color.rgb(112, 139, 164)
        }
        progress.color = accentColor
        val numeric = Regex("-?\\d+(?:\\.\\d+)?").find(value)?.value?.toFloatOrNull()
        ratio = if (numeric == null) 0f else (kotlin.math.abs(numeric) / 100f).coerceIn(0.06f, 1f)
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = minOf(width, height).toFloat()
        if (side < 20f) return
        val cx = width / 2f
        val cy = height / 2f
        val radius = side * 0.445f
        val stroke = (side * 0.075f).coerceIn(3.5f, 6f)
        val bounds = RectF(cx - radius + stroke, cy - radius + stroke, cx + radius - stroke, cy + radius - stroke)

        // Premium instrument face with a fine outer bezel and a colored live arc.
        canvas.drawCircle(cx, cy, radius, outer.apply { strokeWidth = (side * 0.018f).coerceAtLeast(1f) })
        canvas.drawCircle(cx, cy, radius - stroke * 0.72f, face)
        track.strokeWidth = stroke
        progress.strokeWidth = stroke
        canvas.drawArc(bounds, 135f, 270f, false, track)
        progress.color = if (unavailable) Color.rgb(105, 124, 145) else accentColor
        if (!unavailable && ratio > 0f) canvas.drawArc(bounds, 135f, 270f * ratio, false, progress)

        // Short precision ticks around the dial.
        tick.strokeWidth = (side * 0.012f).coerceAtLeast(1f)
        for (i in 0..12) {
            val angle = Math.toRadians(135.0 + i * (270.0 / 12.0))
            val r1 = radius - stroke * 1.65f
            val r2 = radius - stroke * 1.12f
            canvas.drawLine(
                cx + kotlin.math.cos(angle).toFloat() * r1,
                cy + kotlin.math.sin(angle).toFloat() * r1,
                cx + kotlin.math.cos(angle).toFloat() * r2,
                cy + kotlin.math.sin(angle).toFloat() * r2,
                tick
            )
        }

        // Larger text: the previous 22px cap made readings too small on modern phones.
        labelPaint.textSize = (side * 0.135f).coerceIn(17f, 27f)
        // Prioritize legibility on a phone-mounted dashboard: substantially larger live numerals.
        valuePaint.textSize = (side * 0.34f).coerceIn(38f, 64f)
        val shortLabel = if (label.length > 18) label.take(17) + "…" else label
        canvas.drawText(shortLabel, cx, cy - side * 0.075f, labelPaint)
        while (valuePaint.measureText(valueText) > side * 0.70f && valuePaint.textSize > 11f) valuePaint.textSize -= 0.5f
        canvas.drawText(valueText, cx, cy + side * 0.17f, valuePaint)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (unavailable) Color.rgb(112, 124, 140) else accentColor }
        canvas.drawCircle(cx, cy + side * 0.285f, (side * 0.022f).coerceAtLeast(1.5f), dot)
    }
}
