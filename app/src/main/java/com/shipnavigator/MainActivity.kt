package com.shipnavigator

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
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
import android.widget.*
import androidx.core.app.ActivityCompat
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.Overlay
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.PriorityQueue
import java.util.concurrent.Executors
import kotlin.math.*

class MainActivity : Activity(), LocationListener, SensorEventListener {

    private lateinit var map: MapView
    private lateinit var info: TextView
    private lateinit var waterwayInfo: TextView
    private lateinit var destinationSpinner: Spinner
    private lateinit var directionSpinner: Spinner
    private lateinit var followButton: Button
    private lateinit var compassButton: Button
    private lateinit var mapTypeButton: Button

    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var shipMarker: Marker? = null
    private var shipTrack: Polyline? = null

    private var lastLocation: Location? = null

    private val trackPoints = mutableListOf<GeoPoint>()
    private val corridorOverlays = mutableListOf<Overlay>()
    private val directionOverlays = mutableListOf<Overlay>()

    private val routeDotMarkers = mutableListOf<Marker>()
    private val routeDotIndices = mutableListOf<Int>()

    private var activeRoutePoints: List<GeoPoint> = emptyList()
    private var activeRouteNames: List<String> = emptyList()

    private var followShip = false
    private var compassEnabled = true
    private var autoMapRotation = true
    private var satelliteEnabled = false
    private var gpsStarted = false
    private var graphLoading = false

    private var compassText = "WAITING"
    private var filteredHeading: Float? = null
    private var lastAppliedHeading: Float? = null
    private var lastTouchAngle: Float? = null
    private var stableCompassSamples = 0

    private var smallDotIcon: BitmapDrawable? = null
    private var largeDotIcon: BitmapDrawable? = null
    private var pointerIcon: BitmapDrawable? = null

    private val graphCallbacks =
        mutableListOf<(WaterwayGraph?) -> Unit>()

    @Volatile
    private var waterwayGraph: WaterwayGraph? = null

    private val dhaka = Destination("Dhaka", 23.8103, 90.4125)
    private val kolkata = Destination("Kolkata", 22.5726, 88.3639)

    private val destinations = listOf(
        kolkata,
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

    private data class Destination(
        val name: String,
        val lat: Double,
        val lon: Double
    )

    private data class NodePoint(
        val id: Long,
        val lat: Double,
        val lon: Double,
        val name: String = ""
    )

    private data class Edge(
        val to: Long,
        val distance: Double
    )

    private data class QueueItem(
        val id: Long,
        val distance: Double
    )

    private data class WaterwayGraph(
        val nodes: Map<Long, NodePoint>,
        val edges: Map<Long, List<Edge>>
    )

    private data class RouteResult(
        val points: List<GeoPoint>,
        val names: List<String>,
        val startSnap: Float,
        val endSnap: Float
    )

    companion object {
        private const val GPS_PERMISSION = 100

        private const val MAX_ACCURACY = 100f
        private const val MAX_JUMP_SPEED = 15f

        private const val GPS_SNAP_LIMIT = 2500f
        private const val DESTINATION_SNAP_LIMIT = 20000f

        private const val SOUTH = 21.45
        private const val NORTH = 24.10
        private const val WEST = 87.75
        private const val EAST = 91.20

        private const val ROUTE_DOT_INTERVAL = 8000f
        private const val POINTER_ROUTE_LIMIT = 20000f
    }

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
            override fun getTileURLString(index: Long): String {
                return getBaseUrl() +
                    MapTileIndex.getZoom(index) + "/" +
                    MapTileIndex.getY(index) + "/" +
                    MapTileIndex.getX(index) + ".jpg"
            }
        }

    private val staleRunnable = object : Runnable {
        override fun run() {
            val location = lastLocation

            if (location != null) {
                val age = System.currentTimeMillis() - location.time

                if (age > 20000L) {
                    info.text =
                        "GPS: LOST\nLast fix: ${age / 1000}s ago"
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

        // অ্যাপ চালু হলে নিজে থেকেই মূল নদীপথ লোড হবে।
        handler.postDelayed({
            if (!isFinishing && !isDestroyed) {
                showMainCorridor()
            }
        }, 1200L)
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
            setPadding(5, 3, 5, 3)
            setBackgroundColor(Color.rgb(12, 43, 62))
        }

        destinationSpinner = Spinner(this)

        val destinationAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            destinations.map { it.name }
        )

        destinationAdapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item
        )

        destinationSpinner.adapter = destinationAdapter

        directionSpinner = Spinner(this)

        val directionAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            listOf("DIRECTION OFF", "DIRECTION ON")
        )

        directionAdapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item
        )

        directionSpinner.adapter = directionAdapter

        val applyButton = makeButton("APPLY")
        applyButton.setOnClickListener {
            showSelectedRoute()
        }

        destinationRow.addView(
            destinationSpinner,
            LinearLayout.LayoutParams(0, 46, 1.1f)
        )

        destinationRow.addView(
            directionSpinner,
            LinearLayout.LayoutParams(0, 46, 1f)
        )

        destinationRow.addView(
            applyButton,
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
            mapOrientation = 0f
            controller.setZoom(7.0)
            controller.setCenter(GeoPoint(dhaka.lat, dhaka.lon))
        }

        map.setOnTouchListener { _, event ->

            when (event.actionMasked) {

                MotionEvent.ACTION_DOWN -> {
                    lastTouchAngle = null
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) {
                        lastTouchAngle = getTouchAngle(event)
                        autoMapRotation = false
                        compassButton.text = "AUTO ROTATE: OFF"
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

                            updatePointerRotation()
                        }

                        lastTouchAngle = angle
                        stopFollow()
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
            text = "WATERWAY: LOADING..."
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(5, 4, 5, 4)
        }

        val aisInfo = TextView(this).apply {
            text = "AIS: NOT CONFIGURED — NO LIVE SHIP DATA"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.YELLOW)
            setPadding(5, 4, 5, 4)
        }

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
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

        compassButton = makeButton("AUTO ROTATE: ON")
        compassButton.setOnClickListener {

            compassEnabled = !compassEnabled
            autoMapRotation = compassEnabled

            if (compassEnabled) {
                compassButton.text = "AUTO ROTATE: ON"
                stableCompassSamples = 0
                lastAppliedHeading = null
                startCompass()
            } else {
                compassButton.text = "AUTO ROTATE: OFF"
                sensorManager.unregisterListener(this)
                compassText = "OFF"
            }

            updateDashboard(lastLocation, false)
        }

        row1.addView(locationButton, equalParams())
        row1.addView(followButton, equalParams())
        row1.addView(compassButton, equalParams())

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        mapTypeButton = makeButton("MAP: NORMAL")
        mapTypeButton.setOnClickListener {
            toggleMapType()
        }

        val northButton = makeButton("RESET NORTH")
        northButton.setOnClickListener {

            map.mapOrientation = 0f

            autoMapRotation = false
            compassButton.text = "AUTO ROTATE: OFF"

            lastAppliedHeading = null

            updatePointerRotation()
        }

        row2.addView(mapTypeButton, equalParams())
        row2.addView(northButton, equalParams())

        val attribution = TextView(this).apply {
            text = "Map data © OpenStreetMap | Satellite imagery © Esri"
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(3, 3, 3, 3)
        }

        val disclaimer = TextView(this).apply {
            text = "OSM WATERWAY REFERENCE ONLY — NOT CERTIFIED NAVIGATION"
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
        root.addView(row1)
        root.addView(row2)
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

    private fun equalParams(): LinearLayout.LayoutParams {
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

    private fun stopFollow() {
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

    // ---------------- GPS ----------------

    private fun hasLocationPermission(): Boolean {
        return ActivityCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestGPSPermission() {

        if (!hasLocationPermission()) {

            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                GPS_PERMISSION
            )

        } else {
            startGPS()
        }
    }

    private fun startGPS() {

        if (!hasLocationPermission()) {
            info.text = "GPS PERMISSION REQUIRED"
            return
        }

        if (gpsStarted) return

        try {

            val providers = mutableListOf<String>()

            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                providers.add(LocationManager.GPS_PROVIDER)
            }

            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                providers.add(LocationManager.NETWORK_PROVIDER)
            }

            if (providers.isEmpty()) {
                info.text = "LOCATION IS DISABLED"
                startActivity(
                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                )
                return
            }

            var registered = false

            for (provider in providers) {
                try {
                    locationManager.requestLocationUpdates(
                        provider,
                        3000L,
                        2f,
                        this,
                        Looper.getMainLooper()
                    )
                    registered = true
                } catch (_: Exception) {
                }
            }

            gpsStarted = registered

            try {
                val old = locationManager.getLastKnownLocation(
                    LocationManager.GPS_PROVIDER
                )

                if (old != null && lastLocation == null) {
                    lastLocation = Location(old)
                    updateShipPosition(old, false)
                    updateDashboard(old, true)
                }
            } catch (_: Exception) {
            }

            if (lastLocation == null) {
                info.text = "GPS: SEARCHING..."
            }

        } catch (e: Exception) {
            info.text = "GPS ERROR: ${e.message}"
        }
    }

    private fun stopGPS() {

        try {
            locationManager.removeUpdates(this)
        } catch (_: Exception) {
        }

        gpsStarted = false
    }

    private fun myLocation() {

        if (!hasLocationPermission()) {
            requestGPSPermission()
            return
        }

        stopFollow()

        try {

            val provider =
                if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    LocationManager.GPS_PROVIDER
                } else {
                    LocationManager.NETWORK_PROVIDER
                }

            info.text = "MY LOCATION: WAITING FOR GPS..."

            if (Build.VERSION.SDK_INT >= 30) {

                locationManager.getCurrentLocation(
                    provider,
                    null,
                    mainExecutor
                ) { location ->

                    if (location == null) {
                        info.text = "GPS FIX NOT RECEIVED"
                    } else {

                        acceptLocation(location)

                        map.controller.animateTo(
                            GeoPoint(
                                location.latitude,
                                location.longitude
                            )
                        )

                        map.controller.setZoom(16.0)
                    }
                }

            } else {

                locationManager.requestSingleUpdate(
                    provider,
                    this,
                    Looper.getMainLooper()
                )
            }

        } catch (e: Exception) {
            info.text = "LOCATION ERROR: ${e.message}"
        }
    }

    override fun onLocationChanged(location: Location) {

        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return
        if (location.latitude !in -90.0..90.0) return
        if (location.longitude !in -180.0..180.0) return
        if (location.accuracy <= 0f) return

        if (location.accuracy > MAX_ACCURACY) {
            info.text =
                "GPS: WEAK SIGNAL — ACCURACY ${location.accuracy.toInt()} m"
            return
        }

        val previous = lastLocation

        if (previous != null) {

            if (location.time <= previous.time) return

            val seconds =
                (location.time - previous.time) / 1000f

            if (seconds <= 0f) return

            val distance = previous.distanceTo(location)

            val allowed =
                seconds * MAX_JUMP_SPEED +
                    previous.accuracy +
                    location.accuracy + 40f

            if (distance > allowed) {
                info.text = "GPS: POSITION JUMP FILTERED"
                return
            }
        }

        acceptLocation(location)
    }

    private fun acceptLocation(location: Location) {

        lastLocation = Location(location)

        updateShipPosition(location, true)
        updateDashboard(location, false)

        updateNextRouteDot()
        updatePointerRotation()
    }

    // ---------------- POINTER ICON ----------------

    private fun createPointerIcon(): BitmapDrawable {

        if (pointerIcon != null) return pointerIcon!!

        val size = 72

        val bitmap = Bitmap.createBitmap(
            size,
            size,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(bitmap)

        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(100, 0, 0, 0)
            style = Paint.Style.FILL
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 120, 255)
            style = Paint.Style.FILL
        }

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }

        val path = Path().apply {
            moveTo(36f, 3f)
            lineTo(60f, 60f)
            lineTo(36f, 47f)
            lineTo(12f, 60f)
            close()
        }

        canvas.save()
        canvas.translate(2f, 3f)
        canvas.drawPath(path, shadow)
        canvas.restore()

        canvas.drawPath(path, paint)
        canvas.drawPath(path, border)

        pointerIcon = BitmapDrawable(resources, bitmap)

        return pointerIcon!!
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

            val previous = trackPoints.lastOrNull()
            var add = previous == null

            if (previous != null) {

                val d = FloatArray(1)

                Location.distanceBetween(
                    previous.latitude,
                    previous.longitude,
                    point.latitude,
                    point.longitude,
                    d
                )

                add = d[0] >= 8f
            }

            if (add) {

                trackPoints.add(point)

                if (trackPoints.size > 1500) {
                    trackPoints.removeAt(0)
                }

                if (shipTrack == null) {

                    shipTrack = Polyline().apply {
                        title = "Actual GPS Track"
                        outlinePaint.color = Color.LTGRAY
                        outlinePaint.strokeWidth = 5f
                    }

                    map.overlays.add(shipTrack)
                }

                shipTrack?.setPoints(trackPoints)
            }
        }

        if (shipMarker == null) {

            shipMarker = Marker(map).apply {

                title = "Actual GPS Position"

                icon = createPointerIcon()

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

        updatePointerRotation()

        if (followShip && addTrackPoint) {
            map.controller.animateTo(point)
        }

        map.invalidate()
    }

    // ---------------- POINTER ROTATION ----------------

    private fun updatePointerRotation() {

        val location = lastLocation ?: return
        val marker = shipMarker ?: return

        val hasCog =
            Build.VERSION.SDK_INT >= 26 &&
                location.hasBearing() &&
                location.speed >= 1.5f

        val bearing = if (hasCog) {

            location.bearing

        } else {

            filteredHeading ?: return
        }

        /*
         * GPS COG / Compass হলো প্রকৃত দিক।
         * Map rotation পরিবর্তিত হলে স্ক্রিনের দিকও সমন্বয় করা হয়।
         */
        marker.rotation =
            (bearing + map.mapOrientation + 360f) % 360f

        marker.position = GeoPoint(
            location.latitude,
            location.longitude
        )

        map.invalidate()
    }

    // ---------------- COMPASS ----------------

    private fun startCompass() {

        sensorManager.unregisterListener(this)

        if (!compassEnabled) return

        val sensor = sensorManager.getDefaultSensor(
            Sensor.TYPE_ROTATION_VECTOR
        )

        if (sensor == null) {
            compassText = "SENSOR UNAVAILABLE"
            updateDashboard(lastLocation, false)
            return
        }

        sensorManager.registerListener(
            this,
            sensor,
            SensorManager.SENSOR_DELAY_NORMAL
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

        val heading = (
            Math.toDegrees(
                orientation[0].toDouble()
            ).toFloat() + 360f
        ) % 360f

        val old = filteredHeading

        filteredHeading = if (old == null) {

            heading

        } else {

            val delta =
                ((heading - old + 540f) % 360f) - 180f

            (old + delta * 0.12f + 360f) % 360f
        }

        val finalHeading = filteredHeading ?: heading

        stableCompassSamples++

        val differenceFromLast = lastAppliedHeading?.let {
            abs(
                ((finalHeading - it + 540f) % 360f) - 180f
            )
        } ?: 999f

        if (autoMapRotation && stableCompassSamples >= 5) {

            if (
                lastAppliedHeading == null ||
                differenceFromLast >= 2.5f
            ) {

                map.mapOrientation =
                    (360f - finalHeading + 360f) % 360f

                lastAppliedHeading = finalHeading

                updatePointerRotation()
                map.invalidate()
            }
        }

        val location = lastLocation

        val hasCog =
            location != null &&
                Build.VERSION.SDK_INT >= 26 &&
                location.hasBearing() &&
                location.speed >= 1.5f

        if (!hasCog) {
            updatePointerRotation()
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
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {

        if (accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) {
            compassText = "COMPASS UNRELIABLE"
            stableCompassSamples = 0
        }
    }

    // ---------------- WATERWAY GRAPH ----------------

    private fun ensureGraphLoaded(
        callback: (WaterwayGraph?) -> Unit
    ) {

        val cached = waterwayGraph

        if (cached != null) {
            callback(cached)
            return
        }

        graphCallbacks.add(callback)

        if (graphLoading) {
            waterwayInfo.text = "WATERWAY DATA IS ALREADY LOADING..."
            return
        }

        graphLoading = true
        waterwayInfo.text = "LOADING WATERWAY DATA..."

        executor.execute {

            var graph: WaterwayGraph? = null

            try {

                val query = """
                    [out:json][timeout:35];
                    (
                      way["waterway"~"^(river|canal)$"]
                      ($SOUTH,$WEST,$NORTH,$EAST);
                    );
                    out body;
                    >;
                    out skel qt;
                """.trimIndent()

                val json = requestOverpass(query)

                graph = parseWaterwayGraph(json)

                if (
                    graph.nodes.isEmpty() ||
                    graph.edges.isEmpty()
                ) {
                    throw Exception("No connected river/canal data")
                }

            } catch (_: Exception) {
                graph = null
            }

            runOnUiThread {

                graphLoading = false

                if (isFinishing || isDestroyed) {
                    graphCallbacks.clear()
                    return@runOnUiThread
                }

                waterwayGraph = graph

                val callbacks = graphCallbacks.toList()
                graphCallbacks.clear()

                if (graph == null) {
                    waterwayInfo.text =
                        "WATERWAY DATA UNAVAILABLE — TRY AGAIN LATER"
                }

                callbacks.forEach {
                    it(graph)
                }
            }
        }
    }

    private fun parseWaterwayGraph(
        json: JSONObject
    ): WaterwayGraph {

        val elements = json.optJSONArray("elements")
            ?: return WaterwayGraph(
                emptyMap(),
                emptyMap()
            )

        val nodes = HashMap<Long, NodePoint>()
        val ways = ArrayList<JSONObject>()
        val nodeNames = HashMap<Long, String>()

        for (i in 0 until elements.length()) {

            val element = elements.optJSONObject(i) ?: continue

            when (element.optString("type")) {

                "node" -> {

                    val id = element.optLong("id", -1L)
                    val lat = element.optDouble("lat", Double.NaN)
                    val lon = element.optDouble("lon", Double.NaN)

                    val tags = element.optJSONObject("tags")

                    val name =
                        tags?.optString("name", "") ?: ""

                    if (
                        id >= 0 &&
                        lat.isFinite() &&
                        lon.isFinite() &&
                        lat in -90.0..90.0 &&
                        lon in -180.0..180.0
                    ) {

                        nodes[id] = NodePoint(
                            id,
                            lat,
                            lon,
                            name
                        )

                        if (name.isNotBlank()) {
                            nodeNames[id] = name
                        }
                    }
                }

                "way" -> {

                    val tags = element.optJSONObject("tags")
                    val type = tags?.optString("waterway")

                    if (
                        type == "river" ||
                        type == "canal"
                    ) {
                        ways.add(element)
                    }
                }
            }
        }

        val adjacency =
            HashMap<Long, MutableList<Edge>>()

        for (way in ways) {

            val ids = way.optJSONArray("nodes") ?: continue

            if (ids.length() < 2) continue

            val tags = way.optJSONObject("tags")

            val wayName =
                tags?.optString("name", "") ?: ""

            for (i in 0 until ids.length() - 1) {

                val a = ids.optLong(i, -1L)
                val b = ids.optLong(i + 1, -1L)

                val first = nodes[a] ?: continue
                val second = nodes[b] ?: continue

                val distance = distanceMeters(
                    first.lat,
                    first.lon,
                    second.lat,
                    second.lon
                ).toDouble()

                if (
                    distance <= 0.0 ||
                    distance > 100000.0
                ) {
                    continue
                }

                adjacency
                    .getOrPut(a) { ArrayList() }
                    .add(Edge(b, distance))

                adjacency
                    .getOrPut(b) { ArrayList() }
                    .add(Edge(a, distance))

                if (wayName.isNotBlank()) {

                    if (!nodeNames.containsKey(a)) {
                        nodeNames[a] = wayName
                    }

                    if (!nodeNames.containsKey(b)) {
                        nodeNames[b] = wayName
                    }
                }
            }
        }

        val namedNodes = nodes.mapValues { (id, node) ->

            node.copy(
                name = nodeNames[id] ?: node.name
            )
        }

        return WaterwayGraph(
            namedNodes,
            adjacency
        )
    }

    private fun distanceMeters(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Float {

        val result = FloatArray(1)

        Location.distanceBetween(
            lat1,
            lon1,
            lat2,
            lon2,
            result
        )

        return result[0]
    }

    private fun findNearestNode(
        graph: WaterwayGraph,
        point: GeoPoint,
        limit: Float
    ): Pair<Long, Float>? {

        var bestId = -1L
        var bestDistance = Float.MAX_VALUE

        for ((id, node) in graph.nodes) {

            val distance = distanceMeters(
                point.latitude,
                point.longitude,
                node.lat,
                node.lon
            )

            if (distance < bestDistance) {
                bestDistance = distance
                bestId = id
            }
        }

        if (
            bestId < 0 ||
            bestDistance > limit
        ) {
            return null
        }

        return Pair(
            bestId,
            bestDistance
        )
    }

    private fun shortestPath(
        graph: WaterwayGraph,
        start: Long,
        end: Long
    ): Pair<List<GeoPoint>, List<String>>? {

        if (!graph.nodes.containsKey(start)) return null
        if (!graph.nodes.containsKey(end)) return null

        val distances = HashMap<Long, Double>()
        val previous = HashMap<Long, Long>()

        val queue = PriorityQueue<QueueItem>(
            compareBy { it.distance }
        )

        distances[start] = 0.0

        queue.add(
            QueueItem(start, 0.0)
        )

        while (queue.isNotEmpty()) {

            val current = queue.poll()

            if (
                current.distance >
                (distances[current.id] ?: Double.MAX_VALUE)
            ) {
                continue
            }

            if (current.id == end) break

            for (
                edge in graph.edges[current.id] ?: emptyList()
            ) {

                val newDistance =
                    current.distance + edge.distance

                val oldDistance =
                    distances[edge.to] ?: Double.MAX_VALUE

                if (newDistance < oldDistance) {

                    distances[edge.to] = newDistance
                    previous[edge.to] = current.id

                    queue.add(
                        QueueItem(
                            edge.to,
                            newDistance
                        )
                    )
                }
            }
        }

        if (!distances.containsKey(end)) return null

        val ids = ArrayList<Long>()

        var current = end

        ids.add(current)

        while (current != start) {

            current = previous[current] ?: return null

            ids.add(current)

            if (ids.size > graph.nodes.size) return null
        }

        ids.reverse()

        val points = ArrayList<GeoPoint>()
        val names = ArrayList<String>()

        for (id in ids) {

            val node = graph.nodes[id] ?: continue

            points.add(
                GeoPoint(
                    node.lat,
                    node.lon
                )
            )

            names.add(node.name)
        }

        if (points.size < 2) return null

        return Pair(
            points,
            names
        )
    }

    private fun calculateRoute(
        graph: WaterwayGraph,
        start: GeoPoint,
        end: GeoPoint,
        startLimit: Float,
        endLimit: Float
    ): RouteResult? {

        val startNode =
            findNearestNode(graph, start, startLimit)
                ?: return null

        val endNode =
            findNearestNode(graph, end, endLimit)
                ?: return null

        val path = shortestPath(
            graph,
            startNode.first,
            endNode.first
        ) ?: return null

        return RouteResult(
            path.first,
            path.second,
            startNode.second,
            endNode.second
        )
    }

    // ---------------- ROUTE DISPLAY ----------------

    private fun showSelectedRoute() {

        if (directionSpinner.selectedItemPosition == 1) {
            showLiveDirection()
        } else {
            showMainCorridor()
        }
    }

    private fun showMainCorridor() {

        removeOverlays(directionOverlays)
        directionOverlays.clear()

        removeOverlays(corridorOverlays)
        corridorOverlays.clear()

        clearRouteDots()

        activeRoutePoints = emptyList()
        activeRouteNames = emptyList()

        waterwayInfo.text =
            "LOADING DHAKA — NARAYANGANJ — KOLKATA WATERWAY..."

        ensureGraphLoaded { graph ->

            if (graph == null) return@ensureGraphLoaded

            executor.execute {

                val route = calculateRoute(
                    graph,
                    GeoPoint(dhaka.lat, dhaka.lon),
                    GeoPoint(kolkata.lat, kolkata.lon),
                    DESTINATION_SNAP_LIMIT,
                    DESTINATION_SNAP_LIMIT
                )

                runOnUiThread {

                    if (isFinishing || isDestroyed) {
                        return@runOnUiThread
                    }

                    if (route == null) {

                        waterwayInfo.text =
                            "NO CONNECTED OSM WATERWAY ROUTE FOUND"

                        return@runOnUiThread
                    }

                    if (route.points.size < 2) {
                        waterwayInfo.text = "INVALID ROUTE DATA"
                        return@runOnUiThread
                    }

                    activeRoutePoints = route.points
                    activeRouteNames = route.names

                    /*
                     * নীল মূল রুট:
                     * ঢাকা → কলকাতা
                     */

                    val blue = Polyline().apply {

                        title = "Dhaka → Kolkata"

                        outlinePaint.color =
                            Color.rgb(0, 75, 255)

                        outlinePaint.strokeWidth = 22f

                        outlinePaint.style =
                            Paint.Style.STROKE

                        outlinePaint.strokeCap =
                            Paint.Cap.ROUND

                        outlinePaint.strokeJoin =
                            Paint.Join.ROUND

                        setPoints(route.points)
                    }

                    /*
                     * হলুদ বিপরীত দিক:
                     * কলকাতা → ঢাকা
                     *
                     * একই নদীপথে থাকবে।
                     * কোনো সরলরেখা বা আলাদা offset নয়।
                     */

                    val yellow = Polyline().apply {

                        title = "Kolkata → Dhaka"

                        outlinePaint.color =
                            Color.rgb(255, 220, 0)

                        outlinePaint.strokeWidth = 10f

                        outlinePaint.style =
                            Paint.Style.STROKE

                        outlinePaint.strokeCap =
                            Paint.Cap.ROUND

                        outlinePaint.strokeJoin =
                            Paint.Join.ROUND

                        outlinePaint.pathEffect =
                            DashPathEffect(
                                floatArrayOf(28f, 18f),
                                0f
                            )

                        setPoints(route.points.reversed())
                    }

                    corridorOverlays.add(blue)
                    corridorOverlays.add(yellow)

                    val startMarker = Marker(map).apply {

                        position = GeoPoint(
                            dhaka.lat,
                            dhaka.lon
                        )

                        title = "Dhaka — Start"
                    }

                    val endMarker = Marker(map).apply {

                        position = GeoPoint(
                            kolkata.lat,
                            kolkata.lon
                        )

                        title = "Kolkata — End"
                    }

                    corridorOverlays.add(startMarker)
                    corridorOverlays.add(endMarker)

                    map.overlays.addAll(
                        corridorOverlays
                    )

                    addRouteDots(
                        route.points,
                        route.names
                    )

                    updateNextRouteDot()
                    updatePointerRotation()

                    bringShipToFront()

                    map.invalidate()

                    waterwayInfo.text =
                        "BLUE: DHAKA → KOLKATA | YELLOW: KOLKATA → DHAKA"
                }
            }
        }
    }

    private fun showLiveDirection() {

        val selected = destinations.getOrNull(
            destinationSpinner.selectedItemPosition
        ) ?: return

        val current = lastLocation

        if (current == null) {
            waterwayInfo.text =
                "DIRECTION NEEDS A LIVE GPS FIX"
            return
        }

        removeOverlays(corridorOverlays)
        removeOverlays(directionOverlays)

        corridorOverlays.clear()
        directionOverlays.clear()

        clearRouteDots()

        activeRoutePoints = emptyList()
        activeRouteNames = emptyList()

        waterwayInfo.text =
            "CALCULATING GPS → ${selected.name}..."

        val gpsCopy = Location(current)

        ensureGraphLoaded { graph ->

            if (graph == null) return@ensureGraphLoaded

            executor.execute {

                val route = calculateRoute(
                    graph,
                    GeoPoint(
                        gpsCopy.latitude,
                        gpsCopy.longitude
                    ),
                    GeoPoint(
                        selected.lat,
                        selected.lon
                    ),
                    GPS_SNAP_LIMIT,
                    DESTINATION_SNAP_LIMIT
                )

                runOnUiThread {

                    if (isFinishing || isDestroyed) {
                        return@runOnUiThread
                    }

                    if (route == null) {

                        waterwayInfo.text =
                            "NO CONNECTED WATERWAY NEAR GPS OR DESTINATION"

                        map.invalidate()
                        return@runOnUiThread
                    }

                    activeRoutePoints = route.points
                    activeRouteNames = route.names

                    val red = Polyline().apply {

                        title =
                            "GPS to ${selected.name} — OSM reference"

                        outlinePaint.color = Color.RED
                        outlinePaint.strokeWidth = 17f

                        outlinePaint.style =
                            Paint.Style.STROKE

                        outlinePaint.strokeCap =
                            Paint.Cap.ROUND

                        outlinePaint.strokeJoin =
                            Paint.Join.ROUND

                        setPoints(route.points)
                    }

                    directionOverlays.add(red)

                    val destinationMarker = Marker(map).apply {

                        position = GeoPoint(
                            selected.lat,
                            selected.lon
                        )

                        title = selected.name
                    }

                    directionOverlays.add(
                        destinationMarker
                    )

                    map.overlays.addAll(
                        directionOverlays
                    )

                    addRouteDots(
                        route.points,
                        route.names
                    )

                    updateNextRouteDot()
                    updatePointerRotation()

                    map.controller.setZoom(8.0)

                    bringShipToFront()

                    map.invalidate()

                    waterwayInfo.text =
                        "RED: GPS → ${selected.name} | GPS SNAP ${route.startSnap.toInt()} m"
                }
            }
        }
    }

    // ---------------- GREEN ROUTE DOTS ----------------

    private fun createGreenDot(
        size: Int
    ): BitmapDrawable {

        val bitmap = Bitmap.createBitmap(
            size,
            size,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(bitmap)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 220, 90)
            style = Paint.Style.FILL
        }

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        val center = size / 2f
        val radius = size * 0.36f

        canvas.drawCircle(
            center,
            center,
            radius,
            paint
        )

        canvas.drawCircle(
            center,
            center,
            radius,
            border
        )

        return BitmapDrawable(
            resources,
            bitmap
        )
    }

    private fun getSmallDotIcon(): BitmapDrawable {

        if (smallDotIcon == null) {
            smallDotIcon = createGreenDot(30)
        }

        return smallDotIcon!!
    }

    private fun getLargeDotIcon(): BitmapDrawable {

        if (largeDotIcon == null) {
            largeDotIcon = createGreenDot(48)
        }

        return largeDotIcon!!
    }

    private fun clearRouteDots() {

        routeDotMarkers.forEach {
            map.overlays.remove(it)
        }

        routeDotMarkers.clear()
        routeDotIndices.clear()
    }

    private fun addRouteDots(
        points: List<GeoPoint>,
        names: List<String>
    ) {

        clearRouteDots()

        if (points.size < 2) return

        var accumulated = 0f
        var lastDotDistance = -ROUTE_DOT_INTERVAL

        for (i in points.indices) {

            if (i > 0) {

                accumulated += distanceMeters(
                    points[i - 1].latitude,
                    points[i - 1].longitude,
                    points[i].latitude,
                    points[i].longitude
                )
            }

            if (
                accumulated - lastDotDistance <
                ROUTE_DOT_INTERVAL
            ) {
                continue
            }

            lastDotDistance = accumulated

            val name = names
                .getOrNull(i)
                ?.trim()
                .orEmpty()

            val marker = Marker(map).apply {

                position = points[i]

                title = if (name.isNotBlank()) {
                    name
                } else {
                    "Name not available"
                }

                snippet = if (name.isNotBlank()) {
                    "Name from OpenStreetMap"
                } else {
                    "No mapped name available"
                }

                icon = getSmallDotIcon()

                setAnchor(
                    Marker.ANCHOR_CENTER,
                    Marker.ANCHOR_CENTER
                )

                setOnMarkerClickListener { clicked, _ ->

                    clicked.showInfoWindow()

                    true
                }
            }

            routeDotMarkers.add(marker)
            routeDotIndices.add(i)

            map.overlays.add(marker)
        }

        updateNextRouteDot()
    }

    private fun updateNextRouteDot() {

        val current = lastLocation ?: return

        if (routeDotMarkers.isEmpty()) return
        if (activeRoutePoints.size < 2) return

        var nearestSegment = -1
        var nearestDistance = Float.MAX_VALUE

        for (i in 0 until activeRoutePoints.size - 1) {

            val point = activeRoutePoints[i]

            val distance = distanceMeters(
                current.latitude,
                current.longitude,
                point.latitude,
                point.longitude
            )

            if (distance < nearestDistance) {
                nearestDistance = distance
                nearestSegment = i
            }
        }

        if (nearestSegment < 0) return

        if (nearestDistance > POINTER_ROUTE_LIMIT) {

            routeDotMarkers.forEach {
                it.icon = getSmallDotIcon()
            }

            map.invalidate()
            return
        }

        var nextDot = -1

        for (i in routeDotIndices.indices) {

            if (routeDotIndices[i] >= nearestSegment) {
                nextDot = i
                break
            }
        }

        if (nextDot == -1) {
            nextDot = routeDotMarkers.size - 1
        }

        routeDotMarkers.forEachIndexed { index, marker ->

            marker.icon =
                if (index == nextDot) {
                    getLargeDotIcon()
                } else {
                    getSmallDotIcon()
                }
        }

        map.invalidate()
    }

    // ---------------- OVERLAYS ----------------

    private fun removeOverlays(
        overlays: List<Overlay>
    ) {
        map.overlays.removeAll(overlays)
    }

    private fun bringShipToFront() {

        shipTrack?.let {
            map.overlays.remove(it)
            map.overlays.add(it)
        }

        shipMarker?.let {
            map.overlays.remove(it)
            map.overlays.add(it)
        }
    }

    // ---------------- OVERPASS ----------------

    private fun requestOverpass(
        query: String
    ): JSONObject {

        val connection =
            URL("https://overpass-api.de/api/interpreter")
                .openConnection() as HttpURLConnection

        try {

            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 45000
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
                "data=" + URLEncoder.encode(
                    query,
                    "UTF-8"
                )

            connection.outputStream.use {
                it.write(
                    body.toByteArray(Charsets.UTF_8)
                )
            }

            val code = connection.responseCode

            val stream = if (code in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val response = stream.bufferedReader().use {
                it.readText()
            }

            if (code !in 200..299) {
                throw Exception("Overpass HTTP $code")
            }

            return JSONObject(response)

        } finally {
            connection.disconnect()
        }
    }

    // ---------------- DASHBOARD ----------------

    private fun updateDashboard(
        location: Location?,
        lastKnown: Boolean
    ) {

        if (location == null) {
            info.text = "GPS: WAITING..."
            return
        }

        val speed =
            location.speed.coerceAtLeast(0f)

        val kts = speed * 1.94384f
        val kmh = speed * 3.6f

        val cog = if (
            Build.VERSION.SDK_INT >= 26 &&
            location.hasBearing() &&
            speed >= 1.5f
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

            lastKnown ->
                "LAST KNOWN POSITION — NOT LIVE"

            location.accuracy <= 20f ->
                "GPS: GOOD"

            else ->
                "GPS: ACTIVE / MODERATE"
        }

        val time = SimpleDateFormat(
            "dd-MM-yyyy HH:mm:ss",
            Locale.US
        ).format(
            Date(location.time)
        )

        info.text = """
            $status
            LAT: ${String.format(Locale.US, "%.6f", location.latitude)}
            LON: ${String.format(Locale.US, "%.6f", location.longitude)}
            ACCURACY: ${location.accuracy.toInt()} m
            SPEED: ${String.format(Locale.US, "%.2f", kts)} KTS
            SPEED: ${String.format(Locale.US, "%.2f", kmh)} KM/H
            GPS COG: $cog
            PHONE COMPASS: $compassText
            GPS TIME: $time
        """.trimIndent()
    }

    // ---------------- PERMISSION / LIFECYCLE ----------------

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

            if (hasLocationPermission()) {
                startGPS()
            } else {
                info.text = "LOCATION PERMISSION DENIED"
            }
        }
    }

    override fun onProviderEnabled(provider: String) {
        if (!gpsStarted) startGPS()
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

        if (hasLocationPermission()) {
            startGPS()
        }

        handler.removeCallbacks(staleRunnable)
        handler.postDelayed(
            staleRunnable,
            5000L
        )
    }

    override fun onPause() {

        super.onPause()

        map.onPause()

        stopGPS()

        sensorManager.unregisterListener(this)

        handler.removeCallbacks(staleRunnable)
    }

    override fun onDestroy() {

        handler.removeCallbacksAndMessages(null)

        executor.shutdownNow()

        map.onDetach()

        super.onDestroy()
    }
}
