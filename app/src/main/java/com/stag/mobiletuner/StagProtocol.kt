package com.stag.mobiletuner

object StagProtocol {
    const val BAUD_RATE = 9600
    const val MAP_SIZE = 256
    const val UST_MULTIPLIER_OFFSET = 0x023B

    // LED Gauge threshold offsets in 2834-byte .ust file (30, 60, 90, 120)
    val UST_LED_OFFSETS = intArrayOf(0x00E4, 0x00ED, 0x00F6, 0x00FF)

    // Commands decoded from ACGasSynchro <-> STAG-200 capture
    val CMD_LIVE_POLL = byteArrayOf(0xF0.toByte(), 0x01, 0x01, 0xF2.toByte())
    val CMD_READ_ALL = byteArrayOf(
        0xF0.toByte(), 0x0C, 0x00, 0xFC.toByte(),
        0xAA.toByte(), 0x0C, 0x00, 0xB6.toByte()
    )
    val CMD_READ_GAS_MAP = byteArrayOf(0xF0.toByte(), 0x5A, 0x01, 0x4B)
    val CMD_READ_PETROL_MAP = byteArrayOf(0xF0.toByte(), 0x5A, 0x02, 0x4C)
    val CMD_READ_PARAMS = byteArrayOf(0xF0.toByte(), 0x69, 0x00, 0x59)
    val CMD_READ_LED = byteArrayOf(0xF0.toByte(), 0x6E, 0x00, 0x5E)
    val CMD_READ_ERRORS = byteArrayOf(0xF0.toByte(), 0x82.toByte(), 0x00, 0x72)

    data class LiveSensors(
        val petrolMs: Double,
        val gasMs: Double,
        val petrolCyls: DoubleArray,
        val gasCyls: DoubleArray,
        val mapBar: Double,
        val reducerTempC: Int,
        val gasTempC: Int,
        val gasPressureBar: Double,
        val batteryVolts: Double,
        val gasGaugeVolts: Double,
        val rpmApprox: Int,
        val isGasActive: Boolean
    )

    fun checksum(data: ByteArray, length: Int = data.size): Byte {
        var sum = 0
        for (i in 0 until length) {
            sum = (sum + (data[i].toInt() and 0xFF)) and 0xFF
        }
        return sum.toByte()
    }

    fun buildWriteMultiplierPacket(map256: ByteArray): ByteArray {
        require(map256.size == MAP_SIZE) { "Multiplier map must be 256 bytes" }
        val packet = ByteArray(2 + MAP_SIZE + 1)
        packet[0] = 0xF0.toByte()
        packet[1] = 0x0B
        System.arraycopy(map256, 0, packet, 2, MAP_SIZE)
        packet[2 + MAP_SIZE] = checksum(packet, 2 + MAP_SIZE)
        return packet
    }

    fun parseLivePoll(frame: ByteArray): LiveSensors? {
        if (frame.size != 83) return null
        if (frame[0] != 0xF0.toByte() || frame[2] != 0x53.toByte()) return null
        if (frame[82] != checksum(frame, 82)) return null

        val pCyl = doubleArrayOf(
            (frame[10].toInt() and 0xFF) / 10.0,
            (frame[12].toInt() and 0xFF) / 10.0,
            (frame[14].toInt() and 0xFF) / 10.0,
            (frame[16].toInt() and 0xFF) / 10.0
        )
        val gCyl = doubleArrayOf(
            (frame[26].toInt() and 0xFF) / 10.0,
            (frame[28].toInt() and 0xFF) / 10.0,
            (frame[30].toInt() and 0xFF) / 10.0,
            (frame[32].toInt() and 0xFF) / 10.0
        )
        val mapRaw = frame[47].toInt() and 0xFF
        val redTemp = frame[48].toInt() and 0xFF
        val gasTempRaw = frame[49].toInt() and 0xFF
        val gasPressRaw = frame[6].toInt() and 0xFF
        val battRaw = frame[53].toInt() and 0xFF
        val gaugeRaw = frame[50].toInt() and 0xFF
        val rpmRaw = frame[45].toInt() and 0xFF

        return LiveSensors(
            petrolMs = pCyl.average(),
            gasMs = gCyl.average(),
            petrolCyls = pCyl,
            gasCyls = gCyl,
            mapBar = mapRaw / 100.0,
            reducerTempC = redTemp,
            gasTempC = gasTempRaw - 40,
            gasPressureBar = gasPressRaw / 100.0,
            batteryVolts = Math.round(battRaw * 0.075 * 10.0) / 10.0,
            gasGaugeVolts = Math.round((gaugeRaw * 0.02) * 100.0) / 100.0,
            rpmApprox = rpmRaw * 10,
            isGasActive = gCyl[0] > 0.0
        )
    }

