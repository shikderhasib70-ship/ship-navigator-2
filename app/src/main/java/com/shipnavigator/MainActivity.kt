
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
import android.os.Handler
import android.os.Looper
import android.preference.PreferenceManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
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
import java.util.concurrent.Executors
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.max

class MainActivity : Activity(), LocationListener, SensorEventListener {

    private lateinit var map: MapView
    private lateinit var info: TextView
    private lateinit var waterwayInfo: TextView
    private lateinit var aisInfo: TextView
    private lateinit var destinationSpinner: Spinner
    private lateinit var followButton: Button
    private lateinit var compassButton: Button
    private lateinit var mapTypeButton: Button

    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager

    private var shipMarker: Marker? = null
    private var shipTrack: Polyline? = null

    private var lastLocation: Location? = null
    private val trackPoints = mutableListOf<GeoPoint>()

    private val nearbyOverlays = mutableListOf<Overlay>()
    private val routeOverlays = mutableListOf<Overlay>()

    private var followShip = false
    private var compassEnabled = true
    private var recenterOnNextFix = false
    private var satelliteEnabled = false

    private var compassText = "Unavailable"
    private var filteredHeading: Float? = null

    private var nearbyRequestRunning = false
    private var routeRequestRunning = false

    private var lastNearbyFetchTime = 0L
    private var lastNearbyFetchLocation: Location? = null

    private var lastTouchAngle: Float? = null

