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
import android.graphics.DashPathEffect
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
import org.osmdroid.views.overlay.Polyline
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.PriorityQueue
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
    private lateinit var directionSpinner: Spinner
    private lateinit var followButton: Button
    private lateinit var compassButton: Button
    private lateinit var mapTypeButton: Button

    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager

    private var shipMarker: Marker? = null
    private var shipTrack: Polyline? = null
    private var lastLocation: Location? = null

    private val trackPoints = mutableListOf<GeoPoint>()

    private val corridorOverlays = mutableListOf<org.osmdroid.views.overlay.Overlay>()
    private val directionOverlays = mutableListOf<org.osmdroid.views.overlay.Overlay>()

    private var followShip = false
    private var compassEnabled = true
    private var autoMapRotation = true
    private var recenterOnNextFix = false
    private var satelliteEnabled = false

    private var compassText = "Unavailable"
    private var filteredHeading: Float? = null
    private var lastTouchAngle: Float? = null

    @Volatile
    private var waterwayGraph: WaterwayGraph? = null

    @Volatile
    private var graphLoading = false

    private val graphCallbacks = mutableListOf<(WaterwayGraph?) -> Unit>()

    private val executor = Executors.newFixedThreadPool(2)
    private val handler = Handler(Looper.getMainLooper())

    private val dhaka = Destination("Dhaka", 23.8103, 90.4125)
    private val kolkata = Destination("Kolkata", 22.5726, 88.3639)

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

    private data class NodePoint(
        val id: Long,
        val lat: Double,
        val lon: Double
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
        val startSnapMeters: Float,
        val endSnapMeters: Float
    )

    companion object {
        private const val GPS_PERMISSION = 100
        private const val MAX_ACCURACY = 75f
        private const val MAX_JUMP_SPEED = 12f

        // GPS থেকে নদীর নিকটতম mapped node পর্যন্ত সর্বোচ্চ দূরত্ব।
        private const val GPS_SNAP_LIMIT_METERS = 2500f

        // Destination শহরের কেন্দ্র থেকে নদীর mapped node পর্যন্ত সীমা।
        private const val DESTINATION_SNAP_LIMIT_METERS = 20000f

        // Overpass ডেটা ঢাকা-কলকাতা করিডরের জন্য।
        private const val SOUTH = 21.45
        private const val NORTH = 24.10
        private const val WEST = 87.75
        private const val EAST = 91.20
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
                    info.text =
                        "GPS: LOST / NO RECENT FIX\nLast update: ${age / 1000}s ago"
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

        // অ্যাপ চালু হলে ঢাকা-কলকাতা নদীপথের ডেটা লোড হবে।
        ensureGraphLoaded { graph ->
            if (graph == null) {
                waterwayInfo.text =
                    "WATERWAY DATA UNAVAILABLE — CHECK INTERNET"
            } else {
                buildMainCorridor(graph)
            }
        }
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
            listOf(
                "DIRECTION OFF",
                "DIRECTION ON"
            )
        )

        directionAdapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item
        )

        directionSpinner.adapter = directionAdapter

        val routeButton = makeButton("APPLY")
        routeButton.setOnClickListener {
            showSelectedRoute()
        }

        destinationRow.addView(
            destinationSpinner,
            LinearLayout.LayoutParams(0, 46, 1.1f)
        )

        destinationRow.addView(
            directionSpinner,
            LinearLayout.LayoutParams(0, 46, 1.0f)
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
            controller.setCenter(GeoPoint(dhaka.lat, dhaka.lon))
        }

        // দুই আঙুল দিয়ে হাতে ম্যাপ ঘোরানো।
        // হাতে ঘোরালে Auto Rotate বন্ধ হবে।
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
            text = "WATERWAYS: LOADING..."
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

        compassButton = makeButton("AUTO ROTATE: ON")
        compassButton.setOnClickListener {
            compassEnabled = !compassEnabled
            autoMapRotation = compassEnabled

            if (compassEnabled) {
                compassButton.text = "AUTO ROTATE: ON"
                startCompass()
            } else {
                compassButton.text = "AUTO ROTATE: OFF"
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
            autoMapRotation = false
            map.mapOrientation = 0f
            compassButton.text = "AUTO ROTATE: OFF"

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
            text =
                "VISUAL AID ONLY — NOT CERTIFIED MARINE NAVIGATION"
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

    // ---------------------------------------------------------
    // GPS
    // ---------------------------------------------------------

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
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)

            val networkEnabled =
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)

            if (!gpsEnabled && !networkEnabled) {
                info.text = "LOCATION IS DISABLED"

                startActivity(
                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                )

                return
            }

            val providers = mutableListOf<String>()

            if (gpsEnabled) providers.add(LocationManager.GPS_PROVIDER)
            if (networkEnabled) providers.add(LocationManager.NETWORK_PROVIDER)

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

    private fun myLocation() {
        if (!hasFinePermission() && !hasCoarsePermission()) {
            requestGPSPermission()
            return
        }

        followShip = false
        followButton.text = "FOLLOW: OFF"
        recenterOnNextFix = true

        val provider = try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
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
                    location.accuracy + 30f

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

        if (recenterOnNextFix) {
            recenterOnNextFix = false

            map.controller.animateTo(
                GeoPoint(location.latitude, location.longitude)
            )

            map.controller.setZoom(16.0)
            map.invalidate()
        }
    }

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

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
        canvas.drawPath(path, border)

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
                        outlinePaint.color = Color.rgb(255, 190, 0)
                        outlinePaint.strokeWidth = 10f
                    }

                    map.overlays.add(shipTrack)
                }

                shipTrack?.setPoints(trackPoints)
            }
        }

        if (shipMarker == null) {
            shipMarker = Marker(map).apply {
                title = "Ship Position"
                icon = createShipIcon()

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

    // ---------------------------------------------------------
    // WATERWAY GRAPH AND ROUTING
    // ---------------------------------------------------------

    private fun ensureGraphLoaded(
        callback: (WaterwayGraph?) -> Unit
    ) {
        val existing = waterwayGraph

        if (existing != null) {
            callback(existing)
            return
        }

        graphCallbacks.add(callback)

        if (graphLoading) return

        graphLoading = true

        waterwayInfo.text =
            "LOADING OSM RIVER / CANAL NETWORK..."

        executor.execute {
            var result: WaterwayGraph? = null
            var error: String? = null

            try {
                val query = """
                    [out:json][timeout:90];
                    (
                      way["waterway"~"^(river|canal)$"]
                      ($SOUTH,$WEST,$NORTH,$EAST);
                    );
                    out body;
                    >;
                    out skel qt;
                """.trimIndent()

                val json = requestOverpass(query)
                result = parseWaterwayGraph(json)

                if (result.nodes.isEmpty() || result.edges.isEmpty()) {
                    throw Exception("No connected waterway graph found")
                }

            } catch (e: Exception) {
                error = e.message ?: "Waterway data unavailable"
            }

            runOnUiThread {
                graphLoading = false

                if (isFinishing || isDestroyed) return@runOnUiThread

                waterwayGraph = result

                if (error != null) {
                    waterwayInfo.text =
                        "WATERWAY DATA UNAVAILABLE"
                }

                val callbacks = graphCallbacks.toList()
                graphCallbacks.clear()

                callbacks.forEach {
                    it(result)
                }
            }
        }
    }

    private fun parseWaterwayGraph(
        json: JSONObject
    ): WaterwayGraph {
        val elements = json.optJSONArray("elements")
            ?: return WaterwayGraph(emptyMap(), emptyMap())

        val nodes = mutableMapOf<Long, NodePoint>()
        val ways = mutableListOf<JSONObject>()

        // প্রথমে সব node coordinate সংগ্রহ।
        for (i in 0 until elements.length()) {
            val element = elements.optJSONObject(i) ?: continue

            when (element.optString("type")) {
                "node" -> {
                    val id = element.optLong("id", -1L)
                    val lat = element.optDouble("lat", Double.NaN)
                    val lon = element.optDouble("lon", Double.NaN)

                    if (
                        id >= 0 &&
                        lat.isFinite() &&
                        lon.isFinite() &&
                        lat in -90.0..90.0 &&
                        lon in -180.0..180.0
                    ) {
                        nodes[id] = NodePoint(id, lat, lon)
                    }
                }

                "way" -> {
                    val tags = element.optJSONObject("tags")
                        ?: JSONObject()

                    val waterway = tags.optString("waterway")

                    if (waterway == "river" || waterway == "canal") {
                        ways.add(element)
                    }
                }
            }
        }

        val adjacency = mutableMapOf<Long, MutableList<Edge>>()

        // শুধু সংযুক্ত নদী/খালের way-গুলো graph-এ যোগ হবে।
        for (way in ways) {
            val nodeIds = way.optJSONArray("nodes") ?: continue

            if (nodeIds.length() < 2) continue

            for (i in 0 until nodeIds.length() - 1) {
                val firstId = nodeIds.optLong(i, -1L)
                val secondId = nodeIds.optLong(i + 1, -1L)

                if (firstId < 0 || secondId < 0) continue

                val first = nodes[firstId] ?: continue
                val second = nodes[secondId] ?: continue

                val distance = distanceMeters(
                    first.lat,
                    first.lon,
                    second.lat,
                    second.lon
                ).toDouble()

                if (distance <= 0.0 || distance > 100000.0) continue

                adjacency.getOrPut(firstId) {
                    mutableListOf()
                }.add(
                    Edge(secondId, distance)
                )

                adjacency.getOrPut(secondId) {
                    mutableListOf()
                }.add(
                    Edge(firstId, distance)
                )
            }
        }

        return WaterwayGraph(
            nodes = nodes,
            edges = adjacency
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
        maximumDistance: Float
    ): Pair<Long, Float>? {
        var nearestId: Long? = null
        var nearestDistance = Float.MAX_VALUE

        for ((id, node) in graph.nodes) {
            val distance = distanceMeters(
                point.latitude,
                point.longitude,
                node.lat,
                node.lon
            )

            if (distance < nearestDistance) {
                nearestDistance = distance
                nearestId = id
            }
        }

        if (nearestId == null || nearestDistance > maximumDistance) {
            return null
        }

        return Pair(nearestId, nearestDistance)
    }

    private fun shortestPath(
        graph: WaterwayGraph,
        startId: Long,
        endId: Long
    ): List<GeoPoint>? {
        if (!graph.nodes.containsKey(startId)) return null
        if (!graph.nodes.containsKey(endId)) return null

        val distances = mutableMapOf<Long, Double>()
        val previous = mutableMapOf<Long, Long>()

        val queue = PriorityQueue<QueueItem>(
            compareBy { it.distance }
        )

        distances[startId] = 0.0
        queue.add(QueueItem(startId, 0.0))

        while (queue.isNotEmpty()) {
            val current = queue.poll()

            if (current.distance > (distances[current.id] ?: Double.MAX_VALUE)) {
                continue
            }

            if (current.id == endId) break

            val neighbours = graph.edges[current.id] ?: continue

            for (edge in neighbours) {
                val newDistance = current.distance + edge.distance
                val oldDistance =
                    distances[edge.to] ?: Double.MAX_VALUE

                if (newDistance < oldDistance) {
                    distances[edge.to] = newDistance
                    previous[edge.to] = current.id

                    queue.add(
                        QueueItem(edge.to, newDistance)
                    )
                }
            }
        }

        if (!distances.containsKey(endId)) return null

        val routeIds = mutableListOf<Long>()
        var currentId = endId

        routeIds.add(currentId)

        while (currentId != startId) {
            currentId = previous[currentId] ?: return null
            routeIds.add(currentId)

            if (routeIds.size > graph.nodes.size) return null
        }

        routeIds.reverse()

        return routeIds.mapNotNull { id ->
            graph.nodes[id]?.let {
                GeoPoint(it.lat, it.lon)
            }
        }
    }

    private fun calculateRoute(
        graph: WaterwayGraph,
        start: GeoPoint,
        end: GeoPoint,
        startLimit: Float,
        endLimit: Float
    ): RouteResult? {
        val startNode = findNearestNode(
            graph,
            start,
            startLimit
        ) ?: return null

        val endNode = findNearestNode(
            graph,
            end,
            endLimit
        ) ?: return null

        val points = shortestPath(
            graph,
            startNode.first,
            endNode.first
        ) ?: return null

        if (points.size < 2) return null

        return RouteResult(
            points = points,
            startSnapMeters = startNode.second,
            endSnapMeters = endNode.second
        )
    }

    private fun buildMainCorridor(graph: WaterwayGraph) {
        executor.execute {
            val route = calculateRoute(
                graph,
                GeoPoint(dhaka.lat, dhaka.lon),
                GeoPoint(kolkata.lat, kolkata.lon),
                DESTINATION_SNAP_LIMIT_METERS,
                DESTINATION_SNAP_LIMIT_METERS
            )

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread

                removeOverlays(corridorOverlays)
                corridorOverlays.clear()

                if (route == null) {
                    waterwayInfo.text =
                        "NO CONNECTED OSM WATERWAY ROUTE FOUND"

                    map.invalidate()
                    return@runOnUiThread
                }

                // একই নদীর centerline-এ দুই দিক দেখানো হবে।
                // নীল: ঢাকা → কলকাতা।
                // হলুদ ড্যাশ: কলকাতা → ঢাকা।
                val blueLine = Polyline().apply {
                    title = "Dhaka to Kolkata — OSM waterway reference"
                    outlinePaint.color = Color.rgb(0, 115, 255)
                    outlinePaint.strokeWidth = 17f
                    setPoints(route.points)
                }

                val yellowLine = Polyline().apply {
                    title = "Kolkata to Dhaka — reverse direction"
                    outlinePaint.color = Color.YELLOW
                    outlinePaint.strokeWidth = 8f
                    outlinePaint.pathEffect =
                        DashPathEffect(floatArrayOf(25f, 18f), 0f)

                    setPoints(route.points.reversed())
                }

                corridorOverlays.add(blueLine)
                corridorOverlays.add(yellowLine)

                val dhakaMarker = Marker(map).apply {
                    position = GeoPoint(dhaka.lat, dhaka.lon)
                    title = "Dhaka"
                    snippet = "Blue route starts here"
                }

                val kolkataMarker = Marker(map).apply {
                    position = GeoPoint(kolkata.lat, kolkata.lon)
                    title = "Kolkata"
                    snippet = "Yellow route starts here"
                }

                corridorOverlays.add(dhakaMarker)
                corridorOverlays.add(kolkataMarker)

                map.overlays.addAll(corridorOverlays)

                bringShipOverlaysToFront()
                map.invalidate()

                waterwayInfo.text =
                    "OSM WATERWAY PATH LOADED — NOT VERIFIED LIGHTER TRAFFIC DATA"
            }
        }
    }

    // ---------------------------------------------------------
    // DIRECTION MODE
    // ---------------------------------------------------------

    private fun showSelectedRoute() {
        val directionOn =
            directionSpinner.selectedItemPosition == 1

        if (directionOn) {
            showLiveDirection()
        } else {
            showMainCorridor()
        }
    }

    private fun showMainCorridor() {
        removeOverlays(directionOverlays)
        directionOverlays.clear()

        if (corridorOverlays.isEmpty()) {
            waterwayInfo.text =
                "LOADING DHAKA — KOLKATA WATERWAY..."

            ensureGraphLoaded { graph ->
                if (graph != null) {
                    buildMainCorridor(graph)
                }
            }

            return
        }

        removeOverlays(corridorOverlays)
        map.overlays.addAll(corridorOverlays)

        waterwayInfo.text =
            "BLUE: DHAKA → KOLKATA | YELLOW: KOLKATA → DHAKA"

        bringShipOverlaysToFront()
        map.invalidate()
    }

    private fun showLiveDirection() {
        val selected = destinations.getOrNull(
            destinationSpinner.selectedItemPosition
        ) ?: return

        val current = lastLocation

        if (current == null) {
            waterwayInfo.text =
                "DIRECTION UNAVAILABLE — WAITING FOR LIVE GPS"
            return
        }

        removeOverlays(corridorOverlays)
        removeOverlays(directionOverlays)
        directionOverlays.clear()

        waterwayInfo.text =
            "CALCULATING RIVER DIRECTION: GPS → ${selected.name}"

        ensureGraphLoaded { graph ->
            if (graph == null) {
                waterwayInfo.text =
                    "DIRECTION UNAVAILABLE — NO WATERWAY DATA"
                return@ensureGraphLoaded
            }

            val gpsCopy = Location(current)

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
                    GPS_SNAP_LIMIT_METERS,
                    DESTINATION_SNAP_LIMIT_METERS
                )

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread

                    removeOverlays(directionOverlays)
                    directionOverlays.clear()

                    if (route == null) {
                        waterwayInfo.text =
                            "NO CONNECTED WATERWAY NEAR GPS OR DESTINATION"

                        map.invalidate()
                        return@runOnUiThread
                    }

                    // লাল লাইন কেবল নদী/খালের graph-এর ওপর।
                    // GPS থেকে নদী পর্যন্ত কোনো সোজা লাইন আঁকা হয় না।
                    val redLine = Polyline().apply {
                        title =
                            "GPS to ${selected.name} — OSM waterway reference"

                        outlinePaint.color = Color.RED
                        outlinePaint.strokeWidth = 19f

                        setPoints(route.points)
                    }

                    directionOverlays.add(redLine)

                    val destinationMarker = Marker(map).apply {
                        position = GeoPoint(
                            selected.lat,
                            selected.lon
                        )

                        title = selected.name
                        snippet = "Selected destination"
                    }

                    directionOverlays.add(destinationMarker)

                    map.overlays.addAll(directionOverlays)

                    val firstPoint = route.points.first()

                    map.controller.animateTo(firstPoint)
                    map.controller.setZoom(8.0)

                    bringShipOverlaysToFront()
                    map.invalidate()

                    waterwayInfo.text =
                        "RED DIRECTION: GPS → ${selected.name} | GPS river snap: ${route.startSnapMeters.toInt()} m"
                }
            }
        }
    }

    private fun removeOverlays(
        overlays: List<org.osmdroid.views.overlay.Overlay>
    ) {
        if (overlays.isNotEmpty()) {
            map.overlays.removeAll(overlays)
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

    // ---------------------------------------------------------
    // OVERPASS REQUEST
    // ---------------------------------------------------------

    private fun requestOverpass(query: String): JSONObject {
        val connection =
            URL("https://overpass-api.de/api/interpreter")
                .openConnection() as HttpURLConnection

        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 30000
            connection.readTimeout = 100000
            connection.doOutput = true

            connection.setRequestProperty(
                "User-Agent",
                "ShipNavigator/1.0 ($packageName)"
            )

            connection.setRequestProperty(
                "Content-Type",
                "application/x-www-form-urlencoded; charset=UTF-8"
            )

            val body = "data=" + URLEncoder.encode(
                query,
                "UTF-8"
            )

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

    // ---------------------------------------------------------
    // DASHBOARD
    // ---------------------------------------------------------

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

    // ---------------------------------------------------------
    // COMPASS AND AUTOMATIC MAP ROTATION
    // ---------------------------------------------------------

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

        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) {
            return
        }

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
            val difference =
                ((heading - old + 540f) % 360f) - 180f

            (old + difference * 0.25f + 360f) % 360f
        }

        val finalHeading = filteredHeading ?: heading
        val location = lastLocation

        val movingWithCog =
            location != null &&
                Build.VERSION.SDK_INT >= 26 &&
                location.hasBearing() &&
                location.speed >= 1.5f

        if (!movingWithCog) {
            shipMarker?.rotation = finalHeading
        }

        // Google Maps-এর মতো ফোনের দিক অনুযায়ী ম্যাপ ঘুরবে।
        if (autoMapRotation) {
            map.mapOrientation =
                (360f - finalHeading + 360f) % 360f
        }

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
        map.invalidate()
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {
        if (accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) {
            compassText = "Compass needs calibration"
            updateDashboard(lastLocation, false)
        }
    }

    // ---------------------------------------------------------
    // PERMISSIONS AND LIFECYCLE
    // ---------------------------------------------------------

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

        handler.removeCallbacks(staleGpsRunnable)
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
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        map.onDetach()

        super.onDestroy()
    }
}
