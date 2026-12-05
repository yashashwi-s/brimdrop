package com.brimdrop.android

import android.app.Application
import android.os.Build
import com.brimdrop.android.bridge.AndroidJniBridge
import com.brimdrop.android.bridge.CoreRepository
import com.brimdrop.android.bridge.NativeBrimdropEngineClient
import com.brimdrop.android.service.BrimdropForegroundService
import com.brimdrop.android.transfer.FileTransferManager
import com.brimdrop.android.transfer.RecentMediaScanner
import java.io.File

class BrimdropApplication : Application() {

    lateinit var repository: CoreRepository
        private set

    lateinit var transferManager: FileTransferManager
        private set

    lateinit var recentMediaScanner: RecentMediaScanner
        private set

    override fun onCreate() {
        super.onCreate()
        AndroidJniBridge.init(this)
        BrimdropForegroundService.ensureChannels(this)

        val coreDataDir = File(filesDir, "brimdrop_core").apply { mkdirs() }.absolutePath
        val deviceName = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim()
            .ifBlank { "Android Companion" }

        repository = CoreRepository(
            nativeFactory = {
                NativeBrimdropEngineClient(
                    dataDir = coreDataDir,
                    deviceName = deviceName,
                )
            },
            appContext = this,
        )
        transferManager = FileTransferManager(this, repository)
        recentMediaScanner = RecentMediaScanner(this, repository, transferManager)
        repository.attachRecentMediaScanner(recentMediaScanner)
    }
}
