package com.wayspan.android.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wayspan.android.bridge.CoreUiState
import com.wayspan.android.transfer.FileTransferManager
import com.wayspan.android.ui.MainActionState

@Composable
fun TransfersScreen(
    coreState: CoreUiState,
    actionState: MainActionState,
    onSendSingleFile: (Uri) -> Unit,
    onSendPhotoBatch: (List<Uri>) -> Unit,
    modifier: Modifier = Modifier,
) {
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
            fontWeight = FontWeight.Bold,
        )

        if (!filesAllowed) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Files scope is disabled on the active route (${activeRoute?.kind?.name}). Enable 'Files & Photos' in Routes before transferring.",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Send to Paired Mac",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Streams chunked E2E encrypted QUIC payloads with per-chunk and full-file SHA-256 verification and automatic staging cleanup.",
                    style = MaterialTheme.typography.bodySmall,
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

                if (actionState.isTransferBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    actionState.transferStatusMessage?.let { msg ->
                        Text(text = msg, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Text(
            text = "Transfer Receipts (${coreState.transferHistory.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )

        if (coreState.transferHistory.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "No transfers yet. Pick a single file or up to 200 photos to send over encrypted QUIC.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            coreState.transferHistory.forEach { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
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
                                color = if (item.verified) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                            )
                        }
                        Text(
                            text = "Files: ${item.deliveredFiles}/${item.totalFiles} • Corrupt: ${item.corruptFiles} • Size: ${formatBytes(item.totalBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = "Route: ${item.routeId}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        item.sha256Preview?.let { sha ->
                            Text(
                                text = "Digest: $sha",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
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
