package com.arafeh.downloader

import android.app.Application

class App : Application() {
    override fun onCreate() { super.onCreate(); Downloads.start(this); Library.start(this) }
}
