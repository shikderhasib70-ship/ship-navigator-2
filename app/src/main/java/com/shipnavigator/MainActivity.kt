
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
import android.view.View
import android.widget.*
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
    private lateinit var destinationSpinner: Spinner

    private var shipMarker: Marker? = null
    private var shipTrack: Polyline? = null
    private var lastLocation: Location? = null

    private val trackPoints = mutableListOf<GeoPoint>()
    private val waterwayOverlays = mutableListOf<Polyline>()
    private val placeMarkers = mutableListOf<Marker>()

    private var compassText = "Unavailable"
    private var compassEnabled = true
    private var followShip = true
    private var filteredHeading: Float? = null

    private var waterwayRequestRunning = false
    private var locationRequestSignal: CancellationSignal? = null

    private var selectedDestination = 0

    private data class Destination(
        val name: String,
        val latitude: Double,
        val longitude: Double
    )

    private val destinations = listOf(
        Destination("Kolkata", 22.5726, 88.3639),
        Destination("Haldia", 22.0253, 88.0583),
        Destination("Budge Budge", 22.4820, 88.1700),
        Destination("Narayanganj", 23.6238, 90.4990),
        Destination("Chandpur", 23.2330, 90.6630),
        Destination("Hizla", 22.9330, 90.5160),
        Destination("Barisal", 22.7010, 90.3535),
        Destination("Kaukhali", 22.6500, 90.0830),
        Destination("Mongla", 22.4910, 89.5970),
        Destination("Khulna", 22.8456, 89.5403),
        Destination("Chalna", 22.6000, 89.5000),
        Destination("Raimangal", 22.1000, 89.1000)
    )

    companion object {
        private const val GPS_PERMISSION = 100
        private const val MAX_ACCURACY = 75f
        private const val MAX_JUMP_SPEED = 12f

        private val DHAKA = GeoPoint(23.8103, 90.4125)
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
            setPadding(8, 10, 8, 10)
        }

        info = TextView(this).apply {
            text = "GPS: INITIALIZING..."
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(10, 6, 10, 6)
        }

        val destinationRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(5, 3, 5, 3)
            setBackgroundColor(Color.rgb(13, 44, 64))
        }

        val destinationLabel = TextView(this).apply {
            text = "DESTINATION:"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(5, 5, 5, 5)
        }

        destinationSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                destinations.map { it.name }
            )
            setSelection(0)
        }

        val routeButton = Button(this).apply {
            text = "SHOW ROUTE"
            textSize = 10f
            setOnClickListener {
                selectedDestination = destinationSpinner.selectedItemPosition
                showSelectedRoute()
            }
        }

        destinationRow.addView(destinationLabel)

        destinationRow.addView(
            destinationSpinner,
            LinearLayout.LayoutParams(0, 48, 1f)
        )

        destinationRow.addView(routeButton)

        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            setBuiltInZoomControls(true)
            controller.setZoom(7.0)
            controller.setCenter(DHAKA)
        }

        waterwayInfo = TextView(this).apply {
            text = "Map data: OpenStreetMap"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(4, 5, 4, 5)
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(3, 4, 3, 4)
            setBackgroundColor(Color.rgb(7, 27, 44))
        }

        val locationButton = Button(this).apply {
            text = "MY LOCATION"
            textSize = 9f
            setOnClickListener {
                requestGPSPermission()
            }
        }

        val followButton = Button(this).apply {
            text = "FOLLOW: ON"
            textSize = 9f

            setOnClickListener {
                followShip = !followShip

                text = if (followShip) "FOLLOW: ON" else "FOLLOW: OFF"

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
            textSize = 9f

            setOnClickListener {
                compassEnabled = !compassEnabled

                text = if (compassEnabled) "COMPASS: ON" else "COMPASS: OFF"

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
        root.addView(destinationRow)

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

    private fun showSelectedRoute() {
        val destination = destinations[selectedDestination]

        waterwayInfo.text =
            "Loading mapped waterways and places near Dhaka - ${destination.name}..."

        // This displays mapped waterway references in the region.
        // It does not claim a verified navigable ship route.
        fetchRouteArea(destination)
    }

    private fun fetchRouteArea(destination: Destination) {

        if (waterwayRequestRunning) {
            waterwayInfo.text = "Please wait: map data is loading..."
            return
        }

        waterwayRequestRunning = true

        val south = minOf(DHAKA.latitude, destination.latitude) - 0.22
        val north = maxOf(DHAKA.latitude, destination.latitude) + 0.22
        val west = minOf(DHAKA.longitude, destination.longitude) - 0.22
        val east = maxOf(DHAKA.longitude, destination.longitude) + 0.22

        Thread {
            val lines = mutableListOf<Polyline>()
            val markers = mutableListOf<Marker>()
            var error: String? = null

            try {
                val query = """
                    [out:json][timeout:60];
                    (
                      way["waterway"~"^(river|canal)$"]($south,$west,$north,$east);
                      nwr["amenity"="ferry_terminal"]($south,$west,$north,$east);
                      nwr["man_made"~"^(pier|landing_stage)$"]($south,$west,$north,$east);
                      nwr["harbour"="yes"]($south,$west,$north,$east);
                      nwr["place"~"^(city|town|village|hamlet)$"]($south,$west,$north,$east);
                      way["bridge"="yes"]($south,$west,$north,$east);
                    );
                    out center geom;
                """.trimIndent()

                val connection =
                    URL("https://overpass-api.de/api/interpreter")
                        .openConnection() as HttpURLConnection

                connection.requestMethod = "POST"
                connection.connectTimeout = 20000
                connection.readTimeout = 70000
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
                    throw Exception("OSM server: ${connection.responseCode}")
                }

                val response =
                    connection.inputStream.bufferedReader().use {
                        it.readText()
                    }

                connection.disconnect()

                val elements =
                    JSONObject(response).optJSONArray("elements")

                if (elements != null) {

                    var placeCount = 0

                    for (i in 0 until elements.length()) {

                        val element =
                            elements.optJSONObject(i) ?: continue

                        val tags =
                            element.optJSONObject("tags") ?: JSONObject()

                        val name =
                            tags.optString("name", "").trim()

                        val waterway = tags.optString("waterway", "")
                        val amenity = tags.optString("amenity", "")
                        val manMade = tags.optString("man_made", "")
                        val place = tags.optString("place", "")
                        val bridge = tags.optString("bridge", "")
                        val harbour = tags.optString("harbour", "")

                        // Draw actual mapped river and canal geometry.
                        if (waterway == "river" || waterway == "canal") {

                            val geometry =
                                element.optJSONArray("geometry")

                            if (geometry != null && geometry.length() >= 2) {

                                val points = mutableListOf<GeoPoint>()

                                for (j in 0 until geometry.length()) {
                                    val p =
                                        geometry.optJSONObject(j) ?: continue

                                    val lat = p.optDouble("lat", Double.NaN)
                                    val lon = p.optDouble("lon", Double.NaN)

                                    if (
                                        lat.isFinite() &&
                                        lon.isFinite() &&
                                        lat in -90.0..90.0 &&
                                        lon in -180.0..180.0
                                    ) {
                                        points.add(GeoPoint(lat, lon))
                                    }
                                }

                                if (points.size >= 2) {
                                    val line = Polyline().apply {
                                        title = if (name.isNotBlank()) {
                                            "OSM Waterway: $name"
                                        } else {
                                            "OSM Waterway Reference"
                                        }

                                        outlinePaint.color =
                                            Color.rgb(0, 170, 235)

                                        outlinePaint.strokeWidth = 13f
                                        setPoints(points)
                                    }

                                    lines.add(line)
                                }
                            }
                        }

                        // Show named ports, ferry terminals, piers,
                        // bridges, towns and villages.
                        val isImportantPlace =
                            amenity == "ferry_terminal" ||
                            manMade == "pier" ||
                            manMade == "landing_stage" ||
                            harbour == "yes" ||
                            place == "city" ||
                            place == "town" ||
                            place == "village" ||
                            place == "hamlet" ||
                            bridge == "yes"

                        if (isImportantPlace && name.isNotBlank() && placeCount < 350) {

                            var lat = element.optDouble("lat", Double.NaN)
                            var lon = element.optDouble("lon", Double.NaN)

                            val center = element.optJSONObject("center")

                            if (center != null) {
                                lat = center.optDouble("lat", lat)
                                lon = center.optDouble("lon", lon)
                            }

                            if (
                                lat.isFinite() &&
                                lon.isFinite() &&
                                lat in -90.0..90.0 &&
                                lon in -180.0..180.0
                            ) {
                                val category = when {
                                    amenity == "ferry_terminal" -> "Ferry Ghat"
                                    manMade == "pier" -> "Pier / Boat Ghat"
                                    manMade == "landing_stage" -> "Landing Stage"
                                    harbour == "yes" -> "Harbour / Port"
                                    bridge == "yes" -> "Bridge"
                                    else -> place.replaceFirstChar {
                                        it.uppercase()
                                    }
                                }

                                val marker = Marker(map).apply {
                                    position = GeoPoint(lat, lon)
                                    title = name
                                    snippet = category
                                    setAnchor(
                                        Marker.ANCHOR_CENTER,
                                        Marker.ANCHOR_BOTTOM
                                    )
                                }

                                markers.add(marker)
                                placeCount++
                            }
                        }
                    }
                }

            } catch (e: Exception) {
                error = e.message ?: "Map data unavailable"
            }

            runOnUiThread {
                waterwayRequestRunning = false

                if (isFinishing || isDestroyed) return@runOnUiThread

                map.overlays.removeAll(waterwayOverlays)
                map.overlays.removeAll(placeMarkers)

                waterwayOverlays.clear()
                placeMarkers.clear()

                waterwayOverlays.addAll(lines)
                placeMarkers.addAll(markers)

                for (line in lines) {
                    map.overlays.add(0, line)
                }

                for (marker in markers) {
                    map.overlays.add(marker)
                }

                map.invalidate()

                waterwayInfo.text = when {
                    error != null ->
                        "Map data unavailable: $error"

                    lines.isEmpty() && markers.isEmpty() ->
                        "No mapped waterways or places found in this area."

                    else ->
                        "Waterway references: ${lines.size} | Places: ${markers.size} | ${destination.name}"
                }

                // Show the selected destination area.
                val centerLat =
                    (DHAKA.latitude + destination.latitude) / 2.0

                val centerLon =
                    (DHAKA.longitude + destination.longitude) / 2.0

                map.controller.animateTo(
                    GeoPoint(centerLat, centerLon)
                )

                map.controller.setZoom(
                    if (destination.name == "Kolkata") 7.0 else 9.0
                )
            }

        }.start()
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
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)

            val networkEnabled =
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)

            if (!gpsEnabled && !networkEnabled) {
                info.text = "LOCATION DISABLED\nEnable phone location."

                startActivity(
                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                )
                return
            }

            info.text = "GPS: SEARCHING FOR LOCATION..."

            val providers = mutableListOf<String>()

            if (gpsEnabled) providers.add(LocationManager.GPS_PROVIDER)
            if (networkEnabled) providers.add(LocationManager.NETWORK_PROVIDER)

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
                lastLocation = newestLocation
                updateShipPosition(newestLocation!!)
                updateDashboard(newestLocation, true)
            }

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
            }

        } catch (_: SecurityException) {
            info.text = "LOCATION PERMISSION ERROR"
        } catch (e: Exception) {
            info.text = "LOCATION ERROR: ${e.message}"
        }
    }

    private fun requestFreshLocation(providers: List<String>) {

        if (!hasFinePermission() && !hasCoarsePermission()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return

        val provider =
            if (providers.contains(LocationManager.GPS_PROVIDER)) {
                LocationManager.GPS_PROVIDER
            } else {
                LocationManager.NETWORK_PROVIDER
            }

        try {
            locationRequestSignal?.cancel()
            locationRequestSignal = CancellationSignal()

            info.text = "MY LOCATION: REQUESTING FRESH GPS FIX..."

            locationManager.getCurrentLocation(
                provider,
                locationRequestSignal,
                mainExecutor
            ) { location ->

                if (isFinishing || isDestroyed) return@getCurrentLocation

                if (location == null) {
                    info.text = "GPS FIX NOT RECEIVED\nWaiting for GPS..."
                    return@getCurrentLocation
                }

                acceptFreshLocation(location)
            }

        } catch (_: SecurityException) {
            info.text = "LOCATION PERMISSION ERROR"
        } catch (e: Exception) {
            info.text = "LOCATION ERROR: ${e.message}"
        }
    }

    private fun acceptFreshLocation(location: Location) {

        if (!location.hasAccuracy() || location.accuracy > MAX_ACCURACY) {
            info.text = "GPS SIGNAL WEAK\nAccuracy: ${location.accuracy} m"
            return
        }

        lastLocation = location

        updateShipPosition(location)
        updateDashboard(location, false)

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
        ) return

        if (location.accuracy > MAX_ACCURACY) {
            info.text = "GPS: WEAK SIGNAL\nAccuracy: ${location.accuracy} m"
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
    }

    private fun updateShipPosition(location: Location) {

        val point = GeoPoint(location.latitude, location.longitude)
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

    private fun updateDashboard(
        location: Location?,
        isLastKnown: Boolean
    ) {
        if (location == null) {
            info.text = "GPS: WAITING FOR LOCATION..."
            return
        }

        val speedKts =
            if (location.hasSpeed()) location.speed * 1.94384 else 0.0

        val speedKmh =
            if (location.hasSpeed()) location.speed * 3.6 else 0.0

        val accuracy =
            if (location.hasAccuracy()) location.accuracy else 0f

        val cog =
            if (
                location.hasBearing() &&
                location.hasSpeed() &&
                location.speed >= 1.5f
            ) {
                String.format(Locale.US, "%.0f°", location.bearing)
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
                Pair(SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X)

            Surface.ROTATION_180 ->
                Pair(SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y)

            Surface.ROTATION_270 ->
                Pair(SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X)

            else ->
                Pair(SensorManager.AXIS_X, SensorManager.AXIS_Y)
        }

        SensorManager.remapCoordinateSystem(
            rotation,
            axes.first,
            axes.second,
            adjusted
        )

        SensorManager.getOrientation(adjusted, orientation)

        val heading =
            (Math.toDegrees(orientation[0].toDouble()).toFloat() + 360f) % 360f

        val old = filteredHeading

        filteredHeading = if (old == null) {
            heading
        } else {
            val difference = ((heading - old + 540f) % 360f) - 180f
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

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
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
        } catch (_: Exception) {}

        sensorManager.unregisterListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        map.onDetach()
    }
}
