package com.medyastudyosu.app

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class MedyaApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }
}
