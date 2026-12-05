package com.brimdrop.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.brimdrop.android.bridge.CoreRepository
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.util.PairingUriParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import uniffi.brimdrop_ffi.FfiRouteKind
import uniffi.brimdrop_ffi.FfiRoutePermissions
import uniffi.brimdrop_ffi.FfiRouteStatus
import uniffi.brimdrop_ffi.RouteRecord

data class RoutePolicyUiState(
    val deviceId: String? = null,
    val routes: List<RouteRecord> = emptyList(),
    val activeRoute: RouteRecord? = null,
    val skippedLanRoutes: List<RouteRecord> = emptyList(),
    val hasSkippedLanRetryLast: Boolean = false,
    val tailscaleValidationError: String? = null,
    val lastActionError: String? = null,
)

/**
 * ViewModel managing saved-order multi-route priority, exact-permutation reordering,
 * unreachable-LAN skip-then-retry-last state, per-route permissions, and optional Tailscale HTTPS routes.
 */
class RoutePolicyViewModel(
    private val repository: CoreRepository,
    externalScope: CoroutineScope? = null,
) : ViewModel() {

    private val scope: CoroutineScope = externalScope ?: viewModelScope
    @Volatile
    private var tailscaleError: String? = null
    @Volatile
    private var actionError: String? = null

    private val _uiState = MutableStateFlow(deriveUiState(repository.uiState.value))
    val uiState: StateFlow<RoutePolicyUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            repository.uiState.collect { core ->
                _uiState.value = deriveUiState(core)
            }
        }
    }

    private fun refreshDerivedState() {
        _uiState.value = deriveUiState(repository.uiState.value)
    }

    private fun deriveUiState(core: CoreUiState): RoutePolicyUiState {
        val routes = core.routes
        val active = routes.firstOrNull { it.status == FfiRouteStatus.ACTIVE }
            ?: routes.firstOrNull { it.routeId == core.connectionStatus.activeRouteId }
        val skippedLan = routes.filter {
            it.kind == FfiRouteKind.LAN_DIRECT && it.status == FfiRouteStatus.SKIPPED
        }
        return RoutePolicyUiState(
            deviceId = core.selectedDeviceId,
            routes = routes,
            activeRoute = active,
            skippedLanRoutes = skippedLan,
            hasSkippedLanRetryLast = skippedLan.isNotEmpty(),
            tailscaleValidationError = tailscaleError,
            lastActionError = actionError ?: core.lastError,
        )
    }

    fun moveRouteUp(routeId: String) {
        val current = uiState.value
        val deviceId = current.deviceId ?: return
        val ids = current.routes.map { it.routeId }.toMutableList()
        val idx = ids.indexOf(routeId)
        if (idx <= 0) return
        val tmp = ids[idx - 1]
        ids[idx - 1] = ids[idx]
        ids[idx] = tmp
        reorderRoutesExact(deviceId, ids)
    }

    fun moveRouteDown(routeId: String) {
        val current = uiState.value
        val deviceId = current.deviceId ?: return
        val ids = current.routes.map { it.routeId }.toMutableList()
        val idx = ids.indexOf(routeId)
        if (idx < 0 || idx >= ids.lastIndex) return
        val tmp = ids[idx + 1]
        ids[idx + 1] = ids[idx]
        ids[idx] = tmp
        reorderRoutesExact(deviceId, ids)
    }

    fun reorderRoutesExact(deviceId: String, orderedRouteIds: List<String>) {
        val currentIds = uiState.value.routes.map { it.routeId }
        if (orderedRouteIds.size != currentIds.size || orderedRouteIds.toSet() != currentIds.toSet()) {
            actionError = "Route reorder rejected: must be an exact permutation of saved route IDs."
            refreshDerivedState()
            return
        }
        scope.launch {
            actionError = null
            repository.reorderRoutes(deviceId, orderedRouteIds)
                .onFailure { actionError = it.message }
            refreshDerivedState()
        }
    }

    fun setPermissions(
        routeId: String,
        notifications: Boolean,
        clipboard: Boolean,
        files: Boolean,
    ) {
        val deviceId = uiState.value.deviceId ?: return
        scope.launch {
            actionError = null
            repository.setRoutePermissions(
                deviceId = deviceId,
                routeId = routeId,
                perms = FfiRoutePermissions(
                    notifications = notifications,
                    clipboard = clipboard,
                    files = files,
                ),
            ).onFailure { actionError = it.message }
            refreshDerivedState()
        }
    }

    fun recordProbe(routeId: String, reachable: Boolean, rttMs: Double? = null) {
        val deviceId = uiState.value.deviceId ?: return
        scope.launch {
            actionError = null
            repository.recordRouteProbe(deviceId, routeId, reachable, rttMs)
                .onFailure { actionError = it.message }
            refreshDerivedState()
        }
    }

    fun addTailscaleRoute(rawUrl: String, onSuccess: () -> Unit = {}) {
        val deviceId = uiState.value.deviceId ?: run {
            tailscaleError = "Pair a Mac before adding a Tailscale HTTPS route."
            refreshDerivedState()
            return
        }
        val validated = PairingUriParser.validateTailscaleHttpsUrl(rawUrl)
        if (validated.isFailure) {
            tailscaleError = validated.exceptionOrNull()?.message ?: "Invalid Tailscale HTTPS URL."
            refreshDerivedState()
            return
        }
        tailscaleError = null
        refreshDerivedState()
        scope.launch {
            repository.addTailscaleRoute(deviceId, validated.getOrThrow())
                .onSuccess { onSuccess() }
                .onFailure { tailscaleError = it.message }
            refreshDerivedState()
        }
    }

    fun clearTailscaleError() {
        tailscaleError = null
        refreshDerivedState()
    }

    fun clearActionError() {
        actionError = null
        repository.clearError()
        refreshDerivedState()
    }
}
