package com.fable.browser.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fable.browser.mcp.McpSessionManager
import org.json.JSONObject
import kotlin.math.roundToInt

@Composable
fun McpSettingsScreen(onBack: () -> Unit) {
    val state by McpSessionManager.state.collectAsStateWithLifecycle()
    var endpoint by remember { mutableStateOf(state.endpoint.ifBlank { "https://dust.tt/mcp" }) }
    var duration by remember { mutableFloatStateOf(60f) }
    var automaticAuth by remember { mutableStateOf(state.automaticAuth) }
    var customHeaders by remember { mutableStateOf(state.customHeaders) }
    var customHeaderText by remember { mutableStateOf(state.customHeaderText) }
    var toolArgsText by remember { mutableStateOf("{\"url\":\"https://bloxd.io\"}") }

    LaunchedEffect(state.endpoint) {
        if (state.endpoint.isNotBlank()) endpoint = state.endpoint
    }

    SettingsPage(title = "MCP connection & live control", onBack = onBack) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = when {
                            state.connected -> "● MCP Connected (${state.remainingMinutes}m left)"
                            state.awaitingOAuth -> "◐ Waiting for Dust / OAuth 2.1 Sign-In..."
                            state.connecting -> "◐ Connecting MCP..."
                            else -> "○ MCP Disconnected"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Status: ${state.status}\nLive AI Action: ${state.currentAction}" +
                            if (state.oauthAccountNote.isNotBlank()) "\nAuth: ${state.oauthAccountNote}" else "",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Text(
                text = "Connect Dust MCP (OAuth 2.1 + PKCE + RFC 8707 resource) using https://dust.tt/mcp (Global) or https://eu.dust.tt/mcp (EU), or use local://fable-mcp.",
                style = MaterialTheme.typography.bodyMedium
            )

            // Quick presets for Dust Global, Dust EU, and Local MCP
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            ) {
                FilterChip(
                    selected = endpoint.equals("https://dust.tt/mcp", true),
                    onClick = { endpoint = "https://dust.tt/mcp"; automaticAuth = true; customHeaders = false },
                    label = { Text("Dust Global") }
                )
                FilterChip(
                    selected = endpoint.equals("https://eu.dust.tt/mcp", true),
                    onClick = { endpoint = "https://eu.dust.tt/mcp"; automaticAuth = true; customHeaders = false },
                    label = { Text("Dust EU") }
                )
                FilterChip(
                    selected = endpoint.equals("local://fable-mcp", true),
                    onClick = { endpoint = "local://fable-mcp" },
                    label = { Text("Local Fable MCP") }
                )
            }

            OutlinedTextField(
                value = endpoint,
                onValueChange = { endpoint = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("MCP server URL") },
                placeholder = { Text("https://dust.tt/mcp or https://eu.dust.tt/mcp") },
                singleLine = true
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Show Live AI HUD in Browser")
                    Text(
                        "Displays a live floating panel & click marker in the browser while MCP is active",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = state.showLiveHud, onCheckedChange = { McpSessionManager.setShowLiveHud(it) })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Automatic OAuth 2.1 (Dust / PKCE)")
                    Text(
                        "Required for Dust MCP (uses Dynamic Client Registration + resource parameter)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = automaticAuth, onCheckedChange = { automaticAuth = it })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Use custom headers / Bearer token")
                Switch(checked = customHeaders, onCheckedChange = { customHeaders = it })
            }

            if (customHeaders) {
                OutlinedTextField(
                    value = customHeaderText,
                    onValueChange = {
                        customHeaderText = it
                        McpSessionManager.setCustomHeaderText(it)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Authorization Bearer token or Header: Value") },
                    placeholder = { Text("Bearer ... or X-API-Key: ...") },
                    singleLine = false,
                    maxLines = 3
                )
            }

            Column(Modifier.fillMaxWidth()) {
                val mins = duration.roundToInt()
                Text("Session lifetime: $mins minute${if (mins == 1) "" else "s"}")
                Slider(value = duration, onValueChange = { duration = it }, valueRange = 1f..1440f)
                Text(
                    "1 minute to 24 hours (default 1 hour). Automatically disconnects when expired.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    enabled = !state.connecting,
                    onClick = {
                        McpSessionManager.connect(
                            endpoint = endpoint,
                            durationMinutes = duration.roundToInt(),
                            automaticAuth = automaticAuth,
                            customHeaders = customHeaders,
                            customHeaderText = customHeaderText
                        )
                    }
                ) {
                    Text(if (state.connected) "Reconnect" else "Connect")
                }
                OutlinedButton(
                    enabled = !state.connecting,
                    onClick = {
                        endpoint = "local://fable-mcp"
                        McpSessionManager.connect("local://fable-mcp", duration.roundToInt(), automaticAuth, false, customHeaderText)
                    }
                ) {
                    Text("Local MCP")
                }
                TextButton(enabled = state.connected || state.connecting, onClick = { McpSessionManager.disconnect() }) {
                    Text("Stop")
                }
                if (state.oauthAccountNote.isNotBlank()) {
                    TextButton(onClick = { McpSessionManager.clearOAuthSession() }) {
                        Text("Reset OAuth")
                    }
                }
            }

            HorizontalDivider()

            Text("Tool Arguments (JSON)", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(
                value = toolArgsText,
                onValueChange = { toolArgsText = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("JSON arguments") },
                placeholder = { Text("{\"url\":\"https://bloxd.io\"}") },
                singleLine = true
            )

            Text("Available MCP tools (${state.tools.size})", style = MaterialTheme.typography.titleSmall)
            state.tools.forEach { tool ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(tool.name + if (tool.builtIn) " · Live Browser Tool" else " · Remote MCP", style = MaterialTheme.typography.labelLarge)
                        if (tool.description.isNotBlank()) {
                            Text(tool.description.take(200), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                enabled = state.connected,
                                onClick = {
                                    val parsedArgs = runCatching { JSONObject(toolArgsText) }.getOrDefault(JSONObject())
                                    McpSessionManager.callTool(tool.name, parsedArgs)
                                }
                            ) {
                                Text("Run tool live")
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            Text("Live activity (${state.activity.size})", style = MaterialTheme.typography.titleSmall)
            if (state.activity.isEmpty()) {
                Text("No MCP actions recorded yet. Pick Dust Global / EU and tap Connect to sign in with OAuth 2.1.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                state.activity.asReversed().forEach { line ->
                    Text(text = line, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp))
                }
            }
        }
    }
}