    fun parseLedResponse(frame: ByteArray): IntArray? {
        // F0 00 0A 6E <4 bytes: 1E 3C 5A 78> <00> <chk>
        if (frame.size < 9 || frame[0] != 0xF0.toByte() || frame[3] != 0x6E.toByte()) return null
        return intArrayOf(
            frame[4].toInt() and 0xFF,
            frame[5].toInt() and 0xFF,
            frame[6].toInt() and 0xFF,
            frame[7].toInt() and 0xFF
        )
    }

    fun parseMapCurve2D(frame: ByteArray): List<Pair<Float, Float>> {
        // 262-byte response from F0 5A 01/02: header 4 bytes + 16x16 grid
        if (frame.size < 200 || frame[0] != 0xF0.toByte() || frame[3] != 0x5A.toByte()) return emptyList()
        val pts = mutableListOf<Pair<Float, Float>>()
        // Extract non-zero injection points across MAP bins (starting around offset 36)
        val start = 36
        for (row in 0 until 8) {
            val idx = start + row * 18
            if (idx + 12 >= frame.size) break
            var sumMs = 0f
            var cnt = 0
            for (c in 0 until 12) {
                val v = frame[idx + c].toInt() and 0xFF
                if (v in 10..200) {
                    sumMs += v / 10f
                    cnt++
                }
            }
            if (cnt > 0) {
                val avgMs = sumMs / cnt
                val mapBar = 0.25f + row * 0.08f
                pts.add(avgMs to mapBar)
            }
        }
        return pts.sortedBy { it.first }
    }

    fun defaultCurve(): ByteArray = racingCurve()

    fun standardCurve(): ByteArray {
        val arr = ByteArray(MAP_SIZE)
        for (i in 0 until MAP_SIZE) {
            val ms = i / 10.0
            val v = when {
                ms <= 3.0 -> (101 - (ms / 3.0) * 8).toInt()
                ms <= 5.0 -> (93 + ((ms - 3.0) / 2.0) * 8).toInt()
                ms <= 8.0 -> (101 - ((ms - 5.0) / 3.0) * 3).toInt()
                ms <= 12.0 -> (98 - ((ms - 8.0) / 4.0) * 4).toInt()
                ms <= 16.0 -> (94 - ((ms - 12.0) / 4.0) * 3).toInt()
                else -> 91
            }
            arr[i] = v.coerceIn(30, 250).toByte()
        }
        return arr
    }

    fun racingCurve(): ByteArray {
        val arr = ByteArray(MAP_SIZE)
        for (i in 0 until MAP_SIZE) {
            val ms = i / 10.0
            val v = when {
                ms <= 3.0 -> (101 - (ms / 3.0) * 8).toInt()
                ms <= 5.0 -> (93 + ((ms - 3.0) / 2.0) * 9).toInt()
                ms <= 8.0 -> (102 - ((ms - 5.0) / 3.0) * 2).toInt()
                ms <= 12.0 -> (100 - ((ms - 8.0) / 4.0) * 4).toInt()
                ms <= 16.0 -> (96 - ((ms - 12.0) / 4.0) * 2).toInt()
                else -> 94
            }
            arr[i] = v.coerceIn(30, 250).toByte()
        }
        return arr
    }

    fun extractMultiplierFromUst(ustBytes: ByteArray): ByteArray? {
        if (ustBytes.size < UST_MULTIPLIER_OFFSET + MAP_SIZE) return null
        return ustBytes.copyOfRange(UST_MULTIPLIER_OFFSET, UST_MULTIPLIER_OFFSET + MAP_SIZE)
    }

    fun extractLedFromUst(ustBytes: ByteArray): IntArray? {
        if (ustBytes.size < 0x0110) return null
        return intArrayOf(
            ustBytes[UST_LED_OFFSETS[0]].toInt() and 0xFF,
            ustBytes[UST_LED_OFFSETS[1]].toInt() and 0xFF,
            ustBytes[UST_LED_OFFSETS[2]].toInt() and 0xFF,
            ustBytes[UST_LED_OFFSETS[3]].toInt() and 0xFF
        )
    }

