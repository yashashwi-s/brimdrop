package com.brimdrop.android.ui.screens

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.transfer.FileTransferManager
import com.brimdrop.android.transfer.RecentMediaScanner
import com.brimdrop.android.ui.MainActionState
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.ui.theme.BrimdropMotion
import com.brimdrop.android.ui.theme.tabular
import com.brimdrop.android.ui.theme.brimdropCardBorder

@Composable
fun TransfersScreen(
    coreState: CoreUiState,
    actionState: MainActionState,
    onSendSingleFile: (Uri) -> Unit,
    onSendPhotoBatch: (List<Uri>) -> Unit,
    onSyncRecentPhotos: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val semantics = LocalBrimdropColors.current

    val singleFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onSendSingleFile(uri)
    }

    val photoBatchPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(FileTransferManager.MAX_PHOTO_BATCH_SIZE),
    ) { uris ->
        if (uris.isNotEmpty()) onSendPhotoBatch(uris)
    }

    val safMultiPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) onSendPhotoBatch(uris)
    }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) onSyncRecentPhotos()
    }

    val activeRoute = coreState.routes.firstOrNull { it.routeId == coreState.connectionStatus.activeRouteId }
    val filesAllowed = activeRoute?.permissions?.files ?: true

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "SHA-256 Verified Transfers",
            style = MaterialTheme.typography.headlineSmall,
        )

        AnimatedVisibility(
            visible = !filesAllowed,
            enter = fadeIn(BrimdropMotion.spatialSpring()) + expandVertically(BrimdropMotion.sizeSpring),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = semantics.crimsonContainer),
                border = BorderStroke(1.dp, semantics.crimson),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Files scope is disabled on the active route (${activeRoute?.kind?.name}). Enable 'Files & Photos' in Routes before transferring.",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onCrimsonContainer,
                )
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = BrimdropMotion.sizeSpring),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = brimdropCardBorder(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Send to Paired Mac",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Streams chunked E2E encrypted QUIC payloads with per-chunk and full-file SHA-256 verification and automatic staging cleanup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Button(
                    onClick = { singleFilePicker.launch(arrayOf("*/*")) },
                    enabled = !actionState.isTransferBusy && coreState.selectedDeviceId != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Pick Single File (SAF)")
                }

                Button(
                    onClick = {
                        photoBatchPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                        )
                    },
                    enabled = !actionState.isTransferBusy && coreState.selectedDeviceId != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Pick Photo Batch (Up to 200 Photos)")
                }

                OutlinedButton(
                    onClick = { safMultiPicker.launch(arrayOf("image/*", "*/*")) },
                    enabled = !actionState.isTransferBusy && coreState.selectedDeviceId != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Pick Multiple Files (SAF Fallback)")
                }

                AnimatedVisibility(visible = actionState.isTransferBusy) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        actionState.transferStatusMessage?.let { msg ->
                            Text(text = msg, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        // Instant Recent Photos Strip Publisher Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = brimdropCardBorder(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Mac Instant Recent Photos Strip",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Publishes up to 12 compact 160px thumbnails (<=32 KB each) so you can 1-click pull full-resolution originals from your Mac menu bar. Indexed: ${coreState.recentMediaCount}.",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        if (RecentMediaScanner.hasMediaReadPermission(context)) {
                            onSyncRecentPhotos()
                        } else {
                            val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                Manifest.permission.READ_MEDIA_IMAGES
                            } else {
                                Manifest.permission.READ_EXTERNAL_STORAGE
                            }
                            mediaPermLauncher.launch(perm)
                        }
                    },
                    enabled = coreState.selectedDeviceId != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Sync Recent Photos Strip")
                }
            }
        }

        Text(
            text = "Transfer Receipts (${coreState.transferHistory.size})",
            style = MaterialTheme.typography.titleMedium.tabular(),
        )

        if (coreState.transferHistory.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = brimdropCardBorder(),
            ) {
                Text(
                    text = "No transfers yet. Pick a single file or up to 200 photos to send over encrypted QUIC.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            coreState.transferHistory.forEach { item ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = brimdropCardBorder(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (item.verified) "SHA-256 VERIFIED" else "PENDING",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (item.verified) semantics.emerald else semantics.crimson,
                            )
                        }
                        Text(
                            text = "Files: ${item.deliveredFiles}/${item.totalFiles} • Corrupt: ${item.corruptFiles} • Size: ${formatBytes(item.totalBytes)}",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "Route: ${item.routeId}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        item.sha256Preview?.let { sha ->
                            Text(
                                text = "Digest: $sha",
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                fontFamily = FontFamily.Monospace,
                                color = semantics.cyan,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.2f GiB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.2f MiB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KiB".format(bytes / 1024.0)
    else -> "$bytes B"
}
