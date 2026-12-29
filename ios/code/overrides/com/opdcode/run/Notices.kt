package com.opdcode.run

import android.content.Context
import opd.phone.NoticeBoard

/** Says when a project needs the person again. iOS has no lasting notice for work in progress. */
class Notices(@Suppress("UNUSED_PARAMETER") context: Context) {
    fun question(projectId: String, name: String) = NoticeBoard.show(projectId, name, "Has a question for you")
    fun finished(projectId: String, name: String, pause: Pause?) = NoticeBoard.show(projectId, name, pause?.title ?: "Ready to look at")
    fun clear(projectId: String) = NoticeBoard.clear(projectId)
}
