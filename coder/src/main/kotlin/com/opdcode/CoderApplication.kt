package com.opdcode

import android.app.Activity
import android.app.Application
import android.os.Bundle

class CoderApplication : Application() {
    /** Replaced only by tests, which bring their own provider and preview. */
    lateinit var graph: AppGraph

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0

            override fun onActivityStarted(activity: Activity) {
                graph.runs.appVisible = ++started > 0
            }

            override fun onActivityStopped(activity: Activity) {
                graph.runs.appVisible = --started > 0
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
