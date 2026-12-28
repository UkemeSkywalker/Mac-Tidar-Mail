package com.mactidar.mail

import android.app.Application
import com.mactidar.mail.ui.AppGraph

class MailApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this, CognitoAuth(this), offerSample = BuildConfig.SAMPLE)
    }
}
