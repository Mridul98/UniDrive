package app.unidrive.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A drawn icon (res/drawable/ic_*.xml) that follows the surrounding text colour unless told otherwise. */
@Composable
fun Ic(@DrawableRes id: Int, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current, size: Dp = 24.dp, description: String? = null) =
    Icon(painterResource(id), contentDescription = description, modifier = modifier.size(size), tint = tint)
