package com.droidbridge.ui.mcp

import com.droidbridge.ui.common.RouteTopBar

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.droidbridge.ui.R
import com.droidbridge.ui.common.RowIcon
import com.droidbridge.ui.product.home.AgentConnectionSummary
import com.droidbridge.ui.product.home.ConnectedAgent
import com.droidbridge.ui.product.home.HomeMcpRow
import com.droidbridge.ui.product.home.HomeProjection
import com.droidbridge.ui.settings.BackButton

/**
 * The parent level of the agent connection: Local MCP is the one way under this entry today, and
 * a later way is one more row here. Home and Settings both open this same page.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun AgentConnectionRoute(
    viewModel: McpViewModel,
    openMcp: () -> Unit,
    back: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings = state.settings
    val mcpLabel = settings?.let { mcpStateLabel(HomeProjection.mcpRow(it)) }
    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.testTag("route:AgentConnections"),
        topBar = {
            RouteTopBar(
                title = { Text(stringResource(R.string.agent_connection_title)) },
                navigationIcon = { BackButton("route:AgentConnections", R.string.agent_connection_title, back) },
            )
        },
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.failed) {
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.state_error)) },
                        trailingContent = {
                            Button(onClick = viewModel::refresh, modifier = Modifier.testTag("agent:retry")) {
                                Text(stringResource(R.string.action_retry))
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.testTag("agent:state"),
                    )
                }
            }
            item { WayRow(R.string.home_mcp, R.drawable.ic_lan, mcpLabel, "agent:local_mcp", openMcp) }
        }
    }
    LaunchedEffect(Unit) { viewModel.refresh() }
}

/** One connection way: its own name, the state its owner reports, and its own page. */
@Composable
private fun WayRow(@StringRes title: Int, @DrawableRes icon: Int, @StringRes state: Int?, tag: String, open: () -> Unit) {
    val label = state
    ListItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = if (label != null) ({ Text(stringResource(label)) }) else null,
        leadingContent = { RowIcon(icon) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = open).testTag(tag),
    )
}

@StringRes
internal fun mcpStateLabel(row: HomeMcpRow): Int = when (row) {
    HomeMcpRow.Off -> R.string.mcp_state_off
    HomeMcpRow.Running -> R.string.mcp_state_running
    HomeMcpRow.EnabledNotRunning -> R.string.mcp_state_enabled_not_running
}

/** "本地 MCP 已连接": every connected agent, joined the way the locale lists names. */
@Composable
internal fun agentConnectionLabel(summary: AgentConnectionSummary): String = when {
    summary.connected.isNotEmpty() -> {
        val names = summary.connected.map { agent ->
            stringResource(
                when (agent) {
                    ConnectedAgent.LocalMcp -> R.string.home_mcp
                },
            )
        }
        stringResource(R.string.agent_connected, android.icu.text.ListFormatter.getInstance().format(names))
    }
    summary.unreadable -> stringResource(R.string.state_error)
    else -> stringResource(R.string.agent_connection_idle)
}
