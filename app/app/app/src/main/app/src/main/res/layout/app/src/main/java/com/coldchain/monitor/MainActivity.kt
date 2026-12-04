package com.coldchain.monitor

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.random.Random

class MainActivity : AppCompatActivity() {

    private lateinit var tvConnectionStatus: TextView
    private lateinit var tvTemperature: TextView
    private lateinit var tvTempAlert: TextView
    private lateinit var tvFanState: TextView
    private lateinit var btnDemoMode: Button
    private lateinit var btnBluetoothConnect: Button
    private lateinit var btnWifiConnect: Button
    private lateinit var etWifiIp: EditText

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var btSocket: BluetoothSocket? = null

    private var activeMode = Mode.NONE
    private val mainHandler = Handler(Looper.getMainLooper())
    private var demoTemp = 14.5

    private val sppUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val thresholdTemp = 12.0

    enum class Mode { NONE, DEMO, BLUETOOTH, WIFI }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        tvTemperature = findViewById(R.id.tvTemperature)
        tvTempAlert = findViewById(R.id.tvTempAlert)
        tvFanState = findViewById(R.id.tvFanState)
        btnDemoMode = findViewById(R.id.btnDemoMode)
        btnBluetoothConnect = findViewById(R.id.btnBluetoothConnect)
        btnWifiConnect = findViewById(R.id.btnWifiConnect)
        etWifiIp = findViewById(R.id.etWifiIp)

        val btManager = getSystemService(BluetoothManager::class.java)
        bluetoothAdapter = btManager?.adapter

        btnDemoMode.setOnClickListener {
            if (activeMode == Mode.DEMO) stopAll() else startDemoMode()
        }

        btnBluetoothConnect.setOnClickListener {
            if (activeMode == Mode.BLUETOOTH) stopAll() else checkPermissionsAndStartBluetooth()
        }

        btnWifiConnect.setOnClickListener {
            if (activeMode == Mode.WIFI) stopAll() else startWifiPolling()
        }
    }

    // --- 1. DEMO MODE (Test immediately on phone without hardware) ---
    private val demoRunnable = object : Runnable {
        override fun run() {
            if (activeMode != Mode.DEMO) return
            val fansShouldRun = demoTemp > thresholdTemp
            demoTemp += if (fansShouldRun) -0.4 else Random.nextDouble(0.1, 0.5)
            updateDashboard(demoTemp, demoTemp > thresholdTemp)
            mainHandler.postDelayed(this, 1500)
        }
    }

    private fun startDemoMode() {
        stopAll()
        activeMode = Mode.DEMO
        demoTemp = 14.5
        tvConnectionStatus.text = "Mode: Demo Simulation Active"
        btnDemoMode.text = "Stop Demo Mode"
        mainHandler.post(demoRunnable)
    }

    // --- 2. BLUETOOTH MODE (For Arduino Uno + HC-05) ---
    private fun checkPermissionsAndStartBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1001)
                return
            }
        }
        startBluetoothConnection()
    }

    private fun startBluetoothConnection() {
        stopAll()
        val paired: Set<BluetoothDevice>? = bluetoothAdapter?.bondedDevices
        val hc05 = paired?.find { it.name.contains("HC-0", ignoreCase = true) }

        if (hc05 == null) {
            Toast.makeText(this, "No paired HC-05 found. Pair it in Android Bluetooth settings first.", Toast.LENGTH_LONG).show()
            return
        }

        activeMode = Mode.BLUETOOTH
        tvConnectionStatus.text = "Connecting to ${hc05.name}..."
        btnBluetoothConnect.text = "Disconnect Bluetooth"

        Thread {
            try {
                btSocket = hc05.createRfcommSocketToServiceRecord(sppUuid)
                btSocket?.connect()
                runOnUiThread { tvConnectionStatus.text = "Connected: ${hc05.name} (Bluetooth)" }

                val reader = BufferedReader(InputStreamReader(btSocket?.inputStream))
                while (activeMode == Mode.BLUETOOTH) {
                    val line = reader.readLine() ?: break
                    parseJsonAndDisplay(line)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Bluetooth error: ${e.message}", Toast.LENGTH_SHORT).show()
                    stopAll()
                }
            }
        }.start()
    }

    // --- 3. WI-FI MODE (For future ESP8266 / ESP32 / Arduino Wi-Fi) ---
    private fun startWifiPolling() {
        stopAll()
        val endpoint = etWifiIp.text.toString().trim()
        if (endpoint.isEmpty()) return

        activeMode = Mode.WIFI
        tvConnectionStatus.text = "Polling Wi-Fi: $endpoint"
        btnWifiConnect.text = "Stop"

        Thread {
            while (activeMode == Mode.WIFI) {
                try {
                    val conn = URL(endpoint).openConnection() as HttpURLConnection
                    conn.connectTimeout = 2500
                    conn.readTimeout = 2500
                    val response = conn.inputStream.bufferedReader().readText()
                    parseJsonAndDisplay(response)
                    conn.disconnect()
                } catch (e: Exception) {
                    runOnUiThread { tvConnectionStatus.text = "Wi-Fi Retrying ($endpoint)..." }
                }
                Thread.sleep(2000)
            }
        }.start()
    }

    // --- SHARED PARSER & UI UPDATER ---
    private fun parseJsonAndDisplay(rawJson: String) {
        try {
            val obj = JSONObject(rawJson)
            val temp = obj.getDouble("temp")
            val fansOn = obj.getInt("fans") == 1
            runOnUiThread { updateDashboard(temp, fansOn) }
        } catch (_: Exception) {
            // Skip malformed partial packets
        }
    }

    private fun updateDashboard(tempC: Double, fansOn: Boolean) {
        tvTemperature.text = String.format("%.1f °C", tempC)

        if (tempC > thresholdTemp) {
            tvTemperature.setTextColor(Color.parseColor("#DC2626"))
            tvTempAlert.text = "Above target (${thresholdTemp}°C) — Cooling active"
            tvTempAlert.setTextColor(Color.parseColor("#DC2626"))
        } else {
            tvTemperature.setTextColor(Color.parseColor("#16A34A"))
            tvTempAlert.text = "Optimal cold-chain range (≤ ${thresholdTemp}°C)"
            tvTempAlert.setTextColor(Color.parseColor("#16A34A"))
        }

        if (fansOn) {
            tvFanState.text = "ON (COOLING)"
            tvFanState.setTextColor(Color.parseColor("#16A34A"))
        } else {
            tvFanState.text = "OFF (STANDBY)"
            tvFanState.setTextColor(Color.parseColor("#64748B"))
        }
    }

    private fun stopAll() {
        activeMode = Mode.NONE
        mainHandler.removeCallbacks(demoRunnable)
        try { btSocket?.close() } catch (_: Exception) {}
        tvConnectionStatus.text = "Mode: Idle (Select a source below)"
        btnDemoMode.text = "Start Demo Mode (No Hardware Needed)"
        btnBluetoothConnect.text = "Connect Arduino via Bluetooth (HC-05)"
        btnWifiConnect.text = "Wi-Fi"
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAll()
    }
}
