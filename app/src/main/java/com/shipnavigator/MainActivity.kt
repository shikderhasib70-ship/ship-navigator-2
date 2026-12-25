
package com.shipnavigator

import android.Manifest
import android.app.Activity
import android.content.Context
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
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.widget.*
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.PriorityQueue
import java.util.concurrent.Executors
import kotlin.math.*

class MainActivity : Activity(), LocationListener, SensorEventListener {

    private lateinit var map: RotationMap
    private lateinit var gps: LocationManager
    private lateinit var sensors: SensorManager

    private lateinit var gpsText: TextView
    private lateinit var speedText: TextView
    private lateinit var positionText: TextView
    private lateinit var compassText: TextView
    private lateinit var destinationSpinner: Spinner
    private lateinit var followButton: Button
    private lateinit var directionButton: Button
    private lateinit var layerButton: Button

    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var currentLocation: Location? = null
    private var previousLocation: Location? = null
    private var lastGpsUpdate = 0L

    private var phoneHeading = 0f
    private var mapAngle = 0f

    private var follow = false
    private var directionEnabled = true
    private var satellite = false
    private var gpsStarted = false
    private var routeLoading = false
    private var routeLoaded = false

    private var shipMarker: Marker? = null
    private var routeForward: Polyline? = null
    private var routeReverse: Polyline? = null

    private val dotMarkers = mutableListOf<Marker>()

    private val graph =
        HashMap<Long, MutableList<Pair<Long, Double>>>()

    private val coordinates =
        HashMap<Long, GeoPoint>()

    private val riverNames =
        HashMap<Long, String>()

    private var routePoints = mutableListOf<GeoPoint>()

    private data class Destination(
        val name: String,
        val point: GeoPoint
    )

    private val destinations = listOf(
        Destination("Kolkata", GeoPoint(22.5726, 88.3639)),
        Destination("Narayanganj", GeoPoint(23.6238, 90.4990)),
        Destination("Chandpur", GeoPoint(23.2333, 90.6500)),
        Destination("Hizla", GeoPoint(22.9500, 90.5000)),
        Destination("Barisal", GeoPoint(22.7010, 90.3535)),
        Destination("Kaukhali", GeoPoint(22.6330, 90.0830)),
        Destination("Mongla", GeoPoint(21.6530, 89.6000)),
        Destination("Khulna", GeoPoint(22.8456, 89.5403)),
        Destination("Chalna", GeoPoint(22.5350, 89.5300)),
        Destination("Raimangal", GeoPoint(22.1000, 89.1500)),
        Destination("Haldia", GeoPoint(22.0253, 88.0583)),
        Destination("Budge Budge", GeoPoint(22.4825, 88.1700))
    )

    private var selectedDestination = destinations.first()

    private val normalSource =
        TileSourceFactory.MAPNIK

    private val satelliteSource = XYTileSource(
        "Esri World Imagery",
        0,
        19,
        256,
        ".jpg",
        arrayOf(
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"
        )
    )

    private val permissionCode = 700

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            Configuration.getInstance().userAgentValue = packageName

            gps = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            sensors = getSystemService(Context.SENSOR_SERVICE) as SensorManager

            buildScreen()
            initializeMap()
            initializeDestinations()

