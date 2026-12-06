package com.stag.mobiletuner

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

class ObdBluetoothHelper {
    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private var btSocket: BluetoothSocket? = null
    private var wifiSocket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    var isConnected = false
        private set

    @SuppressLint("MissingPermission")
    fun getPairedDevices(): List<BluetoothDevice> {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return emptyList()
        return adapter.bondedDevices?.toList() ?: emptyList()
    }

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice): Boolean {
        return try {
            close()
            val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
            s.connect()
            btSocket = s
            input = s.inputStream
            output = s.outputStream
            initElm()
            isConnected = true
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    fun connectWifi(host: String, port: Int): Boolean {
        return try {
            close()
            val s = Socket()
            s.connect(InetSocketAddress(host, port), 3000)
            s.soTimeout = 1000
            wifiSocket = s
            input = s.getInputStream()
            output = s.getOutputStream()
            initElm()
            isConnected = true
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    private fun initElm() {
        sendCmd("ATZ")
        sendCmd("ATE0")
        sendCmd("ATSP0")
    }

    fun readStftAndLtft(): Pair<Double?, Double?> {
        if (!isConnected) return null to null
        val stft = parsePidTrim(sendCmd("0106"))
        val ltft = parsePidTrim(sendCmd("0107"))
        return stft to ltft
    }

    private fun parsePidTrim(resp: String): Double? {
        val clean = resp.replace("\r", " ").replace("\n", " ").trim()
        val tokens = clean.split(Regex("\\s+"))
        for (i in 0 until tokens.size - 2) {
            if (tokens[i].equals("41", true) && (tokens[i + 1] == "06" || tokens[i + 1] == "07")) {
                val a = tokens[i + 2].toIntOrNull(16) ?: return null
                return (a - 128) * 100.0 / 128.0
            }
        }
        return null
    }

    private fun sendCmd(cmd: String): String {
        val out = output ?: return ""
        val inp = input ?: return ""
        return try {
            out.write((cmd + "\r").toByteArray())
            out.flush()
            val sb = StringBuilder()
            val deadline = System.currentTimeMillis() + 500
            while (System.currentTimeMillis() < deadline) {
                if (inp.available() > 0) {
                    val ch = inp.read()
                    if (ch < 0 || ch.toChar() == '>') break
                    sb.append(ch.toChar())
                } else {
                    Thread.sleep(15)
                }
            }
            sb.toString()
        } catch (_: Exception) {
            ""
        }
    }

    fun close() {
        isConnected = false
        try { btSocket?.close() } catch (_: Exception) {}
        try { wifiSocket?.close() } catch (_: Exception) {}
        btSocket = null
        wifiSocket = null
    }
}
