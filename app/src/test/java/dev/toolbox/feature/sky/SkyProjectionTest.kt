package dev.toolbox.feature.sky

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import dev.toolbox.feature.gps.GlobePlace
import dev.toolbox.feature.gps.GlobeView
import kotlin.math.hypot
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class SkyProjectionTest {
    @Test
    fun `moving camera and refreshed snapshots match the direct calculation bit for bit`() {
        val random = Random(17152)
        val projection = SkyProjection()
        val sample = sampleSatellites()
        var satellites = sample
        var origin: GlobePlace? = null
        val vector = FloatArray(3)
        repeat(2050) { n ->
            if (n % 33 == 1) {
                satellites = List(random.nextInt(91)) { sample[it % sample.size].copy(
                    azimuthDegrees = random.nextFloat() * 360f, elevationDegrees = random.nextFloat() * 96f - 3f,
                ) }
            }
            if (n % 21 == 0) origin = if (n % 4 == 0) null else GlobePlace(random.nextDouble(-90.0, 90.0), random.nextDouble(-180.0, 180.0))
            val place = origin
            val progress = when (n % 7) { 0 -> 0f; 1 -> 1f; else -> random.nextFloat() }
            val view = GlobeView(random.nextDouble(-90.0, 90.0), random.nextDouble(-180.0, 180.0))
            val o = Offset(random.nextFloat() * 800, random.nextFloat() * 400)
            val r = random.nextFloat() * 512f
            projection.project(satellites, place, view, o, r, progress)
            for ((i, sat) in satellites.withIndex()) {
                val (x, y) = SkyMath.polar(sat.azimuthDegrees, sat.elevationDegrees)
                val sky = Offset(o.x + x * r, o.y + y * r)
                var expected = sky
                var visible = 1f
                if (progress != 0f && place != null) {
                    SkyMath.onShell(place.latitude, place.longitude, sat.azimuthDegrees, sat.elevationDegrees, 1.6f, vector)
                    val (vx, vy, vz) = vector
                    val gx = view.x(vx, vy)
                    val gy = view.y(vx, vy, vz)
                    val hidden = if (view.depth(vx, vy, vz) < 0f) ((1.04f - hypot(gx, gy)) / 0.06f).coerceIn(0f, 1f) else 0f
                    expected = lerp(sky, Offset(o.x + gx * r, o.y + gy * r), progress)
                    visible = 1f - hidden * progress
                }
                assertEquals(expected, projection.at(i))
                assertEquals(visible.toRawBits(), projection.seen(i).toRawBits())
            }
        }
    }
}