            loadWaterwayData()

        } catch (e: Exception) {
            Toast.makeText(
                this,
                "App startup error: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun buildScreen() {

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8, 5, 8, 5)
            setBackgroundColor(Color.rgb(15, 30, 44))
        }

        gpsText = text("GPS: WAITING", 13, Color.YELLOW)
        speedText = text("SOG: -- KTS | -- KM/H", 15, Color.WHITE)
        positionText = text("LAT: --  LON: --", 12, Color.WHITE)
        compassText = text("PHONE COMPASS: --°", 13, Color.CYAN)

        panel.addView(gpsText)
        panel.addView(speedText)
        panel.addView(positionText)
        panel.addView(compassText)

        destinationSpinner = Spinner(this)
        panel.addView(destinationSpinner)

        val firstRow = row()

        firstRow.addView(
            button("MY LOCATION") {
                val loc = currentLocation
                if (loc != null) {
                    map.controller.animateTo(
                        GeoPoint(loc.latitude, loc.longitude)
                    )
                    map.controller.setZoom(15.0)
                } else {
                    Toast.makeText(
                        this,
                        "Waiting for GPS position",
                        Toast.LENGTH_SHORT
                    ).show()
                    requestGps()
                }
            },
            weight()
        )

        followButton = button("FOLLOW: OFF") {
            follow = !follow
            followButton.text =
                if (follow) "FOLLOW: ON" else "FOLLOW: OFF"

            if (follow) {
                currentLocation?.let {
                    map.controller.animateTo(
                        GeoPoint(it.latitude, it.longitude)
                    )
                }
            }
        }

        firstRow.addView(followButton, weight())

        directionButton = button("DIRECTION: ON") {
            directionEnabled = !directionEnabled
            directionButton.text =
                if (directionEnabled) "DIRECTION: ON"
                else "DIRECTION: OFF"

            updateRouteVisibility()
        }

        firstRow.addView(directionButton, weight())
        panel.addView(firstRow)

        val secondRow = row()

        layerButton = button("SATELLITE") {
            satellite = !satellite
            map.setTileSource(
                if (satellite) satelliteSource else normalSource
            )
            layerButton.text =
                if (satellite) "NORMAL MAP" else "SATELLITE"
            map.invalidate()
        }

        secondRow.addView(layerButton, weight())

        secondRow.addView(
            button("RESET NORTH") {
                mapAngle = 0f
                map.setMapOrientation(0f)
                updateShipMarker()
                map.invalidate()
            },
            weight()
        )

        secondRow.addView(
            button("+") {
                map.controller.zoomIn()
            },
            weight()
        )

        secondRow.addView(
            button("-") {
                map.controller.zoomOut()
            },
            weight()
        )

        panel.addView(secondRow)

        root.addView(panel)

        map = RotationMap(this).apply {
            setTileSource(normalSource)
            setMultiTouchControls(true)
            setMinZoomLevel(3.0)
            setMaxZoomLevel(19.0)
            controller.setZoom(7.0)
            controller.setCenter(GeoPoint(23.8103, 90.4125))
        }

        root.addView(
            map,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        val footer = text(
            "AIS NOT CONFIGURED | Visual reference only — NOT a nautical chart",
            10,
            Color.YELLOW
        )

        footer.setPadding(5, 8, 5, 8)
        footer.setBackgroundColor(Color.rgb(15, 30, 44))
        root.addView(footer)

        setContentView(root)
    }

    private fun text(
        value: String,
        size: Int,
        color: Int
    ): TextView {
        return TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            setPadding(3, 3, 3, 3)
        }
    }

    private fun row(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
    }

    private fun weight(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            0,
            44,
            1f
        ).apply {
            setMargins(2, 2, 2, 2)
        }
    }

    private fun button(
        label: String,
        action: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            textSize = 10f
            isAllCaps = false
            setPadding(2, 2, 2, 2)
            setOnClickListener { action() }
        }
    }

    private fun initializeMap() {
        map.setUseDataConnection(true)
        map.isTilesScaledToDpi = true
    }

    private fun initializeDestinations() {

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            destinations.map { it.name }
        )

        adapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item
        )

        destinationSpinner.adapter = adapter

        destinationSpinner.onItemSelectedListener =
            object : android.widget.AdapterView.OnItemSelectedListener {

                override fun onNothingSelected(
                    parent: android.widget.AdapterView<*>?
                ) {}

                override fun onItemSelected(
                    parent: android.widget.AdapterView<*>?,
                    view: android.view.View?,
                    position: Int,
                    id: Long
                ) {
                    if (position !in destinations.indices) return

                    selectedDestination = destinations[position]

                    if (routeLoaded) {
                        calculateRoute()
                    }
                }
            }
    }

    private fun requestGps() {

        val fine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val coarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (fine || coarse) {
            startGps()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                permissionCode
            )
        }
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

        if (requestCode == permissionCode) {
            if (grantResults.any {
                    it == PackageManager.PERMISSION_GRANTED
                }) {
                startGps()
            } else {
                gpsText.text = "GPS: PERMISSION DENIED"
            }
        }
    }

    private fun startGps() {

        if (
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED &&
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        try {
            gps.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1000L,
                1f,
                this
            )

            gps.requestLocationUpdates(
                LocationManager.NETWORK_PROVIDER,
                3000L,
                5f,
                this
            )

            gpsStarted = true
            gpsText.text = "GPS: WAITING FOR FIX"

        } catch (e: Exception) {
            gpsText.text = "GPS ERROR: ${e.message}"
        }
    }

    override fun onLocationChanged(location: Location) {

        if (!location.latitude.isFinite() ||
            !location.longitude.isFinite()
        ) return

        val previous = currentLocation

        if (previous != null) {
            val seconds =
                (location.time - previous.time) / 1000f

            if (seconds > 0f) {
                val distance = previous.distanceTo(location)
                if (distance / seconds > 80f) {
                    gpsText.text = "GPS: POSITION JUMP"
                    return
                }
            }
        }

        previousLocation = currentLocation
        currentLocation = Location(location)
        lastGpsUpdate = System.currentTimeMillis()

        val accuracy =
            if (location.hasAccuracy()) location.accuracy else -1f

        gpsText.text = when {
            accuracy < 0 -> "GPS: FIXED"
            accuracy <= 15 -> "GPS: GOOD ±${accuracy.toInt()} m"
            accuracy <= 50 -> "GPS: WEAK ±${accuracy.toInt()} m"
            else -> "GPS: POOR ±${accuracy.toInt()} m"
        }

        positionText.text =
            "LAT: %.6f   LON: %.6f".format(
                location.latitude,
                location.longitude
            )

        if (location.hasSpeed()) {
            speedText.text =
                "SOG: %.1f KTS | %.1f KM/H".format(
                    location.speed * 1.94384f,
                    location.speed * 3.6f
                )
        } else {
            speedText.text = "SOG: -- KTS | -- KM/H"
        }

        updateShipMarker()

        if (follow) {
            map.controller.animateTo(
                GeoPoint(location.latitude, location.longitude)
            )
        }

        updateRoutePointer()
    }

    private fun updateShipMarker() {

        val location = currentLocation ?: return
        val point = GeoPoint(
            location.latitude,
            location.longitude
        )

        if (shipMarker == null) {
            shipMarker = Marker(map).apply {
                title = "YOUR SHIP — GPS POSITION"
                setAnchor(
                    Marker.ANCHOR_CENTER,
                    Marker.ANCHOR_CENTER
                )
                icon = shipIcon()
            }

            map.overlays.add(shipMarker)
        }

        shipMarker?.position = point

        val heading = if (
            location.hasBearing() &&
            location.hasSpeed() &&
            location.speed > 1.5f
        ) {
            location.bearing
        } else {
            phoneHeading
        }

        shipMarker?.rotation =
            normalize(heading - mapAngle)

        map.invalidate()
    }

    private fun shipIcon(): BitmapDrawable {

        val bitmap = Bitmap.createBitmap(
            80,
            100,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(bitmap)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.CYAN

        val path = Path().apply {
            moveTo(40f, 2f)
            lineTo(72f, 82f)
            lineTo(40f, 65f)
            lineTo(8f, 82f)
            close()
        }

        canvas.drawPath(path, paint)

        paint.color = Color.BLACK
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        canvas.drawPath(path, paint)

        return BitmapDrawable(resources, bitmap)
    }

    private fun loadWaterwayData() {

        if (routeLoading || routeLoaded) return
        routeLoading = true

        gpsText.text = "GPS: WAITING | LOADING RIVER DATA"

        worker.execute {

            try {
                val query = """
                    [out:json][timeout:90];
                    (
                      way["waterway"~"river|canal"]
                      (21.5,87.8,24.5,91.8);
                    );
                    out body;
                    >;
                    out skel qt;
                """.trimIndent()

                val encoded =
                    URLEncoder.encode(query, "UTF-8")

                val url = URL(
                    "https://overpass-api.de/api/interpreter?data=$encoded"
                )

                val connection =
                    url.openConnection() as HttpURLConnection

                connection.connectTimeout = 20000
                connection.readTimeout = 120000
                connection.requestMethod = "GET"
                connection.setRequestProperty(
                    "User-Agent",
                    "ShipNavigator/1.0"
                )

                val response =
                    connection.inputStream.bufferedReader().use {
                        it.readText()
                    }

                connection.disconnect()

                parseWaterways(response)

                handler.post {

                    routeLoading = false

                    if (graph.isEmpty()) {
                        Toast.makeText(
                            this,
                            "No waterway data received",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        routeLoaded = true
                        calculateRoute()
                    }
                }

            } catch (e: Exception) {

                handler.post {
                    routeLoading = false

                    Toast.makeText(
                        this,
                        "River data unavailable: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun parseWaterways(data: String) {

        val elements =
            JSONObject(data).optJSONArray("elements") ?: return

        val ways = mutableListOf<Pair<List<Long>, String>>()

        for (i in 0 until elements.length()) {

            val item = elements.getJSONObject(i)
            val type = item.optString("type")

            if (type == "node") {

                val id = item.optLong("id")

                if (item.has("lat") && item.has("lon")) {
                    coordinates[id] = GeoPoint(
                        item.getDouble("lat"),
                        item.getDouble("lon")
                    )
                }
            }

            if (type == "way") {

                val nodes =
                    item.optJSONArray("nodes") ?: continue

                val tags = item.optJSONObject("tags")
                val name = tags?.optString("name")
                    ?.takeIf {
                        !it.isNullOrBlank() && it != "null"
                    } ?: "Unnamed mapped waterway"

                val ids = mutableListOf<Long>()

                for (j in 0 until nodes.length()) {
                    ids.add(nodes.getLong(j))
                }

                if (ids.size >= 2) {
                    ways.add(ids to name)
                }
            }
        }

        for ((ids, name) in ways) {

            for (i in 0 until ids.size - 1) {

                val a = ids[i]
                val b = ids[i + 1]

                val pa = coordinates[a] ?: continue
                val pb = coordinates[b] ?: continue

                val distance = distanceBetween(pa, pb)

                if (distance <= 0.0 ||
                    distance > 50000.0
                ) continue

                graph.getOrPut(a) {
                    mutableListOf()
                }.add(b to distance)

                graph.getOrPut(b) {
                    mutableListOf()
                }.add(a to distance)

                riverNames[a] = name
                riverNames[b] = name
            }
        }
    }

    private fun distanceBetween(
        a: GeoPoint,
        b: GeoPoint
    ): Double {

        val result = FloatArray(1)

        Location.distanceBetween(
            a.latitude,
            a.longitude,
            b.latitude,
            b.longitude,
            result
        )

        return result[0].toDouble()
    }

    private fun nearestNode(
        point: GeoPoint
    ): Long? {

        var selected: Long? = null
        var nearest = Double.MAX_VALUE

        for ((id, coordinate) in coordinates) {

            if (!graph.containsKey(id)) continue

            val distance = distanceBetween(
                point,
                coordinate
            )

            if (distance < nearest) {
                nearest = distance
                selected = id
            }
        }

        // No straight connector is drawn to the river.
        return if (nearest <= 15000.0) selected else null
    }

    private fun calculateRoute() {

        if (graph.isEmpty()) return

        worker.execute {

            try {

                val start = nearestNode(
                    GeoPoint(23.8103, 90.4125)
                )

                val end = nearestNode(
                    selectedDestination.point
                )

                if (start == null || end == null) {
                    handler.post {
                        Toast.makeText(
                            this,
                            "No nearby connected waterway found",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    return@execute
                }

                val ids = shortestPath(start, end)

                if (ids.size < 2) {
                    handler.post {
                        Toast.makeText(
                            this,
                            "No connected river route found",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    return@execute
                }

                val points = ids.mapNotNull {
                    coordinates[it]
                }

                handler.post {

                    if (points.size >= 2) {
                        routePoints =
                            points.toMutableList()

                        drawRoute(points)
                    }
                }

            } catch (e: Exception) {
                handler.post {
                    Toast.makeText(
                        this,
                        "Route error: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun shortestPath(
        start: Long,
        end: Long
    ): List<Long> {

        data class Node(
            val id: Long,
            val cost: Double
        )

        val queue = PriorityQueue<Node>(
            compareBy { it.cost }
        )

        val distance = HashMap<Long, Double>()
        val previous = HashMap<Long, Long>()

        distance[start] = 0.0
        queue.add(Node(start, 0.0))

        while (queue.isNotEmpty()) {

            val current = queue.poll()

            if (current.cost >
                (distance[current.id] ?: Double.MAX_VALUE)
            ) continue

            if (current.id == end) break

            for ((next, weight) in
                graph[current.id] ?: emptyList()
            ) {

                val newCost = current.cost + weight

                if (newCost <
                    (distance[next] ?: Double.MAX_VALUE)
                ) {

                    distance[next] = newCost
                    previous[next] = current.id

                    queue.add(
                        Node(next, newCost)
                    )
                }
            }
        }

        if (!distance.containsKey(end)) {
            return emptyList()
        }

        val path = mutableListOf<Long>()
        var current: Long? = end

        while (current != null) {

            path.add(current)

            if (current == start) break

            current = previous[current]
        }

        if (path.lastOrNull() != start) {
            return emptyList()
        }

        path.reverse()
        return path
    }

    private fun drawRoute(
        points: List<GeoPoint>
    ) {

        routeForward?.let {
            map.overlays.remove(it)
        }

        routeReverse?.let {
            map.overlays.remove(it)
        }

        dotMarkers.forEach {
            map.overlays.remove(it)
        }

        dotMarkers.clear()

        routeForward = Polyline().apply {
            setPoints(points)
            outlinePaint.color =
                Color.rgb(20, 105, 255)
            outlinePaint.strokeWidth = 13f
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
            title = "Dhaka to ${selectedDestination.name}"
        }

        routeReverse = Polyline().apply {
            setPoints(points)
            outlinePaint.color = Color.YELLOW
            outlinePaint.strokeWidth = 5f
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.pathEffect =
                DashPathEffect(
                    floatArrayOf(18f, 13f),
                    0f
                )
            title = "${selectedDestination.name} to Dhaka"
        }

        map.overlays.add(routeForward)
        map.overlays.add(routeReverse)

        addGreenDots(points)
        updateRouteVisibility()

        map.invalidate()
    }

    private fun addGreenDots(
        points: List<GeoPoint>
    ) {

        var totalDistance = 0.0
        var nextDistance = 10000.0

        for (i in 1 until points.size) {

            totalDistance += distanceBetween(
                points[i - 1],
                points[i]
            )

            if (totalDistance >= nextDistance) {

                val point = points[i]

                val marker = Marker(map).apply {
                    position = point
                    setAnchor(
                        Marker.ANCHOR_CENTER,
                        Marker.ANCHOR_CENTER
                    )
                    icon = dotIcon()
                    title = riverNamesNear(point)
                }

                marker.setOnMarkerClickListener {
                    Toast.makeText(
                        this,
                        it.title,
                        Toast.LENGTH_LONG
                    ).show()
                    true
                }

                dotMarkers.add(marker)
                map.overlays.add(marker)

                nextDistance += 10000.0
            }
        }

        updateRoutePointer()
    }

    private fun riverNamesNear(
        point: GeoPoint
    ): String {

        var bestName = "Unnamed mapped waterway"
        var bestDistance = Double.MAX_VALUE

        for ((id, name) in riverNames) {

            val p = coordinates[id] ?: continue

            val distance = distanceBetween(
                point,
                p
            )

            if (distance < bestDistance) {
                bestDistance = distance
                bestName = name
            }
        }

        return bestName
    }

    private fun dotIcon(): BitmapDrawable {

        val size = 24

        val bitmap = Bitmap.createBitmap(
            size,
            size,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(bitmap)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GREEN
            style = Paint.Style.FILL
        }

        canvas.drawCircle(
            12f,
            12f,
            10f,
            paint
        )

        paint.color = Color.WHITE
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f

        canvas.drawCircle(
            12f,
            12f,
            10f,
            paint
        )

        return BitmapDrawable(resources, bitmap)
    }

    private fun updateRoutePointer() {

        val location = currentLocation ?: return

        if (routePoints.size < 2) return

        val position = GeoPoint(
            location.latitude,
            location.longitude
        )

        var nearestIndex = -1
        var nearestDistance = Double.MAX_VALUE

        for (i in 0 until routePoints.size - 1) {

            val distance = distanceBetween(
                position,
                routePoints[i]
            )

            if (distance < nearestDistance) {
                nearestDistance = distance
                nearestIndex = i
            }
        }

        if (nearestIndex < 0 ||
            nearestDistance > 2500.0
        ) return

        val a = routePoints[nearestIndex]
        val b = routePoints[nearestIndex + 1]

        val bearing = bearingBetween(a, b)

        shipMarker?.rotation =
            normalize(bearing - mapAngle)

        map.invalidate()
    }

    private fun bearingBetween(
        a: GeoPoint,
        b: GeoPoint
    ): Float {

        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val lon = Math.toRadians(
            b.longitude - a.longitude
        )

        val y = sin(lon) * cos(lat2)

        val x =
            cos(lat1) * sin(lat2) -
            sin(lat1) * cos(lat2) * cos(lon)

        return normalize(
            Math.toDegrees(
                atan2(y, x)
            ).toFloat()
        )
    }

    private fun normalize(
        value: Float
    ): Float {
        return ((value % 360f) + 360f) % 360f
    }

    override fun onSensorChanged(
        event: android.hardware.SensorEvent?
    ) {

        if (event == null ||
            event.sensor.type != Sensor.TYPE_ROTATION_VECTOR
        ) return

        val matrix = FloatArray(9)
        val orientation = FloatArray(3)

        SensorManager.getRotationMatrixFromVector(
            matrix,
            event.values
        )

        SensorManager.getOrientation(
            matrix,
            orientation
        )

        phoneHeading = normalize(
            Math.toDegrees(
                orientation[0].toDouble()
            ).toFloat()
        )

        compassText.text =
            "PHONE COMPASS: %.0f°".format(phoneHeading)

        val loc = currentLocation

        if (loc == null ||
            !loc.hasBearing() ||
            loc.speed < 1.5f
        ) {
            updateShipMarker()
        }
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {}

    override fun onProviderDisabled(
        provider: String
    ) {
        gpsText.text = "GPS: PROVIDER DISABLED"
    }

    override fun onProviderEnabled(
        provider: String
    ) {
        gpsText.text = "GPS: PROVIDER ENABLED"
    }

    override fun onStatusChanged(
        provider: String?,
        status: Int,
        extras: Bundle?
    ) {}

    override fun onResume() {
        super.onResume()

        if (::map.isInitialized) {
            map.onResume()
        }

        if (::sensors.isInitialized) {
            val sensor = sensors.getDefaultSensor(
                Sensor.TYPE_ROTATION_VECTOR
            )

            if (sensor != null) {
                sensors.registerListener(
                    this,
                    sensor,
                    SensorManager.SENSOR_DELAY_UI
                )
            }
        }

        if (::gps.isInitialized) {
            requestGps()
        }
    }

    override fun onPause() {
        super.onPause()

        if (::map.isInitialized) {
            map.onPause()
        }

        if (::sensors.isInitialized) {
            sensors.unregisterListener(this)
        }

        if (::gps.isInitialized) {
            try {
                gps.removeUpdates(this)
            } catch (_: Exception) {
            }
        }

        gpsStarted = false
    }

    override fun onDestroy() {
        super.onDestroy()

        try {
            worker.shutdownNow()

            if (::map.isInitialized) {
                map.onDetach()
            }
        } catch (_: Exception) {
        }
    }

    inner class RotationMap(
        context: Context
    ) : MapView(context) {

        private var previousAngle = 0f
        private var rotating = false

        private fun angle(
            event: MotionEvent
        ): Float {

            val dx =
                event.getX(1) - event.getX(0)

            val dy =
                event.getY(1) - event.getY(0)

            return Math.toDegrees(
                atan2(dy, dx).toDouble()
            ).toFloat()
        }

        override fun dispatchTouchEvent(
            event: MotionEvent
        ): Boolean {

            when (event.actionMasked) {

                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) {
                        previousAngle = angle(event)
                        rotating = true
                    }
                }

                MotionEvent.ACTION_MOVE -> {

                    if (rotating &&
                        event.pointerCount >= 2
                    ) {

                        val currentAngle = angle(event)

                        var delta =
                            currentAngle - previousAngle

                        if (delta > 180f) {
                            delta -= 360f
                        }

                        if (delta < -180f) {
                            delta += 360f
                        }

                        mapAngle = normalize(
                            mapAngle + delta
                        )

                        setMapOrientation(mapAngle)

                        previousAngle = currentAngle

                        updateShipMarker()
                        updateRoutePointer()

                        return true
                    }
                }

                MotionEvent.ACTION_POINTER_UP,
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    rotating = false
                }
            }

            return super.dispatchTouchEvent(event)
        }
    }
}
