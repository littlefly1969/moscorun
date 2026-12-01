package it.moscorun.app.scale

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScaleQueueTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    @Before fun reset() { context.deleteDatabase("moscorun-scale.db") }
    @After fun cleanup() { context.deleteDatabase("moscorun-scale.db") }

    @Test fun durableEventAndIdempotentPayloadAfterReopen() {
        val scope = scaleScope("https://server.example", "token-a")
        val first = ScaleQueue(context).use { it.add(scope, ScaleReading(74.5, 481), Instant.parse("2026-11-30T12:00:00Z")) }
        ScaleQueue(context).use { q ->
            val replay = q.list(scope, pending = true).single()
            assertEquals(first, replay)
            assertEquals(first.json(), replay.json())
            q.mark(scope, first.id, "synced")
            assertTrue(q.list(scope, pending = true).isEmpty())
            assertEquals("synced", q.list(scope).single().state)
        }
    }

    @Test fun duplicateAdvertisementRetainsOriginalPayloadAcrossReopen() {
        val scope = scaleScope("https://server.example", "token-a")
        val now = Instant.parse("2026-11-30T12:00:00Z")
        val id = "xiaomi-ble:stable"
        val first = ScaleQueue(context).use { it.add(scope, ScaleReading(74.5, 481), now, id) }
        ScaleQueue(context).use { q ->
            q.mark(scope, id, "synced")
            val replay = q.add(scope, ScaleReading(74.5, 481), now.plusSeconds(5), id)
            assertEquals(first.json(), replay.json())
            assertEquals("synced", replay.state)
            assertEquals(1, q.list(scope).size)
        }
    }

    @Test fun separateAccountsAndDistinctPesateWithSameWeight() {
        val a = scaleScope("https://server.example", "token-a")
        val b = scaleScope("https://server.example", "token-b")
        ScaleQueue(context).use { q ->
            val now = Instant.parse("2026-11-30T12:00:00Z")
            val x = q.add(a, ScaleReading(75.0, null), now)
            val y = q.add(a, ScaleReading(75.0, null), now.plusSeconds(60))
            assertNotEquals(x.id, y.id)
            assertTrue(q.list(b).isEmpty())
            assertTrue(JSONObject(x.json()).isNull("impedanceOhm"))
            assertEquals(2, q.list(a).size)
        }
    }
}
