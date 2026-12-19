package com.droidbridge.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material3.LocalContentColor

/**
 * The one top bar for ui-common (legacy) screens, matching the root
 * frontend's MuseTopBar: transparent ground (the theme gradient shows
 * through), titleLarge semibold, no Material elevation/surface tint.
 * Colors come from MaterialTheme, which MuseThemeProvider maps from the
 * active Muse palette — so legacy screens follow all five themes instead
 * of looking like upstream DroidBridge. Same parameter shape as the old
 * Material3 TopAppBar call sites (title/navigationIcon/actions) so screens
 * keep their actions; each pushed route still owns exactly one bar.
 */
@Composable
fun RouteTopBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground) {
            navigationIcon()
            Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                CompositionLocalProvider(
                    androidx.compose.material3.LocalTextStyle provides
                        MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onBackground,
                        ),
                ) { title() }
            }
            actions()
            Spacer(Modifier.size(4.dp))
        }
    }
}

/** Convenience for plain-text titles. */
@Composable
fun RouteTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) = RouteTopBar(
    title = { Text(title, maxLines = 1) },
    modifier = modifier,
    navigationIcon = navigationIcon,
    actions = actions,
)
