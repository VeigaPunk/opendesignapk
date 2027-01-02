package com.opdcode.own

import android.content.Context
import com.opdcode.AppGraph
import com.opdcode.data.Project
import com.opdcode.engine.agent.Asker
import com.opdcode.engine.agent.ExtraTools

/** On Android the app can build and install new versions of itself. iOS lets no app do that. */
@Suppress("UNUSED_PARAMETER")
class OwnCode(context: Context, graph: AppGraph) {
    fun tools(project: Project, asker: Asker): ExtraTools? = null
}
