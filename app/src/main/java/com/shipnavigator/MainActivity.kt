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

class MainActivity : Activity(), LocationListener, SensorEventListener {

    private lateinit var map: MapView
    private lateinit var info: TextView
    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager
    private var shipMarker: Marker? = null
    private var compassText = "Unavailable"
    private var lastLocation: Location? = null
    private var followShip = true
    private var compassEnabled = true

    companion object {
        private const val GPS_PERMISSION = 100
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
            text = "GPS: Waiting for location..."
            textSize = 14f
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

        val myLocation = Button(this).apply {
            text = "MY LOCATION"
            setOnClickListener { startGPS() }
        }

        val followButton = Button(this).apply {
            text = "FOLLOW: ON"
            setOnClickListener {
                followShip = !followShip
                text = if (followShip) "FOLLOW: ON" else "FOLLOW: OFF"
            }
        }

        val compassButton = Button(this).apply {
            text = "COMPASS: ON"
            setOnClickListener {
                compassEnabled = !compassEnabled
                text = if (compassEnabled) "COMPASS: ON" else "COMPASS: OFF"
                updateDashboard(lastLocation)
            }
        }

        buttons.addView(myLocation)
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
        startCompass()
    }

    private fun requestGPSPermission() {
        if (
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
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
        if (
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED &&
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestGPSPermission()
            return
        }

        try {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1000L,
                1f,
                this
            )
        } catch (e: Exception) {
            info.text = "GPS Error: ${e.message}"
        }
    }

    override fun onLocationChanged(location: Location) {
        lastLocation = location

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

        shipMarker?.rotation =
            if (location.hasBearing()) location.bearing else 0f

        if (followShip) {
            map.controller.animateTo(point)
        }

        map.invalidate()
        updateDashboard(location)
    }

    private fun updateDashboard(location: Location?) {
        if (location == null) {
            info.text = "GPS: Waiting for location..."
            return
        }

        val speedKts =
            if (location.hasSpeed()) location.speed * 1.94384 else 0.0

        val speedKmh =
            if (location.hasSpeed()) location.speed * 3.6 else 0.0

        val accuracy =
            if (location.hasAccuracy()) location.accuracy else 0f

        val cog =
            if (location.hasBearing()) {
                String.format(Locale.US, "%.0f°", location.bearing)
            } else {
                "Unavailable"
            }

        info.text = """
            GPS: ACTIVE
            Latitude: ${location.latitude}
            Longitude: ${location.longitude}
            Accuracy: ${accuracy} m
            Speed: ${String.format(Locale.US, "%.2f", speedKts)} KTS
            Speed: ${String.format(Locale.US, "%.2f", speedKmh)} KM/H
            GPS COG: $cog
            Compass: ${if (compassEnabled) compassText else "OFF"}
        """.trimIndent()
    }

    private fun startCompass() {
        val sensor = sensorManager.getDefaultSensor(
            Sensor.TYPE_ROTATION_VECTOR
        )

        if (sensor != null) {
            sensorManager.registerListener(
                this,
                sensor,
                SensorManager.SENSOR_DELAY_UI
            )
        } else {
            compassText = "Not supported"
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!compassEnabled || event == null) return

        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            val rotation = FloatArray(9)
            val orientation = FloatArray(3)

            SensorManager.getRotationMatrixFromVector(
                rotation,
                event.values
            )

            SensorManager.getOrientation(rotation, orientation)

            val degrees =
                (Math.toDegrees(orientation[0].toDouble()).toFloat() + 360) % 360

            compassText = String.format(
                Locale.US,
                "%.0f°",
                degrees
            )

            updateDashboard(lastLocation)
        }
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {}

    override fun onStatusChanged(
        provider: String?,
        status: Int,
        extras: Bundle?
    ) {}

    override fun onProviderEnabled(provider: String) {}

    override fun onProviderDisabled(provider: String) {
        info.text = "GPS PROVIDER DISABLED"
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
            if (
                grantResults.isNotEmpty() &&
                grantResults.any {
                    it == PackageManager.PERMISSION_GRANTED
                }
            ) {
                startGPS()
            } else {
                info.text = "Location permission denied"
            }
        }
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        startCompass()
    }

    override fun onPause() {
        super.onPause()
        map.onPause()
        locationManager.removeUpdates(this)
        sensorManager.unregisterListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        map.onDetach()
    }
}
