package com.wayspan.android

import android.app.Application
import android.os.Build
import com.wayspan.android.bridge.CoreRepository
import com.wayspan.android.bridge.NativeWayspanEngineClient
import com.wayspan.android.service.WayspanForegroundService
import com.wayspan.android.transfer.FileTransferManager
import java.io.File

class WayspanApplication : Application() {

    lateinit var repository: CoreRepository
        private set

    lateinit var transferManager: FileTransferManager
        private set

    override fun onCreate() {
        super.onCreate()
        WayspanForegroundService.ensureChannels(this)

        val coreDataDir = File(filesDir, "wayspan_core").apply { mkdirs() }.absolutePath
        val deviceName = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim()
            .ifBlank { "Android Companion" }

        repository = CoreRepository(
            nativeFactory = {
                NativeWayspanEngineClient(
                    dataDir = coreDataDir,
                    deviceName = deviceName,
                )
            },
        )
        transferManager = FileTransferManager(this, repository)
    }
}
