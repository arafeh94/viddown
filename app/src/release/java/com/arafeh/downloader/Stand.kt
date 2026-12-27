package com.arafeh.downloader

import android.content.Context
import com.arafeh.myapps.sdk.Cloud
import com.arafeh.myapps.sdk.CloudListener

/** Only test builds have a stand-in for My Apps. */
object Stand { @Suppress("UNUSED_PARAMETER") fun cloud(context: Context, listener: CloudListener): Cloud? = null }
