package com.opdapk

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The numbers Android gives the app's drawings; [opd.phone.drawings] has the drawing behind each. */
@Suppress("ClassName", "ConstPropertyName")
object R {
    object drawable {
        const val ic_open_design_mark = 0
    }
}

internal fun drawings() {
    opd.phone.drawings += ImageVector.Builder("Open Design", 44.dp, 44.dp, 173f, 173f)
        .addGroup(translationX = -41.5f, translationY = -41.5f)
        .apply {
            addPath(addPathNodes("M128 41.5103C175.765 41.5103 214.486 80.2314 214.486 127.997C214.486 175.762 175.765 214.483 128 214.483H53.0203C46.6517 214.483 41.5136 209.347 41.5134 202.978V127.997C41.5135 80.2315 80.2347 41.5103 128 41.5103ZM128 58.8071C89.7879 58.8074 58.8114 89.7847 58.8113 127.997C58.8113 166.209 89.7878 197.186 128 197.186C166.212 197.186 197.189 166.209 197.189 127.997C197.189 89.7845 166.212 58.8071 128 58.8071Z"), PathFillType.EvenOdd, fill = SolidColor(Color.White))
            addPath(addPathNodes("M122.611 168.596L96.243 99.2061C95.3896 96.9605 97.5829 94.7589 99.8136 95.6219L169.236 122.48C172.093 123.585 171.306 127.85 168.245 127.85H127.952V167.604C127.952 170.687 123.705 171.475 122.611 168.596Z"), fill = SolidColor(Color.White))
        }
        .clearGroup()
        .build()
}
