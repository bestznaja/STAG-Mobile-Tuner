package com.stag.mobiletuner

import android.Manifest
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.stag.mobiletuner.USB_PERMISSION"
        private val KEY_INDICES = intArrayOf(20, 30, 40, 50, 60, 80, 100, 120, 140, 160, 180, 200)
    }

    private lateinit var usbManager: UsbManager
    private var serialPort: UsbSerialPort? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val obdExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isPolling = false

    private val obdHelper = ObdBluetoothHelper()
    @Volatile private var latestStft: Double? = null
    @Volatile private var latestLtft: Double? = null

    private var baseMap = StagProtocol.defaultCurve()
    private var currentMap = StagProtocol.defaultCurve()
    private var baseUstBytes: ByteArray? = null
    private var ledThresholds = intArrayOf(30, 60, 90, 120)
    private var lastTorqueReport: TorqueAnalyzer.AnalysisReport? = null

    private var isRecording = false
    private var recordWriter: FileWriter? = null

    private lateinit var tvStatus: TextView
    private lateinit var tvFuelMode: TextView
    private lateinit var tvPetrolMs: TextView
    private lateinit var tvGasMs: TextView
    private lateinit var tvRpm: TextView
    private lateinit var tvMapBar: TextView
    private lateinit var tvGasPressure: TextView
    private lateinit var tvTemp: TextView
    private lateinit var tvBatt: TextView
    private lateinit var tvObdStft: TextView
    private lateinit var tvObdLtft: TextView
    private lateinit var tvCylDetails: TextView
    private lateinit var btnRecordLog: Button

    private lateinit var chartView: MultiplierChartView
    private lateinit var gridContainer: LinearLayout
    private lateinit var ledGridContainer: LinearLayout
    private lateinit var tvTorqueReport: TextView
    private lateinit var btnApplyTorque: Button
    private lateinit var tvDiagOutput: TextView
    private lateinit var tvLiveGaugeVolt: TextView

    private val valueLabels = mutableMapOf<Int, TextView>()
    private val ledLabels = arrayOfNulls<TextView>(4)

    private val ustPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            val bytes = contentResolver.openInputStream(uri)?.readBytes()
            val map = bytes?.let { StagProtocol.extractMultiplierFromUst(it) }
            if (map != null) {
                baseUstBytes = bytes
                baseMap = map.copyOf()
                currentMap = map.copyOf()
                StagProtocol.extractLedFromUst(bytes)?.let {
                    ledThresholds = it
                    refreshLedLabels()
                }
                chartView.setMaps(baseMap, currentMap)
                refreshGridValues()
                Toast.makeText(this, "โหลดไฟล์ .UST สำเร็จ!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "ไฟล์ .UST ไม่ถูกต้อง", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "เปิดไฟล์ไม่สำเร็จ: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private val ustExporter = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            val base = baseUstBytes
            if (base == null) {
                Toast.makeText(this, "กรุณาเปิดไฟล์ .UST ต้นฉบับก่อนบันทึก", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            val outBytes = StagProtocol.patchUstBytes(base, currentMap, ledThresholds)
            contentResolver.openOutputStream(uri)?.use { it.write(outBytes) }
            Toast.makeText(this, "บันทึกไฟล์ .UST สำเร็จ!", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "บันทึกไม่สำเร็จ: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private val torqueCsvPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            val report = contentResolver.openInputStream(uri)?.use { TorqueAnalyzer.analyzeCsv(it) }
            if (report == null || report.totalRows == 0) {
                tvTorqueReport.text = "ไม่พบข้อมูล STFT ในไฟล์ CSV นี้"
                btnApplyTorque.isEnabled = false
                return@registerForActivityResult
            }
            lastTorqueReport = report
            val sb = StringBuilder()
            sb.append("จำนวนข้อมูล: ${report.totalRows} แถว | รอบสูงสุด: ${report.maxRpm.toInt()} RPM\n")
            sb.append(String.format("ค่าเฉลี่ย Total Trim: %+.2f%%\n\n", report.overallAvgTrim))
            for (b in report.bins) {
                val status = when {
                    b.count == 0 -> "ไม่มีข้อมูล"
                    b.avgTrim > 5.0 -> "บางไป -> แนะนำ +${b.suggestedDeltaByte} คลิก"
                    b.avgTrim < -5.0 -> "หนาไป -> แนะนำ ${b.suggestedDeltaByte} คลิก"
                    else -> "พอดี (±5%)"
                }
                sb.append(String.format("%s (%d แถว)\n  Trim: %+.2f%% | %s\n", b.label, b.count, b.avgTrim, status))
            }
            tvTorqueReport.text = sb.toString()
            btnApplyTorque.isEnabled = true
        } catch (e: Exception) {
            tvTorqueReport.text = "อ่านไฟล์ไม่สำเร็จ: ${e.message}"
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_USB_PERMISSION) {
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                val device: UsbDevice? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                }
                if (granted && device != null) connectUsb() else tvStatus.text = "USB: Permission denied"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        bindViews()
        setupNavigation()
        buildNumericGrid()
        buildLedGaugeUi()
        chartView.setMaps(baseMap, currentMap)

        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(usbReceiver, filter)
        }
    }

    private fun bindViews() {
        tvStatus = findViewById(R.id.tvStatus)
        tvFuelMode = findViewById(R.id.tvFuelMode)
        tvPetrolMs = findViewById(R.id.tvPetrolMs)
        tvGasMs = findViewById(R.id.tvGasMs)
        tvRpm = findViewById(R.id.tvRpm)
        tvMapBar = findViewById(R.id.tvMapBar)
        tvGasPressure = findViewById(R.id.tvGasPressure)
        tvTemp = findViewById(R.id.tvTemp)
        tvBatt = findViewById(R.id.tvBatt)
        tvObdStft = findViewById(R.id.tvObdStft)
        tvObdLtft = findViewById(R.id.tvObdLtft)
        tvCylDetails = findViewById(R.id.tvCylDetails)
        btnRecordLog = findViewById(R.id.btnRecordLog)

        chartView = findViewById(R.id.chartView)
        gridContainer = findViewById(R.id.gridContainer)
        ledGridContainer = findViewById(R.id.ledGridContainer)
        tvTorqueReport = findViewById(R.id.tvTorqueReport)
        btnApplyTorque = findViewById(R.id.btnApplyTorqueSuggestion)
        tvDiagOutput = findViewById(R.id.tvDiagOutput)
        tvLiveGaugeVolt = findViewById(R.id.tvLiveGaugeVolt)

        findViewById<Button>(R.id.btnConnect).setOnClickListener { connectUsb() }
        findViewById<Button>(R.id.btnObdConnect).setOnClickListener { showObdDevicePicker() }
        btnRecordLog.setOnClickListener { toggleDataRecorder() }

        findViewById<Button>(R.id.btnReadEcu).setOnClickListener { readMapFromEcu() }
        findViewById<Button>(R.id.btnWriteEcu).setOnClickListener { writeMapToEcu() }
        findViewById<Button>(R.id.btnReadCurves).setOnClickListener { readPetrolAndGasCurves() }
        findViewById<Button>(R.id.btnTailUp).setOnClickListener { adjustTail(2) }
        findViewById<Button>(R.id.btnTailDown).setOnClickListener { adjustTail(-2) }

        findViewById<Button>(R.id.btnPickTorqueCsv).setOnClickListener { torqueCsvPicker.launch(arrayOf("*/*")) }
        btnApplyTorque.setOnClickListener { applyTorqueSuggestion() }

        findViewById<Button>(R.id.btnReadLedEcu).setOnClickListener { readLedFromEcu() }
        findViewById<Button>(R.id.btnLoadUst).setOnClickListener { ustPicker.launch(arrayOf("*/*")) }
        findViewById<Button>(R.id.btnExportUst).setOnClickListener {
            ustExporter.launch("stag_mobile_tuned.ust")
        }

        findViewById<Button>(R.id.btnReadErrors).setOnClickListener { sendDiagCommand(StagProtocol.CMD_READ_ERRORS, "Error Status (F0 82)") }
        findViewById<Button>(R.id.btnReadParams).setOnClickListener { sendDiagCommand(StagProtocol.CMD_READ_PARAMS, "Parameters (F0 69)") }
    }

    private fun setupNavigation() {
        val pages = mapOf(
            R.id.nav_dashboard to findViewById<View>(R.id.pageDashboard),
            R.id.nav_map to findViewById<View>(R.id.pageMap),
            R.id.nav_torque to findViewById<View>(R.id.pageTorque),
            R.id.nav_gauge to findViewById<View>(R.id.pageGauge),
            R.id.nav_diag to findViewById<View>(R.id.pageDiag)
        )
        val nav = findViewById<BottomNavigationView>(R.id.bottomNav)
        nav.setOnItemSelectedListener { item ->
            pages.forEach { (id, view) ->
                view.visibility = if (id == item.itemId) View.VISIBLE else View.GONE
            }
            true
        }
    }

    private fun buildNumericGrid() {
        gridContainer.removeAllViews()
        valueLabels.clear()
        for (idx in KEY_INDICES) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(6, 4, 6, 4)
            }
            val tvMs = TextView(this).apply {
                text = String.format("%.1f ms", idx / 10.0)
                setTextColor(Color.parseColor("#E0E6ED"))
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f)
            }
            val btnMinus = Button(this).apply {
                text = "-"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#2A313D"))
                layoutParams = LinearLayout.LayoutParams(105, 90).apply { marginEnd = 10 }
                setOnClickListener { stepKeyPoint(idx, -1) }
            }
            val tvVal = TextView(this).apply {
                text = String.format("%.2f", (currentMap[idx].toInt() and 0xFF) / 100.0)
                setTextColor(Color.parseColor("#FFB74D"))
                textSize = 15f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }
            val btnPlus = Button(this).apply {
                text = "+"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#2A313D"))
                layoutParams = LinearLayout.LayoutParams(105, 90).apply { marginStart = 10 }
                setOnClickListener { stepKeyPoint(idx, +1) }
            }
            valueLabels[idx] = tvVal
            row.addView(tvMs)
            row.addView(btnMinus)
            row.addView(tvVal)
            row.addView(btnPlus)
            gridContainer.addView(row)
        }
    }

    private fun buildLedGaugeUi() {
        val spinner = findViewById<Spinner>(R.id.spinnerGaugeType)
        val presets = listOf(
            "AC WPGH / Hall (30 / 60 / 90 / 120)",
            "0 - 90 Ω มาตรฐาน (25 / 50 / 75 / 100)",
            "50 kΩ (20 / 45 / 70 / 95)",
            "กำหนดค่าเอง (Custom)"
        )
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, presets)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                when (pos) {
                    0 -> ledThresholds = intArrayOf(30, 60, 90, 120)
                    1 -> ledThresholds = intArrayOf(25, 50, 75, 100)
                    2 -> ledThresholds = intArrayOf(20, 45, 70, 95)
                }
                refreshLedLabels()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val names = arrayOf("LED 1 (สีแดงเตือนใกล้หมด)", "LED 2 (1/4 ถัง)", "LED 3 (2/4 ถัง)", "LED 4 (3/4 - เต็มถัง)")
        ledGridContainer.removeAllViews()
        for (i in 0 until 4) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(4, 6, 4, 6)
            }
            val tvName = TextView(this).apply {
                text = names[i]
                setTextColor(Color.parseColor("#E0E6ED"))
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f)
            }
            val btnM = Button(this).apply {
                text = "-"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#2A313D"))
                layoutParams = LinearLayout.LayoutParams(90, 84).apply { marginEnd = 8 }
                setOnClickListener {
                    ledThresholds[i] = (ledThresholds[i] - 5).coerceIn(5, 250)
                    refreshLedLabels()
                }
            }
            val tvV = TextView(this).apply {
                text = String.format("%.2f V (%d)", ledThresholds[i] * 0.02, ledThresholds[i])
                setTextColor(Color.parseColor("#4DD0E1"))
                textSize = 13f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(150, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val btnP = Button(this).apply {
                text = "+"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#2A313D"))
                layoutParams = LinearLayout.LayoutParams(90, 84).apply { marginStart = 8 }
                setOnClickListener {
                    ledThresholds[i] = (ledThresholds[i] + 5).coerceIn(5, 250)
                    refreshLedLabels()
                }
            }
            ledLabels[i] = tvV
            row.addView(tvName)
            row.addView(btnM)
            row.addView(tvV)
            row.addView(btnP)
            ledGridContainer.addView(row)
        }
    }

    private fun refreshLedLabels() {
        for (i in 0 until 4) {
            ledLabels[i]?.text = String.format("%.2f V (%d)", ledThresholds[i] * 0.02, ledThresholds[i])
        }
    }

    private fun refreshGridValues() {
        for (idx in KEY_INDICES) {
            valueLabels[idx]?.text = String.format("%.2f", (currentMap[idx].toInt() and 0xFF) / 100.0)
        }
    }

    private fun stepKeyPoint(idx: Int, deltaByte: Int) {
        val oldVal = currentMap[idx].toInt() and 0xFF
        currentMap[idx] = (oldVal + deltaByte).coerceIn(30, 250).toByte()
        interpolateMap()
        refreshGridValues()
        chartView.updateCurrent(currentMap)
    }

    private fun adjustTail(deltaByte: Int) {
        for (i in 100 until StagProtocol.MAP_SIZE) {
            val v = (currentMap[i].toInt() and 0xFF) + deltaByte
            currentMap[i] = v.coerceIn(30, 250).toByte()
        }
        refreshGridValues()
        chartView.updateCurrent(currentMap)
    }

    private fun interpolateMap() {
        for (k in 0 until KEY_INDICES.size - 1) {
            val i1 = KEY_INDICES[k]
            val i2 = KEY_INDICES[k + 1]
            val v1 = currentMap[i1].toInt() and 0xFF
            val v2 = currentMap[i2].toInt() and 0xFF
            for (i in (i1 + 1) until i2) {
                val t = (i - i1).toDouble() / (i2 - i1)
                currentMap[i] = Math.round(v1 + t * (v2 - v1)).toInt().toByte()
            }
        }
        for (i in 201 until StagProtocol.MAP_SIZE) currentMap[i] = currentMap[200]
    }

    private fun applyTorqueSuggestion() {
        val report = lastTorqueReport ?: return
        for (b in report.bins) {
            if (b.suggestedDeltaByte != 0) {
                for (idx in b.msIndices) {
                    val v = (currentMap[idx].toInt() and 0xFF) + b.suggestedDeltaByte
                    currentMap[idx] = v.coerceIn(30, 250).toByte()
                }
            }
        }
        interpolateMap()
        refreshGridValues()
        chartView.updateCurrent(currentMap)
        Toast.makeText(this, "ปรับกราฟตาม Torque Log เรียบร้อย! ดูที่แท็บ กราฟ & จูน", Toast.LENGTH_LONG).show()
    }

    private fun showObdDevicePicker() {
        val options = arrayOf("🔵 เชื่อมต่อผ่าน Bluetooth (ELM327 BT)", "📶 เชื่อมต่อผ่าน Wi-Fi (192.168.0.10:35000)")
        AlertDialog.Builder(this)
            .setTitle("เลือกวิธีเชื่อมต่อ OBD2")
            .setItems(options) { _, which ->
                if (which == 0) {
                    showObdBluetoothPicker()
                } else {
                    showObdWifiDialog()
                }
            }
            .show()
    }

    private fun showObdWifiDialog() {
        val wifiMgr = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        @Suppress("DEPRECATION")
        val dhcp = wifiMgr.dhcpInfo
        val gwInt = dhcp?.gateway ?: 0
        val gwIp = if (gwInt != 0) {
            "${gwInt and 0xFF}.${(gwInt shr 8) and 0xFF}.${(gwInt shr 16) and 0xFF}.${(gwInt shr 24) and 0xFF}"
        } else null

        @Suppress("DEPRECATION")
        val ssidRaw = wifiMgr.connectionInfo?.ssid?.replace("\"", "")
        val ssidName = if (!ssidRaw.isNullOrBlank() && ssidRaw != "<unknown ssid>") ssidRaw else "Wi-Fi ที่เชื่อมต่ออยู่"

        val candidates = mutableListOf<Triple<String, String, Int>>()
        if (gwIp != null && gwIp != "0.0.0.0") {
            candidates.add(Triple("📶 $ssidName ($gwIp:35000)", gwIp, 35000))
        }
        candidates.add(Triple("🔌 ELM327 / WiFi_OBDII (192.168.0.10:35000)", "192.168.0.10", 35000))
        candidates.add(Triple("🔌 Vgate iCar Pro Wi-Fi (192.168.0.10:35000)", "192.168.0.10", 35000))
        candidates.add(Triple("🔌 OBDLink MX Wi-Fi (192.168.0.10:2000)", "192.168.0.10", 2000))
        candidates.add(Triple("🔌 Generic OBD Wi-Fi (192.168.1.1:35000)", "192.168.1.1", 35000))
        candidates.add(Triple("⚙️ เปิดตั้งค่า Wi-Fi (เลือกจับคู่ตัว OBD2)", "", 0))

        val labels = candidates.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("เลือกตัวเชื่อมต่อ OBD2 Wi-Fi")
            .setItems(labels) { _, which ->
                val (_, ip, port) = candidates[which]
                if (ip.isEmpty()) {
                    startActivity(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS))
                    return@setItems
                }
                obdExecutor.execute {
                    val ok = obdHelper.connectWifi(ip, port)
                    mainHandler.post {
                        Toast.makeText(this, if (ok) "เชื่อมต่อ OBD2 Wi-Fi สำเร็จ!" else "เชื่อมต่อไม่สำเร็จ (กรุณาต่อ Wi-Fi ของตัว OBD2 ก่อน)", Toast.LENGTH_LONG).show()
                    }
                    pollObdLoop()
                }
            }
            .show()
    }

    private fun showObdBluetoothPicker() {
        if (Build.VERSION.SDK_INT >= 31 &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN), 101)
            return
        }
        val devices = obdHelper.getPairedDevices()
        if (devices.isEmpty()) {
            Toast.makeText(this, "ไม่พบอุปกรณ์ Bluetooth ที่จับคู่ไว้ (กรุณาจับคู่ OBD2 ในตั้งค่าก่อน)", Toast.LENGTH_LONG).show()
            return
        }
        val names = devices.map { "${it.name ?: "Unknown"} (${it.address})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("เลือก OBD2 Bluetooth")
            .setItems(names) { _, which ->
                val dev = devices[which]
                obdExecutor.execute {
                    val ok = obdHelper.connect(dev)
                    mainHandler.post {
                        Toast.makeText(this, if (ok) "เชื่อมต่อ OBD2 สำเร็จ!" else "เชื่อมต่อ OBD2 ไม่สำเร็จ", Toast.LENGTH_SHORT).show()
                    }
                    pollObdLoop()
                }
            }
            .show()
    }

    private fun pollObdLoop() {
        while (obdHelper.isConnected) {
            val (stft, ltft) = obdHelper.readStftAndLtft()
            latestStft = stft
            latestLtft = ltft
            mainHandler.post {
                tvObdStft.text = stft?.let { String.format("%+.1f%%", it) } ?: "--"
                tvObdLtft.text = ltft?.let { String.format("%+.1f%%", it) } ?: "--"
            }
            Thread.sleep(350)
        }
    }

    private fun toggleDataRecorder() {
        if (!isRecording) {
            try {
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val dir = getExternalFilesDir(null) ?: filesDir
                val file = File(dir, "StagLog_$ts.csv")
                recordWriter = FileWriter(file, false).apply {
                    write("Time,Mode,Petrol_ms,Gas_ms,MAP_bar,GasPress_bar,Temp_C,Batt_V,RPM,OBD_STFT,OBD_LTFT\n")
                }
                isRecording = true
                btnRecordLog.text = "⏹️ หยุดบันทึก (กำลังอัด Log...)"
                btnRecordLog.setBackgroundColor(Color.parseColor("#C62828"))
                Toast.makeText(this, "บันทึกไปที่: ${file.absolutePath}", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "เริ่มบันทึกไม่ได้: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        } else {
            isRecording = false
            try { recordWriter?.close() } catch (_: Exception) {}
            recordWriter = null
            btnRecordLog.text = "🔴 เริ่มบันทึก Log (Data Recorder CSV)"
            btnRecordLog.setBackgroundColor(Color.parseColor("#37474F"))
            Toast.makeText(this, "บันทึก Log เสร็จสิ้น", Toast.LENGTH_SHORT).show()
        }
    }

    private fun connectUsb() {
        val availableDrivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        if (availableDrivers.isEmpty()) {
            tvStatus.text = "ไม่พบสายจูน USB OTG"
            Toast.makeText(this, "ไม่พบสาย USB-to-Serial", Toast.LENGTH_SHORT).show()
            return
        }
        val driver = availableDrivers[0]
        val device = driver.device
        if (!usbManager.hasPermission(device)) {
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION), flags)
            usbManager.requestPermission(device, pi)
            return
        }
        val connection = usbManager.openDevice(device) ?: return
        try {
            val port = driver.ports[0]
            port.open(connection)
            port.setParameters(StagProtocol.BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            port.dtr = true
            port.rts = true
            serialPort = port
            tvStatus.text = "Connected: ${device.productName ?: "STAG USB"} @ 9600"
            startPolling()
        } catch (e: Exception) {
            tvStatus.text = "Error: ${e.message}"
        }
    }

    private fun startPolling() {
        if (isPolling) return
        isPolling = true
        ioExecutor.execute {
            val buf = ByteArray(256)
            while (isPolling && serialPort != null) {
                try {
                    val port = serialPort ?: break
                    port.write(StagProtocol.CMD_LIVE_POLL, 200)
                    val out = ByteArrayOutputStream()
                    val deadline = System.currentTimeMillis() + 180
                    while (System.currentTimeMillis() < deadline && out.size() < 83) {
                        val n = port.read(buf, 50)
                        if (n > 0) out.write(buf, 0, n)
                    }
                    val s = StagProtocol.parseLivePoll(out.toByteArray())
                    if (s != null) {
                        if (isRecording) {
                            val now = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
                            recordWriter?.write(
                                "$now,${if (s.isGasActive) "GAS" else "PETROL"},${s.petrolMs},${s.gasMs},${s.mapBar},${s.gasPressureBar},${s.reducerTempC},${s.batteryVolts},${s.rpmApprox},${latestStft ?: ""},${latestLtft ?: ""}\n"
                            )
                        }
                        mainHandler.post {
                            tvPetrolMs.text = String.format("%.1f", s.petrolMs)
                            tvGasMs.text = String.format("%.1f", s.gasMs)
                            tvMapBar.text = String.format("%.2f", s.mapBar)
                            tvGasPressure.text = String.format("%.2f", s.gasPressureBar)
                            tvTemp.text = "${s.reducerTempC}"
                            tvBatt.text = String.format("%.1f", s.batteryVolts)
                            tvRpm.text = "${s.rpmApprox}"
                            tvLiveGaugeVolt.text = String.format("แรงดันเกจแก๊สสด: %.2f V", s.gasGaugeVolts)
                            tvCylDetails.text = String.format(
                                "น้ำมัน: [%.1f, %.1f, %.1f, %.1f] ms\nแก๊ส:   [%.1f, %.1f, %.1f, %.1f] ms",
                                s.petrolCyls[0], s.petrolCyls[1], s.petrolCyls[2], s.petrolCyls[3],
                                s.gasCyls[0], s.gasCyls[1], s.gasCyls[2], s.gasCyls[3]
                            )
                            if (s.isGasActive) {
                                tvFuelMode.text = "LPG GAS"
                                tvFuelMode.setBackgroundColor(Color.parseColor("#2E7D32"))
                            } else {
                                tvFuelMode.text = "PETROL"
                                tvFuelMode.setBackgroundColor(Color.parseColor("#1565C0"))
                            }
                        }
                    }
                    Thread.sleep(150)
                } catch (_: Exception) {
                    Thread.sleep(300)
                }
            }
        }
    }

    private fun readMapFromEcu() {
        val port = serialPort ?: return toastNeedUsb()
        val wasPolling = isPolling
        isPolling = false
        ioExecutor.execute {
            try {
                port.write(StagProtocol.CMD_READ_ALL, 300)
                val dump = readWithTimeout(port, 1800, 1400)
                var foundIdx = -1
                for (i in 256 until dump.size - 3) {
                    if (dump[i] == 0x41.toByte() && dump[i + 1] == 0x02.toByte() && dump[i + 2] == 0x30.toByte()) {
                        foundIdx = i - 256
                        break
                    }
                }
                mainHandler.post {
                    if (foundIdx >= 0) {
                        val map = dump.copyOfRange(foundIdx, foundIdx + StagProtocol.MAP_SIZE)
                        baseMap = map.copyOf()
                        currentMap = map.copyOf()
                        chartView.setMaps(baseMap, currentMap)
                        refreshGridValues()
                        Toast.makeText(this, "อ่านกราฟจากกล่อง STAG สำเร็จ!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "อ่านได้ ${dump.size} ไบต์", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                mainHandler.post { Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show() }
            } finally {
                if (wasPolling) startPolling()
            }
        }
    }

    private fun readPetrolAndGasCurves() {
        val port = serialPort ?: return toastNeedUsb()
        val wasPolling = isPolling
        isPolling = false
        ioExecutor.execute {
            try {
                port.write(StagProtocol.CMD_READ_PETROL_MAP, 300)
                val pRaw = readWithTimeout(port, 600, 262)
                port.write(StagProtocol.CMD_READ_GAS_MAP, 300)
                val gRaw = readWithTimeout(port, 600, 262)
                val pPts = StagProtocol.parseMapCurve2D(pRaw)
                val gPts = StagProtocol.parseMapCurve2D(gRaw)
                mainHandler.post {
                    chartView.setMapCurves(pPts, gPts)
                    Toast.makeText(this, "ดึงเส้นฟ้า (${pPts.size} จุด) / เขียว (${gPts.size} จุด)", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                mainHandler.post { Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show() }
            } finally {
                if (wasPolling) startPolling()
            }
        }
    }

    private fun readLedFromEcu() {
        val port = serialPort ?: return toastNeedUsb()
        val wasPolling = isPolling
        isPolling = false
        ioExecutor.execute {
            try {
                port.write(StagProtocol.CMD_READ_LED, 300)
                val resp = readWithTimeout(port, 400, 10)
                val leds = StagProtocol.parseLedResponse(resp)
                mainHandler.post {
                    if (leds != null) {
                        ledThresholds = leds
                        refreshLedLabels()
                        Toast.makeText(this, "อ่านค่าเกจสำเร็จ: ${leds.joinToString("/")}", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "อ่านเกจได้ ${resp.size} ไบต์", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                if (wasPolling) startPolling()
            }
        }
    }

    private fun writeMapToEcu() {
        val port = serialPort ?: return toastNeedUsb()
        val wasPolling = isPolling
        isPolling = false
        ioExecutor.execute {
            try {
                val packet = StagProtocol.buildWriteMultiplierPacket(currentMap)
                port.write(packet, 500)
                val ack = readWithTimeout(port, 400, 5)
                val ok = ack.size >= 5 && ack[0] == 0xF0.toByte() && ack[3] == 0x0B.toByte()
                mainHandler.post {
                    if (ok) {
                        baseMap = currentMap.copyOf()
                        chartView.setMaps(baseMap, currentMap)
                        Toast.makeText(this, "บันทึกตารางจูนลงกล่อง ECU สำเร็จ!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "ส่งข้อมูลแล้ว (ACK: ${ack.size} B)", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                mainHandler.post { Toast.makeText(this, "เขียนไม่สำเร็จ: ${e.message}", Toast.LENGTH_SHORT).show() }
            } finally {
                if (wasPolling) startPolling()
            }
        }
    }

    private fun sendDiagCommand(cmd: ByteArray, label: String) {
        val port = serialPort ?: return toastNeedUsb()
        val wasPolling = isPolling
        isPolling = false
        ioExecutor.execute {
            try {
                port.write(cmd, 300)
                val resp = readWithTimeout(port, 500, 256)
                val displayText = when {
                    cmd.contentEquals(StagProtocol.CMD_READ_ERRORS) -> StagProtocol.decodeErrorsToThai(resp)
                    cmd.contentEquals(StagProtocol.CMD_READ_PARAMS) -> StagProtocol.decodeParamsToThai(resp)
                    else -> {
                        val hex = resp.joinToString(" ") { String.format("%02X", it) }
                        "=== $label (${resp.size} bytes) ===\n$hex"
                    }
                }
                mainHandler.post {
                    tvDiagOutput.text = displayText
                }
            } catch (e: Exception) {
                mainHandler.post { tvDiagOutput.text = "Error: ${e.message}" }
            } finally {
                if (wasPolling) startPolling()
            }
        }
    }

    private fun readWithTimeout(port: UsbSerialPort, timeoutMs: Long, targetBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(512)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && out.size() < targetBytes) {
            val n = port.read(buf, 80)
            if (n > 0) out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun toastNeedUsb() {
        Toast.makeText(this, "กรุณาเชื่อมต่อสาย OTG ก่อน", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        isPolling = false
        isRecording = false
        try { recordWriter?.close() } catch (_: Exception) {}
        obdHelper.close()
        try { serialPort?.close() } catch (_: Exception) {}
        try { unregisterReceiver(usbReceiver) } catch (_: Exception) {}
        ioExecutor.shutdownNow()
        obdExecutor.shutdownNow()
    }
}
