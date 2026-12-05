package com.brimdrop.android

import com.brimdrop.android.bridge.CoreRepository
import com.brimdrop.android.bridge.DemoBrimdropEngineClient
import com.brimdrop.android.ui.RoutePolicyViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.brimdrop_ffi.FfiException
import uniffi.brimdrop_ffi.FfiRouteKind
import uniffi.brimdrop_ffi.FfiRouteStatus

@OptIn(ExperimentalCoroutinesApi::class)
class RoutePolicyViewModelTest {

    @Test
    fun exactPermutationReorderUpdatesRouteOrderAndRejectsNonPermutations() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )
        val vm = RoutePolicyViewModel(repo, backgroundScope)
        assertTrue(repo.initialize().isSuccess)
        advanceUntilIdle()

        val initialIds = vm.uiState.value.routes.map { it.routeId }
        assertEquals(4, initialIds.size)

        // Move index 1 up to index 0 via exact permutation
        vm.moveRouteUp(initialIds[1])
        advanceUntilIdle()
        val afterUp = vm.uiState.value.routes.map { it.routeId }
        assertEquals(listOf(initialIds[1], initialIds[0], initialIds[2], initialIds[3]), afterUp)

        // Move back down
        vm.moveRouteDown(initialIds[1])
        advanceUntilIdle()
        assertEquals(initialIds, vm.uiState.value.routes.map { it.routeId })

        // Reject invalid non-permutation (missing route ID)
        val devId = vm.uiState.value.deviceId!!
        vm.reorderRoutesExact(devId, initialIds.dropLast(1))
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.lastActionError)
        assertEquals(initialIds, vm.uiState.value.routes.map { it.routeId })
    }

    @Test
    fun unreachableLanTransitionsToSkippedRetryLastAndPromotesNextRoute() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )
        val vm = RoutePolicyViewModel(repo, backgroundScope)
        assertTrue(repo.initialize().isSuccess)
        advanceUntilIdle()

        val lanRoute = vm.uiState.value.routes.first { it.kind == FfiRouteKind.LAN_DIRECT }
        assertEquals(FfiRouteStatus.ACTIVE, lanRoute.status)
        assertFalse(vm.uiState.value.hasSkippedLanRetryLast)

        // Probe LAN as unreachable (e.g. phone switched from Wi-Fi to 5G)
        vm.recordProbe(lanRoute.routeId, reachable = false)
        advanceUntilIdle()

        val stateAfterFail = vm.uiState.value
        assertTrue(stateAfterFail.hasSkippedLanRetryLast)
        val updatedLan = stateAfterFail.routes.first { it.routeId == lanRoute.routeId }
        assertEquals(FfiRouteStatus.SKIPPED, updatedLan.status)
        // Next healthy route (Tailscale HTTPS) becomes active immediately
        assertEquals(FfiRouteKind.TAILSCALE_HTTPS, stateAfterFail.activeRoute?.kind)

        // If every non-skipped route also fails, skipped LAN is retried last!
        for (other in stateAfterFail.routes.filter { it.routeId != lanRoute.routeId }) {
            vm.recordProbe(other.routeId, reachable = false)
        }
        advanceUntilIdle()
        assertEquals(lanRoute.routeId, vm.uiState.value.activeRoute?.routeId)

        // Network switch resets skipped LAN backoff cleanly
        repo.notifyNetworkChanged()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.hasSkippedLanRetryLast)
    }

    @Test
    fun perRoutePermissionsEnforceCapabilitiesAndValidateTailscaleUrls() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )
        val vm = RoutePolicyViewModel(repo, backgroundScope)
        assertTrue(repo.initialize().isSuccess)
        advanceUntilIdle()

        val devId = vm.uiState.value.deviceId!!
        val activeRoute = vm.uiState.value.activeRoute!!

        // Disable clipboard & files on the active route
        vm.setPermissions(
            routeId = activeRoute.routeId,
            notifications = true,
            clipboard = false,
            files = false,
        )
        advanceUntilIdle()

        val updated = vm.uiState.value.routes.first { it.routeId == activeRoute.routeId }
        assertTrue(updated.permissions.notifications)
        assertFalse(updated.permissions.clipboard)
        assertFalse(updated.permissions.files)

        // Sending clipboard over route with clipboard=false must fail with PermissionDenied
        val clipResult = repo.sendClipboard(devId, "blocked text")
        assertTrue(clipResult.isFailure)
        assertTrue(clipResult.exceptionOrNull() is FfiException.PermissionDenied)

        // Reject HTTP Tailscale URL, accept HTTPS Tailscale URL
        vm.addTailscaleRoute("http://insecure.tailnet.ts.net")
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.tailscaleValidationError)

        var addedCallbackCalled = false
        vm.addTailscaleRoute("https://studio.tailnet.ts.net") { addedCallbackCalled = true }
        advanceUntilIdle()
        assertTrue(addedCallbackCalled)
        assertTrue(vm.uiState.value.routes.any { it.endpoint == "https://studio.tailnet.ts.net" })
    }
}
