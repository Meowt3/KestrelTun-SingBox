package com.flclash.nativevpn.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Language
import com.flclash.nativevpn.i18n.AppLanguage
import com.flclash.nativevpn.i18n.LocalAppStrings
import com.flclash.nativevpn.model.AppThemeMode
import com.flclash.nativevpn.model.AppThemePalette
import com.flclash.nativevpn.model.GeminiBypassMode
import com.flclash.nativevpn.ui.MainViewModel
import com.flclash.nativevpn.ui.components.cardBorderStroke
import com.flclash.nativevpn.ui.components.formatBytes
import kotlin.math.roundToInt

private data class PastelSwatch(
    val palette: AppThemePalette,
    val color: Color,
    val isDynamic: Boolean = false
)

@Composable
private fun SettingsIconBadge(icon: ImageVector, active: Boolean = true) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(
                if (active) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHighest
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(19.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: MainViewModel) {
    val s = LocalAppStrings.current
    var settingsTab by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // M3 Expressive Sliding-Pill Sub-Tab Switcher
        val subTabs = remember(s) { listOf(s.setTabRoutes, s.setTabApps, s.setTabAuto, s.setTabTheme) }
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = cardBorderStroke(),
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp)
            ) {
                val segWidth = maxWidth / subTabs.size
                val segOffset by animateDpAsState(
                    targetValue = segWidth * settingsTab,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    ),
                    label = "settings_pill_offset"
                )
                Box(
                    modifier = Modifier
                        .offset(x = segOffset)
                        .width(segWidth)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                )
                Row(modifier = Modifier.fillMaxSize()) {
                    subTabs.forEachIndexed { idx, label ->
                        val selected = settingsTab == idx
                        val labelColor by animateColorAsState(
                            targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            animationSpec = tween(200),
                            label = "set_tab_color_$idx"
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { settingsTab = idx },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = labelColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        AnimatedContent(
            targetState = settingsTab,
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (fadeIn(tween(220)) + slideInHorizontally(spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)) { dir * it / 8 }) togetherWith
                    (fadeOut(tween(150)) + slideOutHorizontally(tween(160)) { -dir * it / 12 })
            },
            label = "settings_tab_transition",
            modifier = Modifier.weight(1f)
        ) { tab ->
            when (tab) {
                0 -> RoutesSettingsTab(viewModel)
                1 -> AppsSettingsTab(viewModel)
                2 -> AutoSettingsTab(viewModel)
                else -> ThemeSettingsTab(viewModel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoutesSettingsTab(viewModel: MainViewModel) {
    val s = LocalAppStrings.current
    val routing by viewModel.routingConfig.collectAsState()
    val connections by viewModel.connections.collectAsState()
    var showRuDnsField by remember { mutableStateOf(false) }
    var showCustomDomains by remember { mutableStateOf(routing.customProxyDomains.isNotEmpty() || routing.customDirectDomains.isNotEmpty()) }
    var showYamlSheet by remember { mutableStateOf(false) }
    var showConnectionsSheet by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // AdBlock
        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.animateContentSize(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SettingsIconBadge(Icons.Rounded.Block, routing.adBlockEnabled)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(s.setAdBlockTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(s.setAdBlockSub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = routing.adBlockEnabled, onCheckedChange = viewModel::toggleAdBlock)
                }
                AnimatedVisibility(visible = routing.adBlockEnabled, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        SettingSwitchRow(
                            title = s.setRuleProvidersTitle,
                            subtitle = s.setRuleProvidersSub,
                            checked = routing.useRuleProviders,
                            onCheckedChange = { enabled -> viewModel.updateRoutingFields { it.copy(useRuleProviders = enabled) } }
                        )
                    }
                }
            }
        }

        // Gemini & AI Bypass
        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.animateContentSize(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SettingsIconBadge(Icons.Rounded.AutoAwesome, routing.geminiBypassEnabled)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(s.setDedicatedDnsTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(s.setDedicatedDnsSub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = routing.geminiBypassEnabled, onCheckedChange = viewModel::toggleGeminiBypass)
                }
                AnimatedVisibility(visible = routing.geminiBypassEnabled, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = routing.geminiBypassMode == GeminiBypassMode.PROXY_DOH,
                                onClick = { viewModel.setGeminiBypassMode(GeminiBypassMode.PROXY_DOH) },
                                label = { Text(s.setViaVpnRec) }
                            )
                            FilterChip(
                                selected = routing.geminiBypassMode == GeminiBypassMode.CUSTOM_DNS,
                                onClick = { viewModel.setGeminiBypassMode(GeminiBypassMode.CUSTOM_DNS) },
                                label = { Text(s.setCustomDns) }
                            )
                        }
                        if (routing.geminiBypassMode == GeminiBypassMode.CUSTOM_DNS) {
                            OutlinedTextField(
                                value = routing.geminiCustomDns,
                                onValueChange = { dns -> viewModel.updateRoutingFields { it.copy(geminiCustomDns = dns) } },
                                label = { Text(s.setDnsAddressLabel) },
                                singleLine = true,
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }

        // Russian Sites Direct Bypass
        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.animateContentSize(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SettingsIconBadge(Icons.Rounded.Public, routing.ruBypassEnabled)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(s.setLocalDomainsTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(s.setLocalDomainsSub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = routing.ruBypassEnabled, onCheckedChange = viewModel::toggleRuBypass)
                }
                if (routing.ruBypassEnabled) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showRuDnsField = !showRuDnsField }
                            .padding(vertical = 4.dp, horizontal = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(String.format(s.setDirectDnsCurrent, routing.directDns), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Icon(if (showRuDnsField) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    AnimatedVisibility(visible = showRuDnsField) {
                        OutlinedTextField(
                            value = routing.directDns,
                            onValueChange = { dns -> viewModel.updateRoutingFields { it.copy(directDns = dns) } },
                            label = { Text(s.setDirectDnsLabel) },
                            singleLine = true,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // Custom Domains
        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.animateContentSize(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
        ) {
            var proxyText by remember(routing.customProxyDomains) { mutableStateOf(routing.customProxyDomains.joinToString(", ")) }
            var directText by remember(routing.customDirectDomains) { mutableStateOf(routing.customDirectDomains.joinToString(", ")) }
            val totalCustom = routing.customProxyDomains.size + routing.customDirectDomains.size

            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showCustomDomains = !showCustomDomains },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SettingsIconBadge(Icons.Rounded.Dns, totalCustom > 0)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(s.setCustomDomainsTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (totalCustom > 0) "$totalCustom"
                            else s.setCustomDomainsSub,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(if (showCustomDomains) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AnimatedVisibility(visible = showCustomDomains) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = proxyText,
                            onValueChange = { proxyText = it },
                            label = { Text(s.setCustomProxyLabel) },
                            placeholder = { Text("youtube.com, openai.com") },
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = directText,
                            onValueChange = { directText = it },
                            label = { Text(s.setCustomDirectLabel) },
                            placeholder = { Text("sberbank.ru, gosuslugi.ru") },
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { viewModel.saveCustomDomains(proxyText, directText) },
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(s.setSaveDomains, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Connections & YAML row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = {
                    viewModel.refreshConnections()
                    showConnectionsSheet = true
                },
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Lan, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(s.setActiveConnections, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = { showYamlSheet = true },
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("config.yaml", maxLines = 1)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }

    if (showConnectionsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showConnectionsSheet = false },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 380.dp, max = 620.dp)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("${s.setActiveConnections} (${connections.size})", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = { showConnectionsSheet = false }) { Icon(Icons.Rounded.Close, contentDescription = s.proxiesClose) }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { viewModel.refreshConnections() }, shape = RoundedCornerShape(999.dp), modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(s.setRefreshConns)
                    }
                    OutlinedButton(onClick = { viewModel.closeConnectionsNow() }, shape = RoundedCornerShape(999.dp), modifier = Modifier.weight(1f)) {
                        Text(s.setCloseAllConns)
                    }
                }
                if (connections.isEmpty()) {
                    Text(s.setNoActiveConns, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp))
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        items(connections, key = { it.id }) { conn ->
                            Card(shape = RoundedCornerShape(20.dp), border = cardBorderStroke(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(conn.host, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${conn.network} • ${conn.chain}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text("↓${formatBytes(conn.downloadBytes, s)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showYamlSheet) {
        val yaml = remember { viewModel.generatePreviewYaml() }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showYamlSheet = false },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 420.dp, max = 660.dp)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("config.yaml (mihomo)", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = { showYamlSheet = false }) { Icon(Icons.Rounded.Close, contentDescription = s.proxiesClose) }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.background)
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(yaml.take(12000), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun AppsSettingsTab(viewModel: MainViewModel) {
    val s = LocalAppStrings.current
    val splitTunnel by viewModel.splitTunnelConfig.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()
    var search by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { viewModel.loadInstalledApps() }

    val selectedSet = remember(splitTunnel.selectedPackages) { splitTunnel.selectedPackages.toSet() }
    val filtered = remember(installedApps, search, selectedSet) {
        val q = search.trim()
        val base = if (q.isEmpty()) installedApps
        else installedApps.filter { it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true) }
        base.sortedWith(compareByDescending<com.flclash.nativevpn.model.InstalledAppItem> { it.packageName in selectedSet }.thenBy { it.label.lowercase() })
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.animateContentSize()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsIconBadge(Icons.Rounded.Apps, splitTunnel.enabled)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(s.setSplitTunnelTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (splitTunnel.enabled) "${splitTunnel.selectedPackages.size} ${s.dashAppsCount}"
                            else s.setSplitTunnelSub,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = splitTunnel.enabled, onCheckedChange = { enabled -> viewModel.updateSplitTunnel { it.copy(enabled = enabled) } })
                }

                Button(
                    onClick = { viewModel.smartSelectRuApps() },
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(s.setSmartRuApps, fontWeight = FontWeight.SemiBold)
                }

                if (splitTunnel.enabled) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = splitTunnel.bypassSelected,
                            onClick = { viewModel.updateSplitTunnel { it.copy(bypassSelected = true) } },
                            label = { Text(s.setBypassSelected, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !splitTunnel.bypassSelected,
                            onClick = { viewModel.updateSplitTunnel { it.copy(bypassSelected = false) } },
                            label = { Text(s.setProxyOnlySelected, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        if (splitTunnel.enabled) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text(s.setSearchApps) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) { Icon(Icons.Rounded.Close, contentDescription = s.proxiesClear) }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.fillMaxWidth()
            )
            LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filtered, key = { it.packageName }) { appItem ->
                    val checked = appItem.packageName in selectedSet
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val next = if (checked) selectedSet - appItem.packageName else selectedSet + appItem.packageName
                                viewModel.updateSplitTunnel { it.copy(selectedPackages = next.toList()) }
                            },
                        shape = RoundedCornerShape(20.dp),
                        border = cardBorderStroke(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (checked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceContainer
                        )
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    val next = if (isChecked) selectedSet + appItem.packageName else selectedSet - appItem.packageName
                                    viewModel.updateSplitTunnel { it.copy(selectedPackages = next.toList()) }
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(appItem.label, style = MaterialTheme.typography.bodyMedium, fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(appItem.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutoSettingsTab(viewModel: MainViewModel) {
    val s = LocalAppStrings.current
    val autoPing by viewModel.autoPingConfig.collectAsState()
    val customGroups by viewModel.customGroups.collectAsState()
    val logs by viewModel.logs.collectAsState()
    var showAdvancedAuto by remember { mutableStateOf(false) }
    var showLogsDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val powerManager = remember(context) { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    var ignoringBatteryOpt by remember {
        mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true)
    }
    LaunchedEffect(Unit) {
        viewModel.refreshLogs()
        ignoringBatteryOpt = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Battery Optimization Card for reliable background "press once & forget" failover
        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SettingsIconBadge(Icons.Rounded.BatterySaver, ignoringBatteryOpt)
                Column(modifier = Modifier.weight(1f)) {
                    Text(s.setBatteryOptTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (ignoringBatteryOpt) s.setBatteryOptGranted else s.setBatteryOptNeeded,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!ignoringBatteryOpt) {
                    FilledTonalButton(
                        onClick = {
                            runCatching {
                                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                context.startActivity(intent)
                            }
                            ignoringBatteryOpt = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
                        },
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(s.setBatteryOptBtn, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }

        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.animateContentSize(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsIconBadge(Icons.Rounded.Bolt, autoPing.enabled)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(s.proxiesAuto, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(s.setAutoRecoverSub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = autoPing.enabled, onCheckedChange = { checked -> viewModel.updateAutoPing { it.copy(enabled = checked) } })
                }

                if (autoPing.enabled) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    Text(String.format(s.setIntervalLabel, autoPing.intervalMinutes), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(5, 10, 15, 30, 60).forEach { minutes ->
                            FilterChip(
                                selected = autoPing.intervalMinutes == minutes,
                                onClick = { viewModel.updateAutoPing { it.copy(intervalMinutes = minutes) } },
                                label = { Text("$minutes ${s.unitMin}") }
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    SettingSwitchRow(
                        title = s.setAutoRecoverTitle,
                        subtitle = s.setAutoRecoverSub,
                        checked = autoPing.autoRecoverOnDrop,
                        onCheckedChange = { checked -> viewModel.updateAutoPing { it.copy(autoRecoverOnDrop = checked) } }
                    )
                }

                TextButton(onClick = { showAdvancedAuto = !showAdvancedAuto }, modifier = Modifier.align(Alignment.End)) {
                    Text(if (showAdvancedAuto) "−" else "+")
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(if (showAdvancedAuto) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
                }

                AnimatedVisibility(visible = showAdvancedAuto) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SettingSwitchRow(
                            title = s.setPauseScreenOff,
                            subtitle = s.setPauseScreenOffSub,
                            checked = autoPing.pauseWhenScreenOff,
                            onCheckedChange = { checked -> viewModel.updateAutoPing { it.copy(pauseWhenScreenOff = checked) } }
                        )
                        SettingSwitchRow(
                            title = s.setSmartCheckFirst,
                            subtitle = s.setSmartCheckFirstSub,
                            checked = autoPing.smartCheckCurrentFirst,
                            onCheckedChange = { checked -> viewModel.updateAutoPing { it.copy(smartCheckCurrentFirst = checked) } }
                        )
                        SettingSwitchRow(
                            title = s.setSortLive,
                            subtitle = null,
                            checked = autoPing.sortLiveDuringTest,
                            onCheckedChange = { checked -> viewModel.updateAutoPing { it.copy(sortLiveDuringTest = checked) } }
                        )
                        SettingSwitchRow(
                            title = s.setCloseConnsOnSwitch,
                            subtitle = null,
                            checked = autoPing.closeConnectionsOnSwitch,
                            onCheckedChange = { checked -> viewModel.updateAutoPing { it.copy(closeConnectionsOnSwitch = checked) } }
                        )
                        Text(String.format(s.setToleranceLabel, autoPing.toleranceMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(value = autoPing.toleranceMs.toFloat(), onValueChange = { v -> viewModel.updateAutoPing { it.copy(toleranceMs = v.roundToInt()) } }, valueRange = 10f..150f)
                        OutlinedTextField(
                            value = autoPing.testUrl,
                            onValueChange = { url -> viewModel.updateAutoPing { it.copy(testUrl = url) } },
                            label = { Text(s.setTestUrlLabel) },
                            singleLine = true,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        OutlinedButton(
            onClick = {
                viewModel.refreshLogs()
                showLogsDialog = true
            },
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("${s.setCoreLogsTitle} (${logs.size})")
        }

        Spacer(modifier = Modifier.height(12.dp))
    }

    if (showLogsDialog) {
        val logSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showLogsDialog = false },
            sheetState = logSheetState,
            shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 420.dp, max = 660.dp)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(s.setCoreLogsTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { viewModel.clearLogs() }) { Text(s.setClearLogs) }
                        IconButton(onClick = { showLogsDialog = false }) { Icon(Icons.Rounded.Close, contentDescription = s.proxiesClose) }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { viewModel.downloadLogsToDevice() }, shape = RoundedCornerShape(999.dp), modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(s.setDownloadLogs, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            val text = viewModel.buildDiagnosticLogText()
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "KestrelTun mihomo log")
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            runCatching { context.startActivity(Intent.createChooser(sendIntent, "KestrelTun Log")) }
                        },
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Share", maxLines = 1)
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.background)
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = if (logs.isEmpty()) s.setNoLogsYet else logs.takeLast(120).joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeSettingsTab(viewModel: MainViewModel) {
    val s = LocalAppStrings.current
    val themeConfig by viewModel.themeConfig.collectAsState()
    val appLanguage by viewModel.appLanguage.collectAsState()

    val swatches = remember {
        listOf(
            PastelSwatch(AppThemePalette.DYNAMIC, Color(0xFFA8C7FA), isDynamic = true),
            PastelSwatch(AppThemePalette.OCEAN, Color(0xFFA8C7FA)),
            PastelSwatch(AppThemePalette.EMERALD, Color(0xFFA2DEC0)),
            PastelSwatch(AppThemePalette.TEAL, Color(0xFF9ADCD7)),
            PastelSwatch(AppThemePalette.VIOLET, Color(0xFFC9B8FA)),
            PastelSwatch(AppThemePalette.CRIMSON, Color(0xFFF8C4A6)),
            PastelSwatch(AppThemePalette.ROSE, Color(0xFFF4B6D0)),
            PastelSwatch(AppThemePalette.AMBER, Color(0xFFF2DCA2)),
            PastelSwatch(AppThemePalette.MONOCHROME, Color(0xFFD6DCE5))
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Language Selector Card
        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsIconBadge(Icons.Rounded.Language, true)
                    Column {
                        Text(s.setLanguageTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(s.setLanguageSub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AppLanguage.entries.forEach { lang ->
                        FilterChip(
                            selected = lang.code == appLanguage,
                            onClick = { viewModel.setAppLanguage(lang.code) },
                            label = { Text("${lang.flag} ${lang.nativeName}") }
                        )
                    }
                }
            }
        }

        // Theme Mode Card
        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsIconBadge(Icons.Rounded.Palette, true)
                    Text(s.setThemeModeTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        AppThemeMode.SYSTEM to s.themeSystem,
                        AppThemeMode.LIGHT to s.themeLight,
                        AppThemeMode.DARK to s.themeDark,
                        AppThemeMode.AMOLED to s.themeAmoled
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = themeConfig.mode == mode,
                            onClick = { viewModel.updateTheme { it.copy(mode = mode) } },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }

        // Clean Visual Pastel Swatches Card — NO subtitle and NO labels under circles!
        Card(
            shape = RoundedCornerShape(28.dp),
            border = cardBorderStroke(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(s.setPaletteTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                // 2 clean rows of pastel circles
                val rows = swatches.chunked(5)
                rows.forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        rowItems.forEach { item ->
                            val selected = themeConfig.palette == item.palette ||
                                (themeConfig.palette == AppThemePalette.AMOLED && item.palette == AppThemePalette.OCEAN)
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .then(
                                        if (item.isDynamic) {
                                            Modifier.background(
                                                Brush.sweepGradient(
                                                    listOf(
                                                        Color(0xFFA8C7FA),
                                                        Color(0xFFC9B8FA),
                                                        Color(0xFFF4B6D0),
                                                        Color(0xFFA2DEC0),
                                                        Color(0xFFA8C7FA)
                                                    )
                                                )
                                            )
                                        } else {
                                            Modifier.background(item.color)
                                        }
                                    )
                                    .border(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                                        shape = CircleShape
                                    )
                                    .clickable { viewModel.updateTheme { it.copy(palette = item.palette) } },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = Color(0xFF13171F),
                                        modifier = Modifier.size(22.dp)
                                    )
                                } else if (item.isDynamic) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoAwesome,
                                        contentDescription = null,
                                        tint = Color(0xFF13171F),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        var showAboutSheet by remember { mutableStateOf(false) }
        val aboutContext = LocalContext.current

        OutlinedButton(
            onClick = { showAboutSheet = true },
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(s.setAboutTitle)
        }

        if (showAboutSheet) {
            val aboutSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { showAboutSheet = false },
                sheetState = aboutSheetState,
                shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainer
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("KestrelTun", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            Text("GNU GPL-3.0", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        IconButton(onClick = { showAboutSheet = false }) {
                            Icon(Icons.Rounded.Close, contentDescription = s.proxiesClose)
                        }
                    }

                    Text(
                        text = s.setAboutSub,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                    Text(
                        text = "• MetaCubeX/mihomo (GPL-3.0)\n• heiher/hev-socks5-tunnel (MIT)\n• AndroidX, Jetpack Compose, OkHttp, SnakeYAML (Apache-2.0)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Button(
                        onClick = {
                            runCatching {
                                aboutContext.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Meowt3/KestrelTun"))
                                )
                            }
                        },
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("GitHub", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