    private val executor = Executors.newFixedThreadPool(2)
    private val handler = Handler(Looper.getMainLooper())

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
        private const val NEARBY_INTERVAL = 90000L
        private const val NEARBY_DISTANCE = 1500f
    }

    // Esri World Imagery satellite tiles.
    // Attribution is displayed below the map.
    private val satelliteSource =
        object : OnlineTileSourceBase(
            "Esri World Imagery",
            0,
            19,
            256,
            ".jpg",
            arrayOf(
                "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"
            ),
            "Imagery © Esri"
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                return getBaseUrl() +
                    MapTileIndex.getZoom(pMapTileIndex) + "/" +
                    MapTileIndex.getY(pMapTileIndex) + "/" +
                    MapTileIndex.getX(pMapTileIndex) + ".jpg"
            }
        }

    private val staleGpsRunnable = object : Runnable {
        override fun run() {
            val location = lastLocation

            if (location != null) {
                val age = System.currentTimeMillis() - location.time

                if (age > 15000L) {
                    info.text = "GPS: LOST / NO RECENT FIX\nLast update: ${age / 1000}s ago"
                }
            }

            handler.postDelayed(this, 5000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Configuration.getInstance().load(
            applicationContext,
            PreferenceManager.getDefaultSharedPreferences(applicationContext)
        )

        Configuration.getInstance().userAgentValue =
            "ShipNavigator/1.0 ($packageName)"

        locationManager =
            getSystemService(Context.LOCATION_SERVICE) as LocationManager

        sensorManager =
            getSystemService(Context.SENSOR_SERVICE) as SensorManager

        createInterface()
        requestGPSPermission()

        handler.postDelayed(staleGpsRunnable, 5000L)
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
            setPadding(8, 9, 8, 9)
            setBackgroundColor(Color.rgb(5, 45, 70))
        }

        info = TextView(this).apply {
            text = "GPS: WAITING..."
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(10, 7, 10, 7)
            setBackgroundColor(Color.rgb(20, 39, 54))
        }

        val destinationRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(6, 3, 6, 3)
            setBackgroundColor(Color.rgb(12, 43, 62))
        }

        destinationSpinner = Spinner(this)

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            destinations.map { it.name }
        )

        adapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item
        )

        destinationSpinner.adapter = adapter

        val routeButton = makeButton("SHOW ROUTE")
        routeButton.setOnClickListener {
            showSelectedRoute()
        }

        destinationRow.addView(
            destinationSpinner,
            LinearLayout.LayoutParams(0, 46, 1f)
        )

        destinationRow.addView(
            routeButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                46
            )
        )

        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            setBuiltInZoomControls(true)
            isTilesScaledToDpi = true

            controller.setZoom(7.0)
            controller.setCenter(
                GeoPoint(dhaka.lat, dhaka.lon)
            )
        }

        // Two-finger manual map rotation.
        map.setOnTouchListener { _, event ->

            when (event.actionMasked) {

                MotionEvent.ACTION_DOWN -> {
                    disableFollowForManualMovement()
                    lastTouchAngle = null
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) {
                        lastTouchAngle = getTouchAngle(event)
                        disableFollowForManualMovement()
                    }
                }

                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount >= 2) {

                        val angle = getTouchAngle(event)
                        val previous = lastTouchAngle

                        if (previous != null) {
                            var difference = angle - previous

                            if (difference > 180f) difference -= 360f
                            if (difference < -180f) difference += 360f

                            map.mapOrientation =
                                (map.mapOrientation + difference + 360f) % 360f
                        }

                        lastTouchAngle = angle
                        disableFollowForManualMovement()
                    }
                }

                MotionEvent.ACTION_POINTER_UP,
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    lastTouchAngle = null
                }
            }

            false
        }

        waterwayInfo = TextView(this).apply {
            text = "WATERWAYS: WAITING"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(5, 4, 5, 4)
        }

        aisInfo = TextView(this).apply {
            text = "AIS: NOT CONFIGURED — NO LIVE SHIP DATA"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.YELLOW)
            setPadding(5, 4, 5, 4)
        }

        val buttons1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(3, 2, 3, 2)
        }

        val locationButton = makeButton("MY LOCATION")
        locationButton.setOnClickListener {
            myLocation()
        }

        followButton = makeButton("FOLLOW: OFF")
        followButton.setOnClickListener {
            followShip = !followShip

            followButton.text =
                if (followShip) "FOLLOW: ON" else "FOLLOW: OFF"

            if (followShip) {
                lastLocation?.let {
                    map.controller.animateTo(
                        GeoPoint(it.latitude, it.longitude)
                    )
                }
            }
        }

        compassButton = makeButton("COMPASS: ON")
        compassButton.setOnClickListener {
            compassEnabled = !compassEnabled

            if (compassEnabled) {
                compassButton.text = "COMPASS: ON"
                startCompass()
            } else {
                compassButton.text = "COMPASS: OFF"
                sensorManager.unregisterListener(this)
                compassText = "OFF"
            }

            updateDashboard(lastLocation, false)
        }

        buttons1.addView(locationButton, equalButtonParams())
        buttons1.addView(followButton, equalButtonParams())
        buttons1.addView(compassButton, equalButtonParams())

        val buttons2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(3, 2, 3, 2)
        }

        mapTypeButton = makeButton("MAP: NORMAL")
        mapTypeButton.setOnClickListener {
            toggleMapType()
        }

        val northButton = makeButton("RESET NORTH")
        northButton.setOnClickListener {
            map.mapOrientation = 0f
            Toast.makeText(
                this,
                "Map direction reset to North",
                Toast.LENGTH_SHORT
            ).show()
        }

        buttons2.addView(mapTypeButton, equalButtonParams())
        buttons2.addView(northButton, equalButtonParams())

        val attribution = TextView(this).apply {
            text = "Map data © OpenStreetMap | Satellite imagery © Esri"
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(3, 3, 3, 3)
        }

        val disclaimer = TextView(this).apply {
            text = "VISUAL AID ONLY — NOT CERTIFIED MARINE NAVIGATION"
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.YELLOW)
            setPadding(3, 3, 3, 4)
        }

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
        root.addView(aisInfo)
        root.addView(buttons1)
        root.addView(buttons2)
        root.addView(attribution)
        root.addView(disclaimer)

        setContentView(root)
    }

    private fun makeButton(label: String): Button {
        return Button(this).apply {
            text = label
            textSize = 9f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(0, 91, 130))
            minimumHeight = 44
            minHeight = 44
            setPadding(2, 2, 2, 2)
        }
    }

    private fun equalButtonParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, 46, 1f).apply {
            setMargins(3, 1, 3, 1)
        }
    }

    private fun getTouchAngle(event: MotionEvent): Float {
        val dx = event.getX(1) - event.getX(0)
        val dy = event.getY(1) - event.getY(0)

        return Math.toDegrees(
            atan2(dy.toDouble(), dx.toDouble())
        ).toFloat()
    }

    private fun disableFollowForManualMovement() {
        if (followShip) {
            followShip = false
            followButton.text = "FOLLOW: OFF"
        }
    }

    private fun toggleMapType() {
        satelliteEnabled = !satelliteEnabled

        if (satelliteEnabled) {
            map.setTileSource(satelliteSource)
            mapTypeButton.text = "MAP: SATELLITE"
        } else {
            map.setTileSource(TileSourceFactory.MAPNIK)
            mapTypeButton.text = "MAP: NORMAL"
        }

        map.invalidate()
    }

    // GPS permission helpers.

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
                } catch (_: Exception) {
                }
            }

            // Last-known position is shown as last-known, not live.
            try {
                val old = locationManager.getLastKnownLocation(
                    LocationManager.GPS_PROVIDER
                )

                if (old != null && lastLocation == null) {
                    updateShipPosition(old, false)
                    updateDashboard(old, true)
                }
            } catch (_: Exception) {
            }

            if (lastLocation == null) {
                info.text = "GPS: SEARCHING..."
            }

        } catch (_: SecurityException) {
            info.text = "GPS PERMISSION ERROR"
        } catch (e: Exception) {
            info.text = "GPS ERROR: ${e.message}"
        }
    }

    // My Location: one-time recenter.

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

    // GPS position filtering.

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

        lastLocation = Location(location)

        updateShipPosition(location, true)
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

    // Red ship pointer.

    private fun createShipIcon(): BitmapDrawable {

        val size = 48

        val bitmap = Bitmap.createBitmap(
            size,
            size,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(bitmap)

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

        canvas.drawPath(path, red)
        canvas.drawPath(path, whiteBorder)

        return BitmapDrawable(resources, bitmap)
    }

    private fun updateShipPosition(
        location: Location,
        addTrackPoint: Boolean
    ) {

        val point = GeoPoint(
            location.latitude,
            location.longitude
        )

        if (addTrackPoint) {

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

                if (trackPoints.size > 3000) {
                    trackPoints.removeAt(0)
                }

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

        // Use GPS COG while moving; phone compass when nearly stopped.
        val gpsCogAvailable =
            Build.VERSION.SDK_INT >= 26 &&
                location.hasBearing() &&
                location.speed >= 1.5f

        if (gpsCogAvailable) {
            shipMarker?.rotation = location.bearing
        } else {
            filteredHeading?.let {
                shipMarker?.rotation = it
            }
        }

        if (followShip && addTrackPoint) {
            map.controller.animateTo(point)
        }

        map.invalidate()
    }

    // Destination reference data.

    private fun showSelectedRoute() {

        val selected = destinations.getOrNull(
            destinationSpinner.selectedItemPosition
        ) ?: return

        waterwayInfo.text =
            "Loading OSM waterways and places for ${selected.name}..."

        val centerLat = (dhaka.lat + selected.lat) / 2.0
        val centerLon = (dhaka.lon + selected.lon) / 2.0

        map.controller.setZoom(7.0)
        map.controller.animateTo(
            GeoPoint(centerLat, centerLon)
        )

        fetchDestinationArea(selected)
    }

    private fun fetchDestinationArea(destination: Destination) {

        if (routeRequestRunning) {
            waterwayInfo.text =
                "Please wait: destination data is loading"
            return
        }

        routeRequestRunning = true

        executor.execute {

            val newOverlays = mutableListOf<Overlay>()
            var error: String? = null
            var riverCount = 0
            var placeCount = 0

            try {

                val south =
                    min(dhaka.lat, destination.lat) - 0.22

                val north =
                    max(dhaka.lat, destination.lat) + 0.22

                val west =
                    min(dhaka.lon, destination.lon) - 0.22

                val east =
                    max(dhaka.lon, destination.lon) + 0.22

                val query = """
                    [out:json][timeout:35];
                    (
                      way["waterway"~"^(river|canal|stream)$"]($south,$west,$north,$east);
                      nwr["name"]["place"~"^(city|town|village|hamlet|suburb|neighbourhood)$"]($south,$west,$north,$east);
                      nwr["name"]["amenity"~"^(ferry_terminal|marketplace)$"]($south,$west,$north,$east);
                      nwr["name"]["man_made"~"^(pier|jetty|landing_stage)$"]($south,$west,$north,$east);
                      nwr["name"]["harbour"]($south,$west,$north,$east);
                      nwr["name"]["bridge"]($south,$west,$north,$east);
                    );
                    out center geom;
                """.trimIndent()

                val json = requestOverpass(query)
                val parsed = parseOsmOverlays(json, true)

                newOverlays.addAll(parsed.first)
                riverCount = parsed.second
                placeCount = parsed.third

            } catch (e: Exception) {
                error = e.message ?: "OSM data unavailable"
            }

            runOnUiThread {

                routeRequestRunning = false

                if (isFinishing || isDestroyed) return@runOnUiThread

                map.overlays.removeAll(routeOverlays)
                routeOverlays.clear()

                routeOverlays.addAll(newOverlays)

                val startMarker = Marker(map).apply {
                    position = GeoPoint(dhaka.lat, dhaka.lon)
                    title = "Dhaka"
                    snippet = "Reference starting point"
                }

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

                map.overlays.addAll(routeOverlays)

                bringShipOverlaysToFront()
                map.invalidate()

                waterwayInfo.text = if (error != null) {
                    "OSM: Data unavailable — try again later"
                } else {
                    "REFERENCE DATA: $riverCount waterways | $placeCount named places/features"
                }
            }
        }
    }

    // Nearby OSM data, separate from destination data.

    private fun fetchWaterways(location: Location) {

        val now = System.currentTimeMillis()

        if (nearbyRequestRunning) return
        if (now - lastNearbyFetchTime < NEARBY_INTERVAL) return

        val previous = lastNearbyFetchLocation

        if (previous != null) {
            val distance = previous.distanceTo(location)
            if (distance < NEARBY_DISTANCE) return
        }

        lastNearbyFetchTime = now
        lastNearbyFetchLocation = Location(location)
        nearbyRequestRunning = true

        waterwayInfo.text = "NEARBY OSM: SEARCHING..."

        executor.execute {

            val overlays = mutableListOf<Overlay>()
            var error: String? = null
            var riverCount = 0
            var placeCount = 0

            try {

                val south = location.latitude - 0.10
                val north = location.latitude + 0.10
                val west = location.longitude - 0.10
                val east = location.longitude + 0.10

                val query = """
                    [out:json][timeout:25];
                    (
                      way["waterway"~"^(river|canal|stream)$"]($south,$west,$north,$east);
                      nwr["name"]["place"]($south,$west,$north,$east);
                      nwr["name"]["amenity"~"^(ferry_terminal|marketplace)$"]($south,$west,$north,$east);
                      nwr["name"]["man_made"~"^(pier|jetty|landing_stage)$"]($south,$west,$north,$east);
                      nwr["name"]["harbour"]($south,$west,$north,$east);
                      nwr["name"]["bridge"]($south,$west,$north,$east);
                      nwr["name"]["shop"]($south,$west,$north,$east);
                    );
                    out center geom;
                """.trimIndent()

                val json = requestOverpass(query)
                val parsed = parseOsmOverlays(json, true)

                overlays.addAll(parsed.first)
                riverCount = parsed.second
                placeCount = parsed.third

            } catch (e: Exception) {
                error = e.message ?: "OSM data unavailable"
            }

            runOnUiThread {

                nearbyRequestRunning = false

                if (isFinishing || isDestroyed) return@runOnUiThread

                map.overlays.removeAll(nearbyOverlays)
                nearbyOverlays.clear()

                nearbyOverlays.addAll(overlays)
                map.overlays.addAll(nearbyOverlays)

                bringShipOverlaysToFront()
                map.invalidate()

                waterwayInfo.text = if (error != null) {
                    "NEARBY OSM: UNAVAILABLE — CHECK INTERNET"
                } else {
                    "NEARBY: $riverCount waterway lines | $placeCount named places/features"
                }
            }
        }
    }

    // Shared OSM parser.

    private fun parseOsmOverlays(
        json: JSONObject,
        includeWaterwayLines: Boolean
    ): Triple<List<Overlay>, Int, Int> {

        val result = mutableListOf<Overlay>()
        var riverCount = 0
        var placeCount = 0

        val elements = json.optJSONArray("elements")
            ?: return Triple(result, 0, 0)

        for (i in 0 until elements.length()) {

            val element = elements.optJSONObject(i) ?: continue
            val tags = element.optJSONObject("tags") ?: JSONObject()

            val name = tags.optString("name", "").trim()
            val waterway = tags.optString("waterway", "")

            // Draw actual OSM waterway geometry only.
            if (
                includeWaterwayLines &&
                waterway in listOf("river", "canal", "stream")
            ) {

                val geometry = element.optJSONArray("geometry")

                if (geometry != null && geometry.length() >= 2) {

                    val points = mutableListOf<GeoPoint>()

                    for (j in 0 until geometry.length()) {

                        val node = geometry.optJSONObject(j) ?: continue

                        val lat = node.optDouble("lat", Double.NaN)
                        val lon = node.optDouble("lon", Double.NaN)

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
                                "OSM waterway geometry"
                            }

                            outlinePaint.color =
                                Color.rgb(0, 175, 235)

                            outlinePaint.strokeWidth = 18f
                            setPoints(points)
                        }

                        result.add(line)
                        riverCount++

                        // Show a named river label marker where OSM provides a name.
                        if (name.isNotBlank()) {
                            val center = getElementPoint(element)

                            if (center != null) {
                                result.add(
                                    Marker(map).apply {
                                        position = center
                                        title = name
                                        snippet = "Waterway: $waterway"
                                    }
                                )
                                placeCount++
                            }
                        }
                    }
                }

                continue
            }

            // Do not invent names for unnamed features.
            if (name.isBlank()) continue

            val featureType = when {
                tags.has("place") ->
                    tags.optString("place")

                tags.optString("amenity") == "ferry_terminal" ->
                    "Ferry Terminal"

                tags.optString("amenity") == "marketplace" ->
                    "Market"

                tags.optString("man_made") == "pier" ->
                    "Pier"

                tags.optString("man_made") == "jetty" ->
                    "Jetty"

                tags.optString("man_made") == "landing_stage" ->
                    "Landing Stage"

                tags.has("harbour") ->
                    "Harbour"

                tags.has("bridge") ->
                    "Bridge"

                tags.has("shop") ->
                    "Shop"

                else -> "OSM place/feature"
            }

            val point = getElementPoint(element) ?: continue

            result.add(
                Marker(map).apply {
                    position = point
                    title = name
                    snippet = featureType
                    setAnchor(
                        Marker.ANCHOR_CENTER,
                        Marker.ANCHOR_BOTTOM
                    )
                }
            )

            placeCount++

            if (result.size >= 350) break
        }

        return Triple(result, riverCount, placeCount)
    }

    private fun getElementPoint(element: JSONObject): GeoPoint? {

        val lat = element.optDouble("lat", Double.NaN)
        val lon = element.optDouble("lon", Double.NaN)

        if (
            lat.isFinite() &&
            lon.isFinite() &&
            lat in -90.0..90.0 &&
            lon in -180.0..180.0
        ) {
            return GeoPoint(lat, lon)
        }

        val center = element.optJSONObject("center") ?: return null

        val centerLat = center.optDouble("lat", Double.NaN)
        val centerLon = center.optDouble("lon", Double.NaN)

        if (
            centerLat.isFinite() &&
            centerLon.isFinite() &&
            centerLat in -90.0..90.0 &&
            centerLon in -180.0..180.0
        ) {
            return GeoPoint(centerLat, centerLon)
        }

        return null
    }

    private fun requestOverpass(query: String): JSONObject {

        val connection =
            URL("https://overpass-api.de/api/interpreter")
                .openConnection() as HttpURLConnection

        try {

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
                "application/x-www-form-urlencoded; charset=UTF-8"
            )

            val body =
                "data=" + URLEncoder.encode(query, "UTF-8")

            connection.outputStream.use {
                it.write(body.toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode

            val stream = if (responseCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val response = stream.bufferedReader().use {
                it.readText()
            }

            if (responseCode !in 200..299) {
                throw Exception("OSM server HTTP $responseCode")
            }

            return JSONObject(response)

        } finally {
            connection.disconnect()
        }
    }

    private fun bringShipOverlaysToFront() {

        shipTrack?.let {
            map.overlays.remove(it)
            map.overlays.add(it)
        }

        shipMarker?.let {
            map.overlays.remove(it)
            map.overlays.add(it)
        }
    }

    // Dashboard.

    private fun updateDashboard(
        location: Location?,
        isLastKnown: Boolean
    ) {

        if (location == null) {
            info.text = "GPS: WAITING..."
            return
        }

        val speedMps = location.speed.coerceAtLeast(0f)

        val speedKts = speedMps * 1.94384
        val speedKmh = speedMps * 3.6

        val cog = if (
            Build.VERSION.SDK_INT >= 26 &&
            location.hasBearing() &&
            speedMps >= 1.5f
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
            isLastKnown -> "LAST KNOWN POSITION — NOT LIVE"
            location.accuracy <= 20f -> "GPS: GOOD"
            else -> "GPS: ACTIVE / MODERATE"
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

    // Phone compass sensor.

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

        val location = lastLocation

        val movingWithCog =
            location != null &&
                Build.VERSION.SDK_INT >= 26 &&
                location.hasBearing() &&
                location.speed >= 1.5f

        if (!movingWithCog) {
            shipMarker?.rotation = finalHeading
        }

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

    // Permissions and lifecycle.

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

    @Deprecated("Deprecated by Android")
    override fun onStatusChanged(
        provider: String?,
        status: Int,
        extras: Bundle?
    ) {
    }

    override fun onResume() {
        super.onResume()

        map.onResume()
        startCompass()

        if (hasFinePermission() || hasCoarsePermission()) {
            startGPS()
        }

        handler.postDelayed(staleGpsRunnable, 5000L)
    }

    override fun onPause() {
        super.onPause()

        map.onPause()

        try {
            locationManager.removeUpdates(this)
        } catch (_: Exception) {
        }

        sensorManager.unregisterListener(this)
        handler.removeCallbacks(staleGpsRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()

        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        map.onDetach()
    }
}
