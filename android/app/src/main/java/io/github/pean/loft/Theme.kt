package io.github.pean.loft

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

@Composable
fun LoftTheme(content: @Composable () -> Unit) {
    // Dark only, like the desktop app, in the wallpaper's colours.
    MaterialTheme(colorScheme = dynamicDarkColorScheme(LocalContext.current), content = content)
}

internal val StarYellow = Color(0xFFF9E2AF)

/** Mocha's blue, for what is unread. */
internal val UnreadBlue = Color(0xFF89B4FA)

/** Snooze: Mocha's sky, as on desktop. */
internal val SnoozeSky = Color(0xFF89DCEB)

/** Mocha's mauve, for moving and for what is marked. */
internal val Mauve = Color(0xFFCBA6F7)

/** An account's colour, Catppuccin Mocha's pastels: pink, teal, then colours that are not swipe actions. */
private val AccountPastels = listOf(0xFFF5C2E7, 0xFF94E2D5, 0xFFFAB387, 0xFF89DCEB, 0xFFB4BEFE, 0xFFF2CDCD).map { Color(it) }

/** Text on a solid pastel: the drawer's avatars and the swipe colours. */
internal val OnPastel = Color(0xFF11111B)

internal fun accountPastel(index: Int): Color = AccountPastels[Math.floorMod(index, AccountPastels.size)]
