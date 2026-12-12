package moe.baas.aio

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** No transition for a cache hit or a periodic update. Only the first read replaces a placeholder. */
@Composable
internal fun ResourceReveal(ready: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    if (remember { ready } && ready) {
        Box(modifier) { content() }
        return
    }
    Crossfade(ready, modifier, animationSpec = tween(160), label = "resourceRead") { loaded ->
        if (loaded) content()
        else Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(3) { Spacer(Modifier.weight(1f).height(22.dp).background(Ui.Pale, CircleShape)) }
        }
    }
}
