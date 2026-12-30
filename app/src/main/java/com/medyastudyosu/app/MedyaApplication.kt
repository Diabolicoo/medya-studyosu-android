package com.medyastudyosu.app

import android.app.Application
import com.medyastudyosu.app.engine.StorageHelper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MedyaApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        val dir = cacheDir
        appScope.launch {
            StorageHelper.cleanupStaleCache(dir)
        }
    }
}
