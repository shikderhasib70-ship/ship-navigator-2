
package com.shipnavigator

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.BitmapDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.Surface
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.app.ActivityCompat
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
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
    private lateinit var destinationSpinner: Spinner
    private lateinit var followButton: Button

    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager

    private var shipMarker: Marker? = null
    private var shipTrack: Polyline? = null

    private var lastLocation: Location? = null
    private val trackPoints = mutableListOf<GeoPoint>()

    private val routeOverlays = mutableListOf<Overlay>()

    private var followShip = false
    private var compassEnabled = true
    private var recenterOnNextFix = false

    private var compassText = "Unavailable"
    private var filteredHeading: Float? = null

    private var waterwayRequestRunning = false
    private var lastWaterwayFetchTime = 0L
    private var lastWaterwayFetchLocation: Location? = null

    private val dhaka = Destination(
        "Dhaka",
        23.8103,
        90.4125
    )

    private val destinations = listOf(
        Destination("Kolkata", 22.5726, 88.3639),
        Destination("Haldia", 22.0253, 88.0583),
        Destination("Budge Budge", 22.4825, 88.1700),
        Destination("Narayanganj", 23.6238, 90.4990),
        Destination("Chandpur", 23.2333, 90.6500),
        Destination("Hizla", 22.9500, 90.5000),
        Destination("Barisal", 22.7010, 90.3535),
        Destination("Kaukhali", 22.6330, 90.0830),
        Destination("Mongla", 21.6530, 89.6000),
        Destination("Khulna", 22.8456, 89.5403),
        Destination("Chalna", 22.5350, 89.5300),
        Destination("Raimangal", 22.1000, 89.1500)
    )

    data class Destination(
        val name: String,
        val lat: Double,
        val lon: Double
    )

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

        createInterface()
        requestGPSPermission()
    }

    private fun createInterface() {

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(7, 25, 42))
        }

        val title = TextView(this).apply {
            text = "⚓ SHIP NAVIGATOR"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(8, 10, 8, 10)
        }

        info = TextView(this).apply {
            text = "GPS: WAITING..."
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(10, 7, 10, 7)
        }

        // Destination selection
        val destinationRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(6, 4, 6, 4)
            setBackgroundColor(Color.rgb(12, 43, 62))
        }

        destinationSpinner = Spinner(this)

        val names = destinations.map { it.name }

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            names
        )

        adapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item
        )

        destinationSpinner.adapter = adapter

        val routeButton = Button(this).apply {
            text = "SHOW ROUTE"
            textSize = 10f

            setOnClickListener {
                showSelectedRoute()
            }
        }

        destinationRow.addView(
            destinationSpinner,
            LinearLayout.LayoutParams(0, 48, 1f)
        )

        destinationRow.addView(
            routeButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                48
            )
        )

        // Map
        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            setBuiltInZoomControls(true)

            controller.setZoom(7.0)
            controller.setCenter(
                GeoPoint(dhaka.lat, dhaka.lon)
            )
        }

        // Finger movement disables automatic following.
        map.setOnTouchListener { _, event ->
            if (
                event.action == android.view.MotionEvent.ACTION_DOWN ||
                event.action == android.view.MotionEvent.ACTION_MOVE
            ) {
                if (followShip) {
                    followShip = false
                    followButton.text = "FOLLOW: OFF"
                }
            }
            false
        }

        waterwayInfo = TextView(this).apply {
            text = "Waterways: Waiting"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(5, 5, 5, 5)
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(4, 4, 4, 4)
        }

        val locationButton = Button(this).apply {
            text = "MY LOCATION"
            textSize = 9f

            setOnClickListener {
                myLocation()
            }
        }

        followButton = Button(this).apply {
            text = "FOLLOW: OFF"
            textSize = 9f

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
            textSize = 9f

            setOnClickListener {
                compassEnabled = !compassEnabled

                if (compassEnabled) {
                    text = "COMPASS: ON"
                    startCompass()
                } else {
                    text = "COMPASS: OFF"
                    sensorManager.unregisterListener(this@MainActivity)
                    compassText = "OFF"
                }

                updateDashboard(lastLocation, false)
            }
        }

        buttons.addView(
            locationButton,
            LinearLayout.LayoutParams(0, 48, 1f)
        )

        buttons.addView(
            followButton,
            LinearLayout.LayoutParams(0, 48, 1f)
        )

        buttons.addView(
            compassButton,
            LinearLayout.LayoutParams(0, 48, 1f)
        )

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
    }

    // GPS permissions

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

        startGPS()
    }

    private fun startGPS() {

        if (!hasFinePermission() && !hasCoarsePermission()) {
            info.text = "GPS PERMISSION REQUIRED"
            return
        }

        try {
            val gpsEnabled =
                locationManager.isProviderEnabled(
                    LocationManager.GPS_PROVIDER
                )

            val networkEnabled =
                locationManager.isProviderEnabled(
                    LocationManager.NETWORK_PROVIDER
                )

            if (!gpsEnabled && !networkEnabled) {
                info.text = "LOCATION IS DISABLED"

                startActivity(
                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                )

                return
            }

            val providers = mutableListOf<String>()

            if (gpsEnabled) {
                providers.add(LocationManager.GPS_PROVIDER)
            }

            if (networkEnabled) {
                providers.add(LocationManager.NETWORK_PROVIDER)
            }

            for (provider in providers) {
                try {
                    locationManager.requestLocationUpdates(
                        provider,
                        2000L,
                        0f,
                        this
                    )
                } catch (_: Exception) {}
            }

            info.text = "GPS: SEARCHING..."

        } catch (_: SecurityException) {
            info.text = "GPS PERMISSION ERROR"
        } catch (e: Exception) {
            info.text = "GPS ERROR: ${e.message}"
        }
    }

    // MY LOCATION: one-time recenter only.

    private fun myLocation() {

        if (!hasFinePermission() && !hasCoarsePermission()) {
            requestGPSPermission()
            return
        }

        followShip = false
        followButton.text = "FOLLOW: OFF"

        recenterOnNextFix = true

        val provider = try {
            if (
                locationManager.isProviderEnabled(
                    LocationManager.GPS_PROVIDER
                )
            ) {
                LocationManager.GPS_PROVIDER
            } else {
                LocationManager.NETWORK_PROVIDER
            }
        } catch (_: Exception) {
            info.text = "LOCATION PROVIDER ERROR"
            return
        }

        try {
            info.text = "MY LOCATION: GETTING GPS..."

            if (Build.VERSION.SDK_INT >= 30) {

                locationManager.getCurrentLocation(
                    provider,
                    null,
                    mainExecutor
                ) { location ->

                    if (location == null) {
                        info.text = "GPS FIX NOT RECEIVED"
                        return@getCurrentLocation
                    }

                    acceptLocation(location)
                }

            } else {

                locationManager.requestSingleUpdate(
                    provider,
                    this,
                    Looper.getMainLooper()
                )
            }

        } catch (_: SecurityException) {
            info.text = "LOCATION PERMISSION ERROR"
        } catch (e: Exception) {
            info.text = "LOCATION ERROR: ${e.message}"
        }
    }

    // GPS update

    override fun onLocationChanged(location: Location) {

        if (
            !location.latitude.isFinite() ||
            !location.longitude.isFinite() ||
            location.latitude !in -90.0..90.0 ||
            location.longitude !in -180.0..180.0
        ) return

        if (location.accuracy <= 0f) return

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

        acceptLocation(location)
    }

    private fun acceptLocation(location: Location) {

        lastLocation = location

        updateShipPosition(location)
        updateDashboard(location, false)

        fetchWaterways(location)

        if (recenterOnNextFix) {

            recenterOnNextFix = false

            map.controller.animateTo(
                GeoPoint(location.latitude, location.longitude)
            )

            map.controller.setZoom(16.0)
            map.invalidate()
        }
    }

    // Small red triangular ship pointer.

    private fun createShipIcon(): BitmapDrawable {

        val size = 48

        val bitmap = Bitmap.createBitmap(
            size,
            size,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(bitmap)

        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }

        val red = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.RED
            style = Paint.Style.FILL
        }

        val whiteBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        val path = Path().apply {
            moveTo(24f, 3f)
            lineTo(43f, 43f)
            lineTo(24f, 34f)
            lineTo(5f, 43f)
            close()
        }

        canvas.drawPath(path, shadow)
        canvas.drawPath(path, red)
        canvas.drawPath(path, whiteBorder)

        return BitmapDrawable(resources, bitmap)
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
                    title = "Actual GPS Track"
                    outlinePaint.color =
                        Color.rgb(255, 190, 0)
                    outlinePaint.strokeWidth = 14f
                }

                map.overlays.add(shipTrack)
            }

            shipTrack?.setPoints(trackPoints)
        }

        if (shipMarker == null) {

            val marker = Marker(map).apply {
                title = "Ship Position"
                icon = createShipIcon()

                setAnchor(
                    Marker.ANCHOR_CENTER,
                    Marker.ANCHOR_CENTER
                )

                position = point
            }

            shipMarker = marker
            map.overlays.add(marker)

        } else {

            shipMarker?.position = point
        }

        // Phone heading controls the pointer direction.
        filteredHeading?.let {
            shipMarker?.rotation = it
        }

        // Map follows only when FOLLOW is ON.
        if (followShip) {
            map.controller.animateTo(point)
        }

        map.invalidate()
    }

    // Destination and OSM waterway area.

    private fun showSelectedRoute() {

        val selected = destinations.getOrNull(
            destinationSpinner.selectedItemPosition
        ) ?: return

        waterwayInfo.text =
            "Loading waterways and places for ${selected.name}..."

        val centerLat = (dhaka.lat + selected.lat) / 2.0
        val centerLon = (dhaka.lon + selected.lon) / 2.0

        map.controller.setZoom(7.0)

        map.controller.animateTo(
            GeoPoint(centerLat, centerLon)
        )

        fetchDestinationArea(selected)
    }

    private fun fetchDestinationArea(destination: Destination) {

        if (waterwayRequestRunning) {
            waterwayInfo.text =
                "Please wait: previous map request is running"
            return
        }

        waterwayRequestRunning = true

        Thread {

            val newOverlays = mutableListOf<Overlay>()
            var error: String? = null
            var riverCount = 0
            var placeCount = 0

            try {

                val south =
                    minOf(dhaka.lat, destination.lat) - 0.22

                val north =
                    maxOf(dhaka.lat, destination.lat) + 0.22

                val west =
                    minOf(dhaka.lon, destination.lon) - 0.22

                val east =
                    maxOf(dhaka.lon, destination.lon) + 0.22

                val query = """
                    [out:json][timeout:40];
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
                connection.readTimeout = 50000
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
                        "OSM server: ${connection.responseCode}"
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

                        val tags =
                            element.optJSONObject("tags")

                        val type =
                            tags?.optString("waterway", "") ?: ""

                        val name =
                            tags?.optString("name", "")
                                ?.takeIf { it.isNotBlank() }
                                ?: "Unnamed OSM feature"

                        // River and canal geometry
                        if (
                            type == "river" ||
                            type == "canal"
                        ) {

                            val geometry =
                                element.optJSONArray("geometry")
                                    ?: continue

                            if (geometry.length() < 2) continue

                            val points = mutableListOf<GeoPoint>()

                            for (j in 0 until geometry.length()) {

                                val item =
                                    geometry.optJSONObject(j) ?: continue

                                val lat =
                                    item.optDouble("lat", Double.NaN)

                                val lon =
                                    item.optDouble("lon", Double.NaN)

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
                                    title = "OSM Waterway: $name"

                                    outlinePaint.color =
                                        Color.rgb(0, 175, 235)

                                    outlinePaint.strokeWidth = 18f

                                    setPoints(points)
                                }

                                newOverlays.add(line)
                                riverCount++
                            }

                            continue
                        }

                        // Named places, ports, terminals and bridges
                        val lat: Double
                        val lon: Double

                        if (
                            element.has("lat") &&
                            element.has("lon")
                        ) {

                            lat = element.optDouble("lat")
                            lon = element.optDouble("lon")

                        } else {

                            val center =
                                element.optJSONObject("center")
                                    ?: continue

                            lat = center.optDouble("lat", Double.NaN)
                            lon = center.optDouble("lon", Double.NaN)
                        }

                        if (
                            !lat.isFinite() ||
                            !lon.isFinite() ||
                            lat !in -90.0..90.0 ||
                            lon !in -180.0..180.0
                        ) continue

                        val featureType = when {

                            tags?.optString("amenity") ==
                                "ferry_terminal" -> "Ferry Terminal"

                            tags?.optString("man_made") ==
                                "pier" -> "Pier"

                            tags?.optString("man_made") ==
                                "landing_stage" -> "Landing Stage"

                            tags?.optString("harbour") ==
                                "yes" -> "Harbour"

                            tags?.optString("bridge") ==
                                "yes" -> "Bridge"

                            else -> tags?.optString("place", "Place")
                                ?: "Place"
                        }

                        val marker = Marker(map).apply {

                            position = GeoPoint(lat, lon)

                            title = name
                            snippet = featureType

                            setAnchor(
                                Marker.ANCHOR_CENTER,
                                Marker.ANCHOR_BOTTOM
                            )
                        }

                        newOverlays.add(marker)
                        placeCount++

                        if (placeCount >= 350) break
                    }
                }

            } catch (e: Exception) {
                error = e.message ?: "OSM data unavailable"
            }

            runOnUiThread {

                waterwayRequestRunning = false

                if (isFinishing || isDestroyed) return@runOnUiThread

                map.overlays.removeAll(routeOverlays)
                routeOverlays.clear()

                routeOverlays.addAll(newOverlays)

                for (overlay in routeOverlays) {
                    map.overlays.add(0, overlay)
                }

                // Dhaka marker
                val startMarker = Marker(map).apply {
                    position = GeoPoint(dhaka.lat, dhaka.lon)
                    title = "Dhaka"
                    snippet = "Selected route starting reference"
                }

                // Destination marker
                val endMarker = Marker(map).apply {
                    position = GeoPoint(
                        destination.lat,
                        destination.lon
                    )
                    title = destination.name
                    snippet = "Selected destination"
                }

                routeOverlays.add(startMarker)
                routeOverlays.add(endMarker)

                map.overlays.add(startMarker)
                map.overlays.add(endMarker)

                map.invalidate()

                waterwayInfo.text = when {
                    error != null ->
                        "OSM: Data unavailable - try again later"

                    else ->
                        "Waterway references: $riverCount | Places/features: $placeCount"
                }

                // Restore ship marker above reference overlays.
                shipMarker?.let {
                    map.overlays.remove(it)
                    map.overlays.add(it)
                }

                shipTrack?.let {
                    map.overlays.remove(it)
                    map.overlays.add(it)
                }

                map.invalidate()
            }

        }.start()
    }

    // Dashboard

    private fun updateDashboard(
        location: Location?,
        isLastKnown: Boolean
    ) {

        if (location == null) {
            info.text = "GPS: WAITING..."
            return
        }

        val speedKts =
            location.speed * 1.94384

        val speedKmh =
            location.speed * 3.6

        val cog = if (
            Build.VERSION.SDK_INT >= 26 &&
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

        val status = if (isLastKnown) {
            "LAST KNOWN POSITION"
        } else if (location.accuracy <= 20f) {
            "GPS: GOOD"
        } else {
            "GPS: ACTIVE / MODERATE"
        }

        val gpsTime = SimpleDateFormat(
            "dd-MM-yyyy HH:mm:ss",
            Locale.US
        ).format(Date(location.time))

        info.text = """
            $status
            LAT: ${String.format(Locale.US, "%.6f", location.latitude)}
            LON: ${String.format(Locale.US, "%.6f", location.longitude)}
            ACCURACY: ${String.format(Locale.US, "%.1f", location.accuracy)} m
            SPEED: ${String.format(Locale.US, "%.2f", speedKts)} KTS
            SPEED: ${String.format(Locale.US, "%.2f", speedKmh)} KM/H
            GPS COG: $cog
            PHONE DIRECTION: $compassText
            GPS TIME: $gpsTime
        """.trimIndent()
    }

    // Phone direction sensor.
    // Pointer rotates according to the direction the phone faces.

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

        if (
            event.sensor.type !=
            Sensor.TYPE_ROTATION_VECTOR
        ) return

        val rotation = FloatArray(9)
        val adjusted = FloatArray(9)
        val orientation = FloatArray(3)

        SensorManager.getRotationMatrixFromVector(
            rotation,
            event.values
        )

        val axes = when (
            windowManager.defaultDisplay.rotation
        ) {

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

        val heading = (
            Math.toDegrees(
                orientation[0].toDouble()
            ).toFloat() + 360f
        ) % 360f

        val old = filteredHeading

        filteredHeading = if (old == null) {
            heading
        } else {
            val difference =
                ((heading - old + 540f) % 360f) - 180f

            (old + difference * 0.25f + 360f) % 360f
        }

        val finalHeading =
            filteredHeading ?: heading

        // Rotate small red pointer.
        shipMarker?.rotation = finalHeading

        val direction = when {
            finalHeading < 22.5f ||
                finalHeading >= 337.5f -> "N"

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
        map.invalidate()
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {
        if (
            accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE
        ) {
            compassText = "Compass needs calibration"
            updateDashboard(lastLocation, false)
        }
    }

    // Permissions and lifecycle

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
                startGPS()
            } else {
                info.text = "LOCATION PERMISSION DENIED"
            }
        }
    }

    override fun onProviderEnabled(provider: String) {
        startGPS()
    }

    override fun onProviderDisabled(provider: String) {
        info.text = "LOCATION PROVIDER DISABLED"
    }

    override fun onStatusChanged(
        provider: String?,
        status: Int,
        extras: Bundle?
    ) {}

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
        } catch (_: Exception) {}

        sensorManager.unregisterListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        map.onDetach()
    }
}
