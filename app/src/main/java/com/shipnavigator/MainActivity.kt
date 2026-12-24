
package com.shipnavigator

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.view.Surface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity(), LocationListener, SensorEventListener {

    private lateinit var map: MapView
    private lateinit var info: TextView
    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager

    private var shipMarker: Marker? = null
    private var lastLocation: Location? = null

    private var compassText = "Unavailable"
    private var compassEnabled = true
    private var followShip = true
    private var gpsStarted = false

    private var compassSensor: Sensor? = null
    private var filteredHeading: Float? = null

    companion object {
        private const val GPS_PERMISSION = 100
        private const val MAX_ACCURACY_METERS = 50f
        private const val MAX_JUMP_SPEED = 12f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Configuration.getInstance().userAgentValue = packageName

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
            setTextColor(Color.WHITE)
            setPadding(16, 16, 16, 16)
        }

        info = TextView(this).apply {
            text = "GPS: INITIALIZING..."
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(12, 12, 12, 12)
        }

        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(7.0)
            controller.setCenter(GeoPoint(23.6850, 90.3563))
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val locationButton = Button(this).apply {
            text = "MY LOCATION"
            setOnClickListener {
                startGPS()
            }
        }

        val followButton = Button(this).apply {
            text = "FOLLOW: ON"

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

    private fun requestGPSPermission() {

        if (!hasFinePermission()) {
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

        if (!hasFinePermission()) {
            info.text =
                "PRECISE LOCATION REQUIRED\nAllow precise location in app settings."
            requestGPSPermission()
            return
        }

        try {
            locationManager.removeUpdates(this)
        } catch (_: Exception) {
        }

        gpsStarted = false

        info.text = "GPS: SEARCHING FOR SATELLITES..."

        try {
            if (!locationManager.isProviderEnabled(
                    LocationManager.GPS_PROVIDER
                )
            ) {
                info.text =
                    "GPS IS DISABLED\nTurn on phone Location/GPS."
                return
            }

            val oldLocation = try {
                locationManager.getLastKnownLocation(
                    LocationManager.GPS_PROVIDER
                )
            } catch (_: Exception) {
                null
            }

            if (oldLocation != null) {
                val age =
                    System.currentTimeMillis() - oldLocation.time

                if (
                    age in 0..120000 &&
                    oldLocation.hasAccuracy() &&
                    oldLocation.accuracy <= MAX_ACCURACY_METERS
                ) {
                    lastLocation = oldLocation
                    updateShipPosition(oldLocation)
                    updateDashboard(oldLocation, true)
                }
            }

            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                2000L,
                0f,
                this
            )

            gpsStarted = true

            if (lastLocation == null) {
                info.text =
                    "GPS: WAITING FOR FIX...\nKeep phone near open sky."
            }

        } catch (e: SecurityException) {
            info.text = "GPS PERMISSION ERROR"
        } catch (e: Exception) {
            info.text = "GPS ERROR: ${e.message}"
        }
    }

    override fun onLocationChanged(location: Location) {

        if (
            !location.latitude.isFinite() ||
            !location.longitude.isFinite() ||
            location.latitude !in -90.0..90.0 ||
            location.longitude !in -180.0..180.0
        ) {
            return
        }

        if (!location.hasAccuracy()) {
            return
        }

        // Reject poor accuracy readings.
        if (location.accuracy > MAX_ACCURACY_METERS) {
            info.text =
                "GPS: WEAK SIGNAL\nAccuracy: ${location.accuracy} m\nWaiting for better GPS..."
            return
        }

        val previous = lastLocation

        if (previous != null) {

            // Reject older GPS updates.
            if (location.time <= previous.time) {
                return
            }

            val elapsedSeconds =
                (location.time - previous.time) / 1000f

            if (elapsedSeconds <= 0f) {
                return
            }

            val distance = previous.distanceTo(location)

            // Allow normal vessel movement and GPS uncertainty.
            val allowedDistance =
                (elapsedSeconds * MAX_JUMP_SPEED) +
                previous.accuracy +
                location.accuracy +
                30f

            if (distance > allowedDistance) {
                info.text =
                    "GPS: POSITION JUMP DETECTED\nWaiting for stable GPS..."
                return
            }
        }

        lastLocation = location

        updateShipPosition(location)
        updateDashboard(location, false)
    }

    private fun updateShipPosition(location: Location) {

        val point = GeoPoint(
            location.latitude,
            location.longitude
        )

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

        // GPS course is not the phone compass.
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
            if (location.hasSpeed()) {
                location.speed * 1.94384
            } else {
                0.0
            }

        val speedKmh =
            if (location.hasSpeed()) {
                location.speed * 3.6
            } else {
                0.0
            }

        val accuracy =
            if (location.hasAccuracy()) {
                location.accuracy
            } else {
                0f
            }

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

        info.text = """
            $status
            Latitude: ${String.format(Locale.US, "%.6f", location.latitude)}
            Longitude: ${String.format(Locale.US, "%.6f", location.longitude)}
            Accuracy: ${String.format(Locale.US, "%.1f", accuracy)} m
            Speed: ${String.format(Locale.US, "%.2f", speedKts)} KTS
            Speed: ${String.format(Locale.US, "%.2f", speedKmh)} KM/H
            GPS COG: $cog
            Phone Compass: ${if (compassEnabled) compassText else "OFF"}
            GPS Time: ${location.time}
        """.trimIndent()
    }

    private fun startCompass() {

        sensorManager.unregisterListener(this)

        if (!compassEnabled) return

        compassSensor = sensorManager.getDefaultSensor(
            Sensor.TYPE_ROTATION_VECTOR
        )

        if (compassSensor == null) {
            compassText = "Sensor unavailable"
            updateDashboard(lastLocation, false)
            return
        }

        sensorManager.registerListener(
            this,
            compassSensor,
            SensorManager.SENSOR_DELAY_UI
        )
    }

    override fun onSensorChanged(event: SensorEvent?) {

        if (!compassEnabled || event == null) return

        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) {
            return
        }

        val rotation = FloatArray(9)
        val adjustedRotation = FloatArray(9)
        val orientation = FloatArray(3)

        SensorManager.getRotationMatrixFromVector(
            rotation,
            event.values
        )

        val displayRotation = windowManager.defaultDisplay.rotation

        val axes = when (displayRotation) {
            Surface.ROTATION_90 ->
                Pair(
                    SensorManager.AXIS_Y,
                    SensorManager.AXIS_MINUS_X
                )

            Surface.ROTATION_180 ->
                Pair(
                    SensorManager.AXIS_MINUS_X,
                    SensorManager.AXIS_MINUS_Z
                )

            Surface.ROTATION_270 ->
                Pair(
                    SensorManager.AXIS_MINUS_Y,
                    SensorManager.AXIS_X
                )

            else ->
                Pair(
                    SensorManager.AXIS_X,
                    SensorManager.AXIS_Z
                )
        }

        SensorManager.remapCoordinateSystem(
            rotation,
            axes.first,
            axes.second,
            adjustedRotation
        )

        SensorManager.getOrientation(
            adjustedRotation,
            orientation
        )

        val heading =
            (Math.toDegrees(
                orientation[0].toDouble()
            ).toFloat() + 360f) % 360f

        // Smooth compass values across 0/360 degrees.
        val oldHeading = filteredHeading

        filteredHeading = if (oldHeading == null) {
            heading
        } else {
            val difference =
                ((heading - oldHeading + 540f) % 360f) - 180f

            (oldHeading + difference * 0.18f + 360f) % 360f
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
    ) {
    }

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) {
            startGPS()
        }
    }

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) {
            gpsStarted = false
            info.text = "GPS DISABLED\nTurn on phone Location."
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

        if (requestCode == GPS_PERMISSION) {
            if (hasFinePermission()) {
                startGPS()
            } else {
                info.text =
                    "PRECISE LOCATION REQUIRED\nAllow precise location."
            }
        }
    }

    override fun onResume() {
        super.onResume()

        map.onResume()
        startCompass()

        if (hasFinePermission()) {
            startGPS()
        }
    }

    override fun onPause() {
        super.onPause()

        map.onPause()

        try {
            locationManager.removeUpdates(this)
        } catch (_: Exception) {
        }

        sensorManager.unregisterListener(this)
        gpsStarted = false
    }

    override fun onDestroy() {
        super.onDestroy()
        map.onDetach()
    }
}
