package com.jiodialer.app.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiodialer.app.R
import com.jiodialer.app.model.CallRouteMode
import com.jiodialer.app.model.SipConfig
import com.jiodialer.app.model.SipRegState
import com.jiodialer.app.model.WifiSipStatus
import com.jiodialer.app.sip.JioAutoProvisioner
import com.jiodialer.app.sip.ProvisionResult
import com.jiodialer.app.ui.theme.DialerColors
import kotlinx.coroutines.launch

@Composable
fun SipSettingsDrawer(
    sipConfig: SipConfig,
    wifiStatus: WifiSipStatus,
    contactCount: Int,
    onSaveSip: (SipConfig) -> Unit,
    onRescanWifi: () -> Unit,
    onImportContacts: () -> Unit,
    onExportContacts: () -> Unit,
    onClearRecents: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var sipServer by remember { mutableStateOf(sipConfig.sipServer) }
    var outboundProxy by remember { mutableStateOf(sipConfig.outboundProxy) }
    var transport by remember { mutableStateOf(sipConfig.transport) }
    var username by remember { mutableStateOf(sipConfig.username) }
    var password by remember { mutableStateOf(sipConfig.password) }
    var callMode by remember { mutableStateOf(sipConfig.callMode) }

    var isAutoFilling by remember { mutableStateOf(false) }
    var autoFillStatus by remember { mutableStateOf<String?>(null) }
    var otpPrompt by remember { mutableStateOf<ProvisionResult.OtpRequired?>(null) }
    var otpInput by remember { mutableStateOf("") }

    LaunchedEffect(sipConfig) {
        sipServer = sipConfig.sipServer
        outboundProxy = sipConfig.outboundProxy
        transport = sipConfig.transport
        username = sipConfig.username
        password = sipConfig.password
        callMode = sipConfig.callMode
    }

    val statusDotColor = when {
        wifiStatus.sipRegState == SipRegState.REGISTERED -> DialerColors.OnlineGreen
        wifiStatus.jioFiberDetected -> DialerColors.OnlineGreen
        wifiStatus.isWifiConnected -> DialerColors.WarnAmber
        else -> DialerColors.TextMuted
    }

    // OTP Popup when AirFiber / JioFiber router asks to whitelist this phone
    otpPrompt?.let { pending ->
        AlertDialog(
            onDismissRequest = { if (!isAutoFilling) otpPrompt = null },
            title = { Text("JioFiber / AirFiber OTP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Enter the SMS OTP sent to ${pending.maskedPhone} to auto-fill SIP from ${pending.gatewayIp}:",
                        fontSize = 13.sp
                    )
                    OutlinedTextField(
                        value = otpInput,
                        onValueChange = { otpInput = it },
                        label = { Text("Enter OTP") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isAutoFilling && otpInput.isNotBlank(),
                    onClick = {
                        isAutoFilling = true
                        autoFillStatus = "Verifying OTP with router..."
                        scope.launch {
                            val result = JioAutoProvisioner.submitOtp(
                                gatewayIp = pending.gatewayIp,
                                otp = otpInput,
                                sessionCookie = pending.sessionCookie,
                                deviceMac = pending.deviceMac
                            )
                            isAutoFilling = false
                            when (result) {
                                is ProvisionResult.Success -> {
                                    otpPrompt = null
                                    otpInput = ""
                                    sipServer = result.sip.sipServer
                                    outboundProxy = result.sip.outboundProxy
                                    transport = "TLS"
                                    username = result.sip.username
                                    password = result.sip.password
                                    autoFillStatus = "Auto-filled from ${result.sip.gatewayIp}"
                                    onSaveSip(
                                        sipConfig.copy(
                                            sipServer = result.sip.sipServer,
                                            outboundProxy = result.sip.outboundProxy,
                                            transport = "TLS",
                                            username = result.sip.username,
                                            password = result.sip.password,
                                            uuid = result.sip.uuid,
                                            callMode = callMode,
                                            autoFilled = true
                                        )
                                    )
                                }
                                is ProvisionResult.Error -> {
                                    autoFillStatus = result.message
                                }
                                is ProvisionResult.OtpRequired -> {
                                    autoFillStatus = "Router requested a new OTP."
                                }
                            }
                        }
                    }
                ) {
                    Text(if (isAutoFilling) "Verifying..." else "Verify & Fill")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isAutoFilling,
                    onClick = { otpPrompt = null }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    ModalDrawerSheet(
        drawerContainerColor = DialerColors.BgApp,
        modifier = Modifier
            .width(330.dp)
            .fillMaxHeight()
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // App Brand Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_app_logo),
                    contentDescription = "Phone Logo",
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Phone Dialer", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Default +91 • $contactCount Contacts",
                        fontSize = 12.sp,
                        color = DialerColors.TextSecondary
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close")
                }
            }

            HorizontalDivider(color = DialerColors.BorderSubtle)

            // Live Wi-Fi & JioFiber / AirFiber Auto-Fill Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = DialerColors.SurfaceCard
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Wifi,
                                contentDescription = null,
                                tint = DialerColors.SectionPurple,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Wi-Fi & JioFiber / AirFiber SIP",
                                fontWeight = FontWeight.SemiBold,
                                color = DialerColors.SectionPurple,
                                fontSize = 14.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(statusDotColor)
                        )
                    }

                    Text(
                        text = autoFillStatus ?: wifiStatus.message,
                        fontSize = 12.5.sp,
                        color = DialerColors.TextSecondary
                    )

                    // Call Routing Mode selector
                    Column {
                        Text(
                            "Call Routing",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DialerColors.TextSecondary
                        )
                        CallRouteMode.entries.forEach { mode ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { callMode = mode }
                            ) {
                                RadioButton(
                                    selected = callMode == mode,
                                    onClick = { callMode = mode }
                                )
                                Text(mode.label, fontSize = 12.5.sp)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = sipServer,
                        onValueChange = { sipServer = it },
                        label = { Text("SIP Server") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = outboundProxy,
                        onValueChange = { outboundProxy = it },
                        label = { Text("Outbound Proxy (Host:Port)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("TLS", "TCP", "UDP").forEach { proto ->
                            val selected = transport.equals(proto, ignoreCase = true)
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (selected) DialerColors.LavenderPill else DialerColors.BgApp,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(50))
                                    .clickable { transport = proto }
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(vertical = 8.dp)
                                ) {
                                    Text(
                                        text = proto,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) DialerColors.LavenderText else DialerColors.TextPrimary
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("SIP Username (e.g. +91...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("SIP Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            enabled = !isAutoFilling,
                            onClick = {
                                isAutoFilling = true
                                autoFillStatus = "Scanning for AirFiber / JioFiber router..."
                                onRescanWifi()
                                scope.launch {
                                    val result = JioAutoProvisioner.autoDetectAndFetch(context)
                                    isAutoFilling = false
                                    when (result) {
                                        is ProvisionResult.Success -> {
                                            sipServer = result.sip.sipServer
                                            outboundProxy = result.sip.outboundProxy
                                            transport = "TLS"
                                            username = result.sip.username
                                            password = result.sip.password
                                            autoFillStatus = "Auto-filled from ${result.sip.gatewayIp}"
                                            onSaveSip(
                                                sipConfig.copy(
                                                    sipServer = result.sip.sipServer,
                                                    outboundProxy = result.sip.outboundProxy,
                                                    transport = "TLS",
                                                    username = result.sip.username,
                                                    password = result.sip.password,
                                                    uuid = result.sip.uuid,
                                                    callMode = callMode,
                                                    autoFilled = true
                                                )
                                            )
                                        }
                                        is ProvisionResult.OtpRequired -> {
                                            autoFillStatus = "OTP sent to ${result.maskedPhone}"
                                            otpInput = ""
                                            otpPrompt = result
                                        }
                                        is ProvisionResult.Error -> {
                                            autoFillStatus = result.message
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isAutoFilling) "Scanning..." else "Auto-Fill", fontSize = 13.sp)
                        }
                        Button(
                            onClick = {
                                onSaveSip(
                                    sipConfig.copy(
                                        sipServer = sipServer.trim(),
                                        outboundProxy = outboundProxy.trim(),
                                        transport = transport,
                                        username = username.trim(),
                                        password = password,
                                        callMode = callMode
                                    )
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = DialerColors.SectionPurple),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Save & Connect", fontSize = 13.sp)
                        }
                    }
                }
            }

            // Contacts & History Actions Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = DialerColors.SurfaceCard
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Contacts & History",
                        fontWeight = FontWeight.SemiBold,
                        color = DialerColors.SectionPurple,
                        fontSize = 14.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                onClose()
                                onImportContacts()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Import", fontSize = 13.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                onClose()
                                onExportContacts()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Export .vcf", fontSize = 13.sp)
                        }
                    }
                    Button(
                        onClick = {
                            onClearRecents()
                            onClose()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFDE8E8),
                            contentColor = DialerColors.DangerRed
                        ),
                        elevation = ButtonDefaults.buttonElevation(0.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Clear Call History", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
