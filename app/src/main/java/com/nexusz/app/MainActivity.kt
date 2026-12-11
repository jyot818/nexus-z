package com.nexusz.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.WindowManager
import android.webkit.*
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import org.json.JSONObject

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var web: WebView
    private var mesh: MeshManager? = null
    private var pendingMeshId: String? = null
    private val host = "appassets.androidplatform.net"

    private var audioManager: AudioManager? = null
    private var audioFocusRequest: Any? = null
    private var sensorManager: SensorManager? = null
    private var proximitySensor: Sensor? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isSpeakerOn = false
    private var isCallActive = false
    private var isProximityNear = false

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (fileCallback != null) {
            val uris = if (uri != null) arrayOf(uri) else null
            fileCallback?.onReceiveValue(uris)
            fileCallback = null
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
        Log.d("MainActivity", "Permission results: $permissions")

        val hasBluetooth = if (Build.VERSION.SDK_INT >= 31) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }

        val hasLocation = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                         ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        if (hasBluetooth && hasLocation) {
            Log.d("MainActivity", "✅ Permissions granted")
            pendingMeshId?.let { startMesh(it) }
            checkBatteryOptimization()
        } else {
            Log.w("MainActivity", "❌ Permissions missing")
            runOnUiThread {
                Toast.makeText(this, "⚠️ Bluetooth/Location permission needed", Toast.LENGTH_LONG).show()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Start background service
        startBackgroundService()
        
        Notifs.ensure(this)

        try { audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager } catch (e: Exception) { audioManager = null }
        try {
            sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            proximitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        } catch (e: Exception) { sensorManager = null; proximitySensor = null }
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NexusZ::MeshWakeLock")
        } catch (e: Exception) { wakeLock = null }

        web = WebView(this)
        setContentView(web)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
        }

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == host) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (_: Exception) {}
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    if (request.origin.host == host) request.grant(request.resources) else request.deny()
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileCallback = filePathCallback
                val intent = Intent(Intent.ACTION_GET_CONTENT)
                intent.type = "*/*"
                intent.addCategory(Intent.CATEGORY_OPENABLE)
                intent.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                    "image/*", "video/*", "audio/*",
                    "application/pdf", "application/msword",
                    "application/vnd.openxmlformats-officedocument.*"
                ))
                try {
                    filePickerLauncher.launch(Intent.createChooser(intent, "Select File"))
                } catch (e: Exception) {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = null
                }
                return true
            }

            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity).setMessage(message)
                    .setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setOnCancelListener { result.confirm() }.show()
                return true
            }

            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity).setMessage(message)
                    .setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setNegativeButton("Cancel") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }.show()
                return true
            }
        }

        web.addJavascriptInterface(Bridge(), "NativeBridge")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.handleBack ? window.handleBack() : false)") { r ->
                    if (r != "true") moveTaskToBack(true)
                }
            }
        })

        requestRuntimePermissions()
        web.loadUrl("https://$host/assets/index.html")
    }

    private fun startBackgroundService() {
        try {
            val serviceIntent = Intent(this, KeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            Log.d("MainActivity", "✅ Background service started")
        } catch (e: Exception) {
            Log.e("MainActivity", "❌ Service start failed", e)
        }
    }

    private fun checkBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val packageName = packageName
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Battery Optimization")
                        .setMessage("Mesh Relay ke liye battery optimization OFF karein.")
                        .setPositiveButton("Disable") { _, _ ->
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            intent.data = Uri.parse("package:$packageName")
                            startActivity(intent)
                        }
                        .setNegativeButton("Later") { dialog, _ -> dialog.dismiss() }
                        .show()
                }
            }
        }
    }

    private fun requestRuntimePermissions() {
        val p = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 31) {
            p += listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        }
        if (Build.VERSION.SDK_INT >= 33) {
            p += listOf(
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
        p += Manifest.permission.MODIFY_AUDIO_SETTINGS

        val need = p.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        Log.d("MainActivity", "Permissions needed: $need")

        if (need.isNotEmpty()) {
            permLauncher.launch(need.toTypedArray())
        } else {
            Log.d("MainActivity", "✅ All permissions already granted")
            checkBatteryOptimization()
        }
    }

    private fun hasCriticalPermissions(): Boolean {
        val hasBluetooth = if (Build.VERSION.SDK_INT >= 31) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }

        val hasLocation = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                         ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        return hasBluetooth && hasLocation
    }

    private fun acquireWakeLock() {
        try {
            wakeLock?.acquire(10 * 60 * 1000L)
            Log.d("MainActivity", "🔒 Wake lock acquired")
        } catch (e: Exception) {
            Log.e("MainActivity", "Wake lock failed", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.release()
            Log.d("MainActivity", "🔓 Wake lock released")
        } catch (e: Exception) {}
    }

    private fun requestAudioFocus() {
        try {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attributes).setAcceptsDelayedFocusGain(true).build()
                am.requestAudioFocus(request)
                audioFocusRequest = request
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN)
            }
        } catch (e: Exception) { Log.e("MainActivity", "Audio focus failed", e) }
    }

    private fun abandonAudioFocus() {
        try {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = audioFocusRequest
                if (request is AudioFocusRequest) am.abandonAudioFocusRequest(request)
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
            audioFocusRequest = null
        } catch (e: Exception) {}
    }

    private fun setCallAudioMode(speakerOn: Boolean) {
        try {
            isSpeakerOn = speakerOn
            isCallActive = true
            val am = audioManager
            if (am != null) {
                requestAudioFocus()
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                am.isSpeakerphoneOn = speakerOn
            }
            try { window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (e: Exception) {}
            try { wakeLock?.acquire(10 * 60 * 1000L) } catch (e: Exception) {}
            try {
                val sensor = proximitySensor; val sm = sensorManager
                if (sensor != null && sm != null) sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            } catch (e: Exception) {}
            runOnUiThread {
                try { web.evaluateJavascript("window.onAudioModeChange && window.onAudioModeChange($speakerOn)", null) } catch (e: Exception) {}
            }
        } catch (e: Exception) { Log.e("MainActivity", "setCallAudioMode failed", e) }
    }

    private fun resetCallAudioMode() {
        try {
            isCallActive = false; isProximityNear = false
            val am = audioManager
            if (am != null) { am.mode = AudioManager.MODE_NORMAL; am.isSpeakerphoneOn = false }
            try { wakeLock?.release() } catch (e: Exception) {}
            abandonAudioFocus()
            try { sensorManager?.unregisterListener(this) } catch (e: Exception) {}
            try { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (e: Exception) {}
            runOnUiThread {
                try { web.evaluateJavascript("window.onAudioModeChange && window.onAudioModeChange(false)", null) } catch (e: Exception) {}
            }
        } catch (e: Exception) {}
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type == Sensor.TYPE_PROXIMITY && isCallActive) {
            try {
                val isNear = event.values[0] < event.sensor.maximumRange
                if (isNear != isProximityNear) {
                    isProximityNear = isNear
                    runOnUiThread {
                        try {
                            val am = audioManager
                            if (isNear) { if (am != null) am.isSpeakerphoneOn = false; isSpeakerOn = false }
                            web.evaluateJavascript("window.onProximityChange && window.onProximityChange($isNear)", null)
                        } catch (e: Exception) {}
                    }
                }
            } catch (e: Exception) {}
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun startMesh(id: String) {
        if (!hasCriticalPermissions()) {
            Log.e("MainActivity", "❌ Cannot start mesh")
            runOnUiThread {
                Toast.makeText(this, "⚠️ Bluetooth/Location permission needed", Toast.LENGTH_LONG).show()
            }
            return
        }

        try {
            Log.d("MainActivity", "🔧 Starting Mesh with ID: $id")
            acquireWakeLock()

            if (mesh == null) {
                mesh = MeshManager(this,
                    onPacket = { json ->
                        Log.d("MainActivity", "📥 Received mesh packet")
                        web.post { web.evaluateJavascript("window.onNativeMesh && window.onNativeMesh(${JSONObject.quote(json)})", null) }
                    },
                    onPeer = {
                        Log.d("MainActivity", "👥 New mesh peer discovered")
                        web.post { web.evaluateJavascript("window.onNativePeer && window.onNativePeer()", null) }
                    },
                    onPeerDisconnected = {
                        Log.d("MainActivity", "👋 Mesh peer disconnected")
                        web.post { web.evaluateJavascript("window.onNativePeerDisconnected && window.onNativePeerDisconnected()", null) }
                    },
                    onConnectionStateChanged = { state ->
                        Log.d("MainActivity", "🔗 Connection state: $state")
                        web.post {
                            web.evaluateJavascript("window.onMeshConnectionState && window.onMeshConnectionState('${state.name}')", null)
                        }
                    }
                )
            }
            mesh?.start(id)
            Log.d("MainActivity", "✅ Mesh started")
            runOnUiThread { Toast.makeText(this, "🌐 Mesh Active", Toast.LENGTH_SHORT).show() }
        } catch (e: Exception) {
            Log.e("MainActivity", "❌ Mesh start failed", e)
            runOnUiThread { Toast.makeText(this, "Mesh failed: ${e.message}", Toast.LENGTH_LONG).show() }
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun meshStart(id: String) {
            pendingMeshId = id
            Log.d("MainActivity", "JS requested mesh start: $id")
            if (hasCriticalPermissions()) {
                runOnUiThread { startMesh(id) }
            }
        }

        @JavascriptInterface
        fun meshBroadcast(json: String): Int = try { mesh?.broadcast(json) ?: 0 } catch (e: Exception) { 0 }

        @JavascriptInterface
        fun meshStop() {
            runOnUiThread {
                mesh?.stop()
                releaseWakeLock()
            }
        }

        @JavascriptInterface
        fun meshNodeCount(): Int = mesh?.getEndpointCount() ?: 0

        @JavascriptInterface
        fun getMeshState(): String = mesh?.getConnectionState()?.name ?: "DISCONNECTED"

        @JavascriptInterface
        fun getMeshDebugInfo(): String = mesh?.getDebugInfo() ?: "Mesh not initialized"

        @JavascriptInterface
        fun testMeshConnection(): String {
            return try {
                if (mesh == null) {
                    "❌ Mesh not initialized"
                } else {
                    val state = mesh?.getConnectionState()?.name ?: "UNKNOWN"
                    val endpoints = mesh?.getEndpointCount() ?: 0
                    val advertising = mesh?.isAdvertising() ?: false
                    val discovering = mesh?.isDiscovering() ?: false
                    """
                        State: $state
                        Endpoints: $endpoints
                        Advertising: $advertising
                        Discovering: $discovering
                    """.trimIndent()
                }
            } catch (e: Exception) {
                "❌ Error: ${e.message}"
            }
        }

        @JavascriptInterface
        fun notify(title: String, text: String) {
            try {
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
                val pi = PendingIntent.getActivity(this@MainActivity, 0, Intent(this@MainActivity, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                val n = NotificationCompat.Builder(this@MainActivity, Notifs.CH_MSG)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title).setContentText(text)
                    .setAutoCancel(true).setContentIntent(pi).build()
                NotificationManagerCompat.from(this@MainActivity).notify((System.currentTimeMillis() % 100000).toInt() + 10, n)
            } catch (e: Exception) {}
        }

        @JavascriptInterface
        fun saveFile(name: String, mime: String, b64: String) {
            try {
                val safe = name.replace(Regex("[/:*?\"<>|]"), "_").ifBlank { "file" }
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safe)
                    put(MediaStore.Downloads.MIME_TYPE, mime.ifBlank { "application/octet-stream" })
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri: Uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return
                contentResolver.openOutputStream(uri)?.use { it.write(Base64.decode(b64, Base64.DEFAULT)) }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this@MainActivity, "Save failed", Toast.LENGTH_SHORT).show() }
            }
        }

        @JavascriptInterface
        fun startCallAudio() { runOnUiThread { try { setCallAudioMode(false) } catch (e: Exception) {} } }

        @JavascriptInterface
        fun endCallAudio() { runOnUiThread { try { resetCallAudioMode() } catch (e: Exception) {} } }

        @JavascriptInterface
        fun toggleSpeaker(speakerOn: Boolean) {
            runOnUiThread {
                try {
                    if (isCallActive) {
                        audioManager?.isSpeakerphoneOn = speakerOn
                        isSpeakerOn = speakerOn
                        web.evaluateJavascript("window.onAudioModeChange && window.onAudioModeChange($speakerOn)", null)
                    }
                } catch (e: Exception) {}
            }
        }

        @JavascriptInterface
        fun isSpeakerOn(): Boolean = isSpeakerOn
    }

    override fun onDestroy() {
        try {
            if (isCallActive) resetCallAudioMode()
            mesh?.stop()
            releaseWakeLock()
            web.destroy()
        } catch (e: Exception) {}
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (isCallActive) {
            try {
                val sensor = proximitySensor; val sm = sensorManager
                if (sensor != null && sm != null) sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            } catch (e: Exception) {}
        }
    }
}