    fun patchUstBytes(baseUst: ByteArray, map256: ByteArray, leds: IntArray): ByteArray {
        val out = baseUst.copyOf()
        if (out.size >= UST_MULTIPLIER_OFFSET + MAP_SIZE) {
            System.arraycopy(map256, 0, out, UST_MULTIPLIER_OFFSET, MAP_SIZE)
        }
        for (i in 0 until 4) {
            if (UST_LED_OFFSETS[i] < out.size) {
                out[UST_LED_OFFSETS[i]] = leds[i].coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    private val ERROR_THAI_MAP = mapOf(
        0 to "หัวฉีดแก๊สมีปัญหา (เช็คปลั๊ก/สายไฟหัวฉีดแก๊ส)",
        1 to "หัวฉีดแก๊สเปิดค้างนานเกินไป (รูน็อตเซิลเล็กไป / แรงดันแก๊สไม่พอ)",
        2 to "แรงดันไฟเลี้ยงระบบผิดปกติ (Voltage Error)",
        3 to "แรงดันแก๊สสูงเกินไป",
        4 to "แรงดันแก๊สต่ำเกินไป (แก๊สใกล้หมด / กรองตัน / หม้อต้มแรงดันตก)",
        5 to "ไฟสวิตช์กุญแจ (IG) ต่ำเกินไป",
        6 to "สัญญาณหัวฉีดน้ำมันผิดปกติ (เช็คสายไฟตัดหัวฉีด)",
        7 to "กล่อง ECU รถยนต์ไม่สั่งจ่ายน้ำมัน",
        8 to "ข้อมูลตั้งค่าในกล่องผิดพลาด (กรุณาตรวจสอบ Settings)",
        9 to "ไฟแบตเตอรี่เลี้ยงระบบแก๊สต่ำเกินไป (เช็คขั้วแบต/ฟิวส์แก๊ส)",
        10 to "ครบกำหนดชั่วโมงการทำงาน (Working time error)",
        11 to "ถึงกำหนดตรวจเช็คระบบแก๊ส (Inspection required)",
        12 to "เซนเซอร์แรงดันแก๊ส (PS-02) ขัดข้อง",
        13 to "เซนเซอร์อุณหภูมิแก๊สขัดข้อง",
        14 to "เซนเซอร์อุณหภูมิหม้อต้มขัดข้อง",
        15 to "เซนเซอร์แรงดันท่อไอดี (MAP) ขัดข้อง",
        16 to "แรงดันไฟเลี้ยงหัวฉีดแก๊สผิดปกติ",
        17 to "สัญญาณรอบเครื่องยนต์ (RPM) ขัดข้อง",
        18 to "สัญญาณออกซิเจนเซนเซอร์ (O2/Lambda) ขัดข้อง"
    )

    fun decodeErrorsToThai(resp: ByteArray): String {
        if (resp.size < 10 || resp[0] != 0xF0.toByte() || resp[3] != 0x82.toByte()) {
            return "❌ อ่านโค้ด Error ไม่สำเร็จ (ได้ข้อมูล ${resp.size} ไบต์)"
        }
        val foundCounts = linkedMapOf<Int, Int>()
        // Error code history/slots sit in bytes 4..48 (0xFF = empty)
        val endIdx = minOf(48, resp.size - 1)
        for (i in 4..endIdx) {
            val code = resp[i].toInt() and 0xFF
            if (code in 0..18) {
                foundCounts[code] = (foundCounts[code] ?: 0) + 1
            }
        }
        val sb = StringBuilder()
        sb.append("📋 ผลการตรวจเช็คโค้ดข้อผิดพลาด (STAG-200)\n")
        sb.append("========================================\n\n")
        if (foundCounts.isEmpty()) {
            sb.append("✅ ไม่พบโค้ดข้อผิดพลาดในระบบ (ปกติ 100%)\n")
        } else {
            sb.append("⚠️ พบโค้ดข้อผิดพลาดที่บันทึกไว้ ${foundCounts.size} รายการ:\n\n")
            foundCounts.forEach { (code, count) ->
                val desc = ERROR_THAI_MAP[code] ?: "ข้อผิดพลาดไม่ทราบสาเหตุ"
                sb.append("• โค้ด E${String.format("%02d", code)} (เกิด $count ครั้ง):\n  $desc\n\n")
            }
        }
        return sb.toString()
    }

    fun decodeParamsToThai(resp: ByteArray): String {
        if (resp.size < 20 || resp[0] != 0xF0.toByte() || resp[3] != 0x69.toByte()) {
            return "❌ อ่านค่าพารามิเตอร์ไม่สำเร็จ (ได้ข้อมูล ${resp.size} ไบต์)"
        }
        val sb = StringBuilder()
        sb.append("⚙️ ข้อมูลสถานะพารามิเตอร์ (F0 69)\n")
        sb.append("========================================\n")
        sb.append("• สถานะสื่อสารกล่อง: ปกติ (รับข้อมูล ${resp.size} ไบต์)\n")
        sb.append("• อุณหภูมิหม้อต้มดิบ: ${resp[4].toInt() and 0xFF}\n")
        sb.append("• แรงดันแก๊ส/MAP ดิบ: ${resp[17].toInt() and 0xFF} / ${resp[18].toInt() and 0xFF}\n")
        sb.append("\n[Hex ดิบ]:\n")
        sb.append(resp.joinToString(" ") { String.format("%02X", it) })
        return sb.toString()
    }
}
