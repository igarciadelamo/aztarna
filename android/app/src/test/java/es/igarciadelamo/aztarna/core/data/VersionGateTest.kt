package es.igarciadelamo.aztarna.core.data

import es.igarciadelamo.aztarna.core.datastore.AppVersionCache
import es.igarciadelamo.aztarna.core.datastore.CachedAppVersion
import es.igarciadelamo.aztarna.core.network.ApiError
import es.igarciadelamo.aztarna.core.network.ApiResult
import es.igarciadelamo.aztarna.core.network.SkyForecastApi
import es.igarciadelamo.aztarna.core.network.dto.AppVersionDto
import es.igarciadelamo.aztarna.core.network.dto.ForecastResponseDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionGateTest {

    private val cache = FakeAppVersionCache()
    private val api = FakeSkyForecastApi()
    private val gate = VersionGate(api, cache, installedVersionCode = INSTALLED)

    @Test
    fun `a successful check caches the answer and obeys it`() = runBlocking {
        api.answer = ApiResult.Success(
            AppVersionDto(minVersionCode = 4, latestVersionCode = 7, action = "SUGGEST_UPDATE"),
        )

        assertEquals(UpdateAction.SUGGEST_UPDATE, gate.check())

        assertEquals(CachedAppVersion(4, 7, "SUGGEST_UPDATE", INSTALLED), cache.value)
        val state = gate.state.first()
        assertEquals(UpdateAction.SUGGEST_UPDATE, state.action)
        assertEquals(4, state.minVersionCode)
        assertEquals(7, state.latestVersionCode)
        // About reads the latest code; the suggestion is visible until dismissed.
        assertTrue(state.showSuggestion)
    }

    @Test
    fun `the check sends the installed version code`() = runBlocking {
        gate.check()

        assertEquals(INSTALLED, api.lastVersionCode)
    }

    @Test
    fun `an action this version does not know is ignored`() = runBlocking {
        api.answer = ApiResult.Success(
            AppVersionDto(minVersionCode = 1, latestVersionCode = 2, action = "REINSTALL_NOW"),
        )

        assertEquals(UpdateAction.NONE, gate.check())
        // The codes still reach About: the server answered, only the action is unknown.
        assertEquals(2, gate.state.first().latestVersionCode)
    }

    @Test
    fun `a failed check repeats the cached decision`() = runBlocking {
        cache.value = CachedAppVersion(
            minVersionCode = 4,
            latestVersionCode = 7,
            action = "FORCE_UPDATE",
            versionCode = INSTALLED,
        )
        api.answer = ApiResult.Failure(ApiError.Offline(RuntimeException("no network")))

        assertEquals(UpdateAction.FORCE_UPDATE, gate.check())
        assertTrue(gate.state.first().isBlocked)
    }

    @Test
    fun `a failed check without a cache does nothing`() = runBlocking {
        api.answer = ApiResult.Failure(ApiError.Offline(RuntimeException("no network")))

        assertEquals(UpdateAction.NONE, gate.check())

        val state = gate.state.first()
        assertFalse(state.isBlocked)
        assertFalse(state.showSuggestion)
        assertNull(state.latestVersionCode)
        assertNull(cache.value)
    }

    @Test
    fun `a cached answer for an older install does not block the updated app`() = runBlocking {
        // The user was forced to update while offline: the app now runs code 3, but the stored answer
        // was computed for code 2.
        cache.value = CachedAppVersion(
            minVersionCode = 2,
            latestVersionCode = 4,
            action = "FORCE_UPDATE",
            versionCode = 2,
        )
        api.answer = ApiResult.Failure(ApiError.Offline(RuntimeException("still offline")))
        val updated = VersionGate(api, cache, installedVersionCode = 3)

        assertEquals(UpdateAction.SUGGEST_UPDATE, updated.check())
        assertFalse(updated.state.first().isBlocked)
    }

    @Test
    fun `an app already past the cached codes is not blocked`() = runBlocking {
        cache.value = CachedAppVersion(
            minVersionCode = 2,
            latestVersionCode = 4,
            action = "FORCE_UPDATE",
            versionCode = 2,
        )
        api.answer = ApiResult.Failure(ApiError.Offline(RuntimeException("still offline")))
        val updated = VersionGate(api, cache, installedVersionCode = 4)

        assertEquals(UpdateAction.NONE, updated.check())
    }

    @Test
    fun `a dismissed suggestion stays hidden for the same latest code`() = runBlocking {
        cache.value = CachedAppVersion(1, 7, "SUGGEST_UPDATE", INSTALLED)

        gate.dismissSuggestion()

        assertFalse(gate.state.first().showSuggestion)
    }

    @Test
    fun `a newer latest code brings the suggestion back`() = runBlocking {
        cache.value = CachedAppVersion(1, 7, "SUGGEST_UPDATE", INSTALLED)
        gate.dismissSuggestion()

        cache.value = CachedAppVersion(1, 8, "SUGGEST_UPDATE", INSTALLED)

        assertTrue(gate.state.first().showSuggestion)
    }

    @Test
    fun `a forced update cannot be dismissed`() = runBlocking {
        cache.value = CachedAppVersion(9, 9, "FORCE_UPDATE", INSTALLED)

        gate.dismissSuggestion()

        val state = gate.state.first()
        assertTrue(state.isBlocked)
        assertFalse(state.showSuggestion)
    }

    private class FakeAppVersionCache : AppVersionCache {
        private val flow = MutableStateFlow<CachedAppVersion?>(null)

        var value: CachedAppVersion?
            get() = flow.value
            set(next) {
                flow.value = next
            }

        override val cached: Flow<CachedAppVersion?> = flow

        override suspend fun read(): CachedAppVersion? = flow.value

        override suspend fun save(cached: CachedAppVersion) {
            flow.value = cached
        }
    }

    private class FakeSkyForecastApi : SkyForecastApi {
        var answer: ApiResult<AppVersionDto> =
            ApiResult.Failure(ApiError.Offline(RuntimeException("no network")))
        var lastVersionCode: Int? = null

        override suspend fun forecast(
            latitude: Double,
            longitude: Double,
        ): ApiResult<ForecastResponseDto> = error("the gate does not fetch the forecast")

        override suspend fun appVersion(versionCode: Int): ApiResult<AppVersionDto> {
            lastVersionCode = versionCode
            return answer
        }
    }

    private companion object {
        const val INSTALLED = 1
    }
}
