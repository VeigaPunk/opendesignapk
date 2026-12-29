package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import opd.jvm.format

/** The words behind the numbers in an app's `R.string`. */
@Composable
fun stringResource(id: Int): String = opd.phone.strings[id]

@Composable
fun stringResource(id: Int, vararg values: Any): String = opd.phone.strings[id].format(*values)

@Composable
fun painterResource(id: Int): Painter = rememberVectorPainter(opd.phone.drawings[id])
