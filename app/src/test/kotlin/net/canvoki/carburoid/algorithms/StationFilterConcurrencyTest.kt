package net.canvoki.carburoid.algorithms

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.canvoki.carburoid.distances.CurrentDistancePolicy
import net.canvoki.carburoid.distances.DistanceMethod
import net.canvoki.carburoid.model.GasStation
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/**
 * The view model cancels the running request and starts a new one
 * on every change: location, product, filters, new data.
 */
class StationFilterConcurrencyTest {
    private var originalMethod: DistanceMethod? = null

    @Before
    fun saveOriginalMethod() {
        originalMethod = CurrentDistancePolicy.getMethod()
    }

    @After
    fun restoreOriginalMethod() {
        CurrentDistancePolicy.setMethod(originalMethod)
    }

    /**
     * Refining road distances takes a while and, like the real one
     * (a blocking rate limiter, a swallowed cancellation),
     * does not stop as soon as it is cancelled.
     */
    class SlowRefineMethod : DistanceMethod {
        val refining = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        @Volatile private var isRefining = false

        @Volatile var distancesRecomputedWhileRefining = false

        override fun computeDistance(station: GasStation): Float? {
            if (isRefining) distancesRecomputedWhileRefining = true
            return station.longitude?.toFloat()
        }

        override fun isBeyondSea(station: GasStation): Boolean = false

        override suspend fun refineRoadDistances(stations: List<GasStation>) {
            isRefining = true
            refining.complete(Unit)
            withContext(NonCancellable) { release.await() }
            isRefining = false
        }
    }

    // Recomputing distances while a previous request is still sorting them
    // made the sort crash: https://github.com/vokimon/carburoid/issues/26
    @Test
    fun `a new request waits for the cancelled one to finish`() {
        runBlocking {
            val method = SlowRefineMethod()
            CurrentDistancePolicy.setMethod(method)
            val stations = (0 until 10).map { dummyStation(it, distance = it.toDouble(), price = 1.0) }
            val filter = StationFilter()

            val cancelled = launch(Dispatchers.Default) { filter.onNewStations(stations) }
            method.refining.await()
            cancelled.cancel()
            val replacement = launch(Dispatchers.Default) { filter.onDistancesChange() }
            // Let the replacement go as far as it is allowed to
            delay(200)
            method.release.complete(Unit)
            joinAll(cancelled, replacement)

            assertFalse(method.distancesRecomputedWhileRefining)
        }
    }
}
