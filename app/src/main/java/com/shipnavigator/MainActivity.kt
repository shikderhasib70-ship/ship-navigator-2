
package com.shipnavigator

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.view.Gravity
import android.view.Surface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity(), LocationListener, SensorEventListener {

    private lateinit var map: MapView
    private lateinit var info: TextView
    private lateinit var waterwayInfo: TextView
    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager

    private var shipMarker: Marker? = null
    private var shipTrack: Polyline? = null
    private var lastLocation: Location? = null

    private val trackPoints = mutableListOf<GeoPoint>()
    private val waterwayOverlays = mutableListOf<Polyline>()

    private var compassText = "Unavailable"
    private var compassEnabled = true
    private var followShip = true
    private var filteredHeading: Float? = null

    private var waterwayRequestRunning = false
    private var lastWaterwayFetchTime = 0L
    private var lastWaterwayFetchLocation: Location? = null

    private var locationRequestRunning = false
    private var locationRequestSignal: CancellationSignal? = null

    companion object {
        private const val GPS_PERMISSION = 100
        private const val MAX_ACCURACY = 75f
        private const val MAX_JUMP_SPEED = 12f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Configuration.getInstance().userAgentValue =
            "ShipNavigator/1.0 ($packageName)"

        locationManager =
            getSystemService(Context.LOCATION_SERVICE) as LocationManager

        sensorManager =
            getSystemService(Context.SENSOR_SERVICE) as SensorManager

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(7, 27, 44))
        }

        val title = TextView(this).apply {
            text = "⚓ SHIP NAVIGATOR"
            textSize = 21f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(10, 12, 10, 12)
        }

        info = TextView(this).apply {
            text = "GPS: INITIALIZING..."
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(10, 8, 10, 8)
        }

        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            setBuiltInZoomControls(true)
            controller.setZoom(7.0)
            controller.setCenter(GeoPoint(23.6850, 90.3563))
        }

        waterwayInfo = TextView(this).apply {
            text = "Waterways: Waiting for GPS"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(4, 5, 4, 5)
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(45, 5, 3, 5)
            setBackgroundColor(Color.rgb(7, 27, 44))
        }

        val locationButton = Button(this).apply {
            text = "MY LOCATION"
            textSize = 10f
            setOnClickListener {
                requestGPSPermission()
            }
        }

        val followButton = Button(this).apply {
            text = "FOLLOW: ON"
            textSize = 10f

            setOnClickListener {
                followShip = !followShip

                text = if (followShip) {
                    "FOLLOW: ON"
                } else {
                    "FOLLOW: OFF"
                }

                if (followShip) {
                    lastLocation?.let {
                        map.controller.animateTo(
                            GeoPoint(it.latitude, it.longitude)
                        )
                    }
                }
            }
        }

        val compassButton = Button(this).apply {
            text = "COMPASS: ON"
            textSize = 10f

            setOnClickListener {
                compassEnabled = !compassEnabled

                text = if (compassEnabled) {
                    "COMPASS: ON"
                } else {
                    "COMPASS: OFF"
                }

                if (compassEnabled) {
                    startCompass()
                } else {
                    sensorManager.unregisterListener(this@MainActivity)
                    compassText = "OFF"
                }

                updateDashboard(lastLocation, false)
            }
        }

        buttons.addView(locationButton)
        buttons.addView(followButton)
        buttons.addView(compassButton)

        root.addView(title)
        root.addView(info)

        root.addView(
            map,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        root.addView(waterwayInfo)
        root.addView(buttons)

        setContentView(root)

        requestGPSPermission()
    }

    private fun hasFinePermission(): Boolean {
        return ActivityCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasCoarsePermission(): Boolean {
        return ActivityCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestGPSPermission() {

        if (!hasFinePermission() && !hasCoarsePermission()) {

            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                GPS_PERMISSION
            )

            return
        }

        startGPS(true)
    }

    private fun startGPS(requestFresh: Boolean = false) {

        if (!hasFinePermission() && !hasCoarsePermission()) {
            info.text = "LOCATION PERMISSION REQUIRED"
            return
        }

        try {
            locationManager.removeUpdates(this)

            val gpsEnabled =
                locationManager.isProviderEnabled(
                    LocationManager.GPS_PROVIDER
                )

            val networkEnabled =
                locationManager.isProviderEnabled(
                    LocationManager.NETWORK_PROVIDER
                )

            if (!gpsEnabled && !networkEnabled) {

                info.text =
                    "LOCATION DISABLED\nPlease enable phone location."

                startActivity(
                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                )

                return
            }

            info.text = "GPS: SEARCHING FOR LOCATION..."

            val providers = mutableListOf<String>()

            if (gpsEnabled) {
                providers.add(LocationManager.GPS_PROVIDER)
            }

            if (networkEnabled) {
                providers.add(LocationManager.NETWORK_PROVIDER)
            }

            // Show a recent last-known position while waiting.
            var newestLocation: Location? = null

            for (provider in providers) {

                val old = try {
                    locationManager.getLastKnownLocation(provider)
                } catch (_: Exception) {
                    null
                }

                if (old != null) {

                    val age = System.currentTimeMillis() - old.time

                    if (
                        age in 0..120000 &&
                        old.hasAccuracy() &&
                        old.accuracy <= MAX_ACCURACY
                    ) {
                        if (
                            newestLocation == null ||
                            old.time > newestLocation!!.time
                        ) {
                            newestLocation = old
                        }
                    }
                }
            }

            if (newestLocation != null && lastLocation == null) {
                val current = newestLocation!!
                lastLocation = current
                updateShipPosition(current)
                updateDashboard(current, true)
            }

            // Register continuous location updates.
            for (provider in providers) {
                try {
                    locationManager.requestLocationUpdates(
                        provider,
                        2000L,
                        0f,
                        this
                    )
                } catch (_: SecurityException) {
                    info.text = "LOCATION PERMISSION ERROR"
                }
            }

            if (requestFresh) {
                requestFreshLocation(providers)
            } else if (newestLocation == null) {
                info.text =
                    "GPS: WAITING FOR NEW FIX\nKeep phone near open sky."
            }

        } catch (_: SecurityException) {
            info.text = "LOCATION PERMISSION ERROR"
        } catch (e: Exception) {
            info.text = "LOCATION ERROR: ${e.message}"
        }
    }

    // Ask Android for a fresh location when MY LOCATION is pressed.
    private fun requestFreshLocation(providers: List<String>) {

        if (!hasFinePermission() && !hasCoarsePermission()) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {

            val provider =
                if (providers.contains(LocationManager.GPS_PROVIDER)) {
                    LocationManager.GPS_PROVIDER
                } else {
                    LocationManager.NETWORK_PROVIDER
                }

            try {
                locationRequestSignal?.cancel()
                locationRequestSignal = CancellationSignal()
                locationRequestRunning = true

                info.text = "MY LOCATION: REQUESTING FRESH GPS FIX..."

                locationManager.getCurrentLocation(
                    provider,
                    locationRequestSignal,
                    mainExecutor
                ) { location ->

                    locationRequestRunning = false

                    if (isFinishing || isDestroyed) return@getCurrentLocation

                    if (location == null) {
                        info.text =
                            "GPS FIX NOT RECEIVED\nWaiting for continuous GPS..."
                        return@getCurrentLocation
                    }

                    acceptFreshLocation(location)
                }

            } catch (_: SecurityException) {
                locationRequestRunning = false
                info.text = "LOCATION PERMISSION ERROR"
            } catch (e: Exception) {
                locationRequestRunning = false
                info.text = "LOCATION ERROR: ${e.message}"
            }

        } else {
            info.text =
                "GPS: REQUESTING LOCATION...\nWaiting for a fresh GPS update."
        }
    }

    private fun acceptFreshLocation(location: Location) {

        if (!location.hasAccuracy() || location.accuracy > MAX_ACCURACY) {
            info.text =
                "GPS SIGNAL WEAK\nAccuracy: ${location.accuracy} m"
            return
        }

        lastLocation = location

        updateShipPosition(location)
        updateDashboard(location, false)
        fetchWaterways(location)

        // Always move the map to the fresh position on button press.
        map.controller.animateTo(
            GeoPoint(location.latitude, location.longitude)
        )
        map.controller.setZoom(16.0)
        map.invalidate()
    }

    override fun onLocationChanged(location: Location) {

        if (
            !location.latitude.isFinite() ||
            !location.longitude.isFinite() ||
            location.latitude !in -90.0..90.0 ||
            location.longitude !in -180.0..180.0 ||
            !location.hasAccuracy()
        ) {
            return
        }

        if (location.accuracy > MAX_ACCURACY) {
            info.text =
                "GPS: WEAK SIGNAL\nAccuracy: ${location.accuracy} m"
            return
        }

        val previous = lastLocation

        if (previous != null) {

            if (location.time <= previous.time) return

            val elapsed =
                (location.time - previous.time) / 1000f

            if (elapsed <= 0f) return

            val distance = previous.distanceTo(location)

            val allowed =
                elapsed * MAX_JUMP_SPEED +
                previous.accuracy +
                location.accuracy +
                30f

            if (distance > allowed) {
                info.text = "GPS: POSITION JUMP DETECTED"
                return
            }
        }

        lastLocation = location

        updateShipPosition(location)
        updateDashboard(location, false)
        fetchWaterways(location)
    }

    private fun updateShipPosition(location: Location) {

        val point = GeoPoint(
            location.latitude,
            location.longitude
        )

        val previousPoint = trackPoints.lastOrNull()

        var addPoint = previousPoint == null

        if (previousPoint != null) {

            val distance = FloatArray(1)

            Location.distanceBetween(
                previousPoint.latitude,
                previousPoint.longitude,
                point.latitude,
                point.longitude,
                distance
            )

            addPoint = distance[0] >= 5f
        }

        if (addPoint) {

            trackPoints.add(point)

            if (shipTrack == null) {

                shipTrack = Polyline().apply {
                    title = "Actual GPS Ship Track"
                    outlinePaint.color = Color.rgb(255, 190, 0)
                    outlinePaint.strokeWidth = 18f
                }

                map.overlays.add(shipTrack)
            }

            shipTrack?.setPoints(trackPoints)
        }

        if (shipMarker == null) {

            shipMarker = Marker(map).apply {
                title = "Ship GPS Position"

                setAnchor(
                    Marker.ANCHOR_CENTER,
                    Marker.ANCHOR_CENTER
                )

                position = point
            }

            map.overlays.add(shipMarker)

        } else {
            shipMarker?.position = point
        }

        if (
            location.hasBearing() &&
            location.hasSpeed() &&
            location.speed >= 1.5f
        ) {
            shipMarker?.rotation = location.bearing
        }

        if (followShip) {
            map.controller.animateTo(point)
        }

        map.invalidate()
    }

    private fun fetchWaterways(location: Location) {

        val now = System.currentTimeMillis()

        if (waterwayRequestRunning) return

        val previous = lastWaterwayFetchLocation

        if (previous != null) {

            val moved = previous.distanceTo(location)
            val elapsed = now - lastWaterwayFetchTime

            if (moved < 3000f && elapsed < 120000L) {
                return
            }
        }

        waterwayRequestRunning = true

        waterwayInfo.text =
            "Waterways: Loading OpenStreetMap data..."

        Thread {

            val lines = mutableListOf<Polyline>()
            var error: String? = null

            try {

                val lat = location.latitude
                val lon = location.longitude

                val south = lat - 0.04
                val north = lat + 0.04
                val west = lon - 0.04
                val east = lon + 0.04

                val query = """
                    [out:json][timeout:25];
                    way["waterway"~"^(river|canal|stream)$"](
                    $south,$west,$north,$east);
                    out geom;
                """.trimIndent()

                val connection =
                    URL("https://overpass-api.de/api/interpreter")
                        .openConnection() as HttpURLConnection

                connection.requestMethod = "POST"
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.doOutput = true

                connection.setRequestProperty(
                    "User-Agent",
                    "ShipNavigator/1.0 ($packageName)"
                )

                connection.setRequestProperty(
                    "Content-Type",
                    "application/x-www-form-urlencoded"
                )

                val body =
                    "data=" + URLEncoder.encode(query, "UTF-8")

                connection.outputStream.use {
                    it.write(body.toByteArray(Charsets.UTF_8))
                }

                if (connection.responseCode != 200) {
                    throw Exception(
                        "Server response ${connection.responseCode}"
                    )
                }

                val response =
                    connection.inputStream.bufferedReader().use {
                        it.readText()
                    }

                connection.disconnect()

                val json = JSONObject(response)
                val elements = json.optJSONArray("elements")

                if (elements != null) {

                    for (i in 0 until elements.length()) {

                        val element =
                            elements.optJSONObject(i) ?: continue

                        val geometry =
                            element.optJSONArray("geometry") ?: continue

                        if (geometry.length() < 2) continue

                        val points = mutableListOf<GeoPoint>()

                        for (j in 0 until geometry.length()) {

                            val item =
                                geometry.optJSONObject(j) ?: continue

                            val pLat =
                                item.optDouble("lat", Double.NaN)

                            val pLon =
                                item.optDouble("lon", Double.NaN)

                            if (
                                pLat.isFinite() &&
                                pLon.isFinite() &&
                                pLat in -90.0..90.0 &&
                                pLon in -180.0..180.0
                            ) {
                                points.add(GeoPoint(pLat, pLon))
                            }
                        }

                        if (points.size >= 2) {

                            val tags =
                                element.optJSONObject("tags")

                            val name =
                                tags?.optString("name")
                                    ?.takeIf { it.isNotBlank() }
                                    ?: "Waterway"

                            val line = Polyline().apply {
                                title = "OSM River Reference: $name"
                                outlinePaint.color =
                                    Color.rgb(0, 170, 220)
                                outlinePaint.strokeWidth = 12f
                                setPoints(points)
                            }

                            lines.add(line)
                        }
                    }
                }

                lastWaterwayFetchTime = System.currentTimeMillis()
                lastWaterwayFetchLocation = Location(location)

            } catch (e: Exception) {
                error = e.message ?: "Data unavailable"
            }

            runOnUiThread {

                waterwayRequestRunning = false

                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }

                map.overlays.removeAll(waterwayOverlays)
                waterwayOverlays.clear()

                waterwayOverlays.addAll(lines)

                // River reference below GPS track.
                for (line in lines) {
                    map.overlays.add(0, line)
                }

                map.invalidate()

                waterwayInfo.text = when {
                    error != null ->
                        "Waterways: Data unavailable"

                    lines.isEmpty() ->
                        "Waterways: No mapped river found"

                    else ->
                        "OSM River Reference: ${lines.size} lines | PORT: LEFT | STBD: RIGHT"
                }
            }

        }.start()
    }

    private fun updateDashboard(
        location: Location?,
        isLastKnown: Boolean
    ) {

        if (location == null) {
            info.text = "GPS: WAITING FOR LOCATION..."
            return
        }

        val speedKts =
            if (location.hasSpeed()) {
                location.speed * 1.94384
            } else 0.0

        val speedKmh =
            if (location.hasSpeed()) {
                location.speed * 3.6
            } else 0.0

        val accuracy =
            if (location.hasAccuracy()) {
                location.accuracy
            } else 0f

        val cog =
            if (
                location.hasBearing() &&
                location.hasSpeed() &&
                location.speed >= 1.5f
            ) {
                String.format(
                    Locale.US,
                    "%.0f°",
                    location.bearing
                )
            } else {
                "Unavailable"
            }

        val status = when {
            isLastKnown -> "LAST KNOWN POSITION"
            accuracy <= 20f -> "GPS: GOOD"
            else -> "GPS: ACTIVE / MODERATE"
        }

        val gpsTime = SimpleDateFormat(
            "dd-MM-yyyy HH:mm:ss",
            Locale.US
        ).format(Date(location.time))

        info.text = """
            $status
            Latitude: ${String.format(Locale.US, "%.6f", location.latitude)}
            Longitude: ${String.format(Locale.US, "%.6f", location.longitude)}
            Accuracy: ${String.format(Locale.US, "%.1f", accuracy)} m
            Speed: ${String.format(Locale.US, "%.2f", speedKts)} KTS
            Speed: ${String.format(Locale.US, "%.2f", speedKmh)} KM/H
            GPS COG: $cog
            Phone Compass: ${if (compassEnabled) compassText else "OFF"}
            GPS Time: $gpsTime
            PORT: LEFT | STARBOARD: RIGHT
        """.trimIndent()
    }

    private fun startCompass() {

        sensorManager.unregisterListener(this)

        if (!compassEnabled) return

        val sensor = sensorManager.getDefaultSensor(
            Sensor.TYPE_ROTATION_VECTOR
        )

        if (sensor == null) {
            compassText = "Sensor unavailable"
            updateDashboard(lastLocation, false)
            return
        }

        sensorManager.registerListener(
            this,
            sensor,
            SensorManager.SENSOR_DELAY_UI
        )
    }

    override fun onSensorChanged(event: SensorEvent?) {

        if (!compassEnabled || event == null) return

        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return

        val rotation = FloatArray(9)
        val adjusted = FloatArray(9)
        val orientation = FloatArray(3)

        SensorManager.getRotationMatrixFromVector(
            rotation,
            event.values
        )

        val axes = when (windowManager.defaultDisplay.rotation) {

            Surface.ROTATION_90 ->
                Pair(
                    SensorManager.AXIS_Y,
                    SensorManager.AXIS_MINUS_X
                )

            Surface.ROTATION_180 ->
                Pair(
                    SensorManager.AXIS_MINUS_X,
                    SensorManager.AXIS_MINUS_Y
                )

            Surface.ROTATION_270 ->
                Pair(
                    SensorManager.AXIS_MINUS_Y,
                    SensorManager.AXIS_X
                )

            else ->
                Pair(
                    SensorManager.AXIS_X,
                    SensorManager.AXIS_Y
                )
        }

        SensorManager.remapCoordinateSystem(
            rotation,
            axes.first,
            axes.second,
            adjusted
        )

        SensorManager.getOrientation(
            adjusted,
            orientation
        )

        val heading =
            (Math.toDegrees(
                orientation[0].toDouble()
            ).toFloat() + 360f) % 360f

        val old = filteredHeading

        filteredHeading = if (old == null) {
            heading
        } else {

            val difference =
                ((heading - old + 540f) % 360f) - 180f

            (old + difference * 0.18f + 360f) % 360f
        }

        val finalHeading = filteredHeading ?: heading

        val direction = when {
            finalHeading < 22.5f || finalHeading >= 337.5f -> "N"
            finalHeading < 67.5f -> "NE"
            finalHeading < 112.5f -> "E"
            finalHeading < 157.5f -> "SE"
            finalHeading < 202.5f -> "S"
            finalHeading < 247.5f -> "SW"
            finalHeading < 292.5f -> "W"
            else -> "NW"
        }

        compassText = String.format(
            Locale.US,
            "%.0f° %s",
            finalHeading,
            direction
        )

        updateDashboard(lastLocation, false)
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {
        if (
            sensor?.type == Sensor.TYPE_ROTATION_VECTOR &&
            accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE
        ) {
            compassText = "Calibrate phone"
            updateDashboard(lastLocation, false)
        }
    }

    override fun onStatusChanged(
        provider: String?,
        status: Int,
        extras: Bundle?
    ) {}

    override fun onProviderEnabled(provider: String) {
        startGPS()
    }

    override fun onProviderDisabled(provider: String) {
        info.text = "LOCATION PROVIDER DISABLED"
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode == GPS_PERMISSION) {
            if (hasFinePermission() || hasCoarsePermission()) {
                startGPS(true)
            } else {
                info.text = "LOCATION PERMISSION DENIED"
            }
        }
    }

    override fun onResume() {
        super.onResume()

        map.onResume()
        startCompass()

        if (hasFinePermission() || hasCoarsePermission()) {
            startGPS()
        }
    }

    override fun onPause() {
        super.onPause()

        map.onPause()

        try {
            locationManager.removeUpdates(this)
            locationRequestSignal?.cancel()
            locationRequestRunning = false
        } catch (_: Exception) {}

        sensorManager.unregisterListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        map.onDetach()
    }
}
