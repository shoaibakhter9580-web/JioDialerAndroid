package com.jiodialer.app.ui.settings

import android.net.ConnectivityManager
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
import com.jiodialer.app.sip.JioProvisioningException
import com.jiodialer.app.sip.JioWifiDetector
import com.jiodialer.app.ui.theme.DialerColors
import kotlinx.coroutines.launch

@Composable
fun SipSettingsDrawer(
    sipConfig: SipConfig,
    suggestedSipUsername: String?,
    wifiStatus: WifiSipStatus,
    contactCount: Int,
    onSaveSip: (SipConfig) -> Unit,
    onFindAirFiberProxy: suspend () -> String?,
    onFindAirFiberVoiceLine: suspend (String) -> String?,
    onImportSip: () -> Unit,
    onImportContacts: () -> Unit,
    onExportContacts: () -> Unit,
    onClearRecents: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val provisioner = remember(context) {
        JioAutoProvisioner(context.getSystemService(ConnectivityManager::class.java))
    }

    var sipServer by remember { mutableStateOf(sipConfig.sipServer) }
    var outboundProxy by remember { mutableStateOf(sipConfig.outboundProxy) }
    var transport by remember { mutableStateOf(sipConfig.transport) }
    var username by remember { mutableStateOf(sipConfig.username) }
    var password by remember { mutableStateOf(sipConfig.password) }
    var callMode by remember { mutableStateOf(sipConfig.callMode) }

    var isAutoFilling by remember { mutableStateOf(false) }
    var autoFillStatus by remember { mutableStateOf<String?>(null) }
    var showSetup by remember { mutableStateOf(false) }
    var setupBusy by remember { mutableStateOf(false) }
    var setupError by remember { mutableStateOf<String?>(null) }
    var deviceMac by remember { mutableStateOf("") }
    var certificatePin by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    var otpSession by remember { mutableStateOf<JioAutoProvisioner.OtpSession?>(null) }

    LaunchedEffect(sipConfig.sipServer, sipConfig.outboundProxy, sipConfig.transport) {
        sipServer = sipConfig.sipServer
        outboundProxy = sipConfig.outboundProxy
        transport = sipConfig.transport
    }
    LaunchedEffect(sipConfig.username, sipConfig.password) {
        if (sipConfig.password.isNotBlank() || username.isBlank()) username = sipConfig.username
        password = sipConfig.password
    }
    LaunchedEffect(suggestedSipUsername) {
        if (username.isBlank() && password.isBlank()) username = suggestedSipUsername.orEmpty()
    }
    LaunchedEffect(sipConfig.callMode) {
        callMode = sipConfig.callMode
    }

    val statusDotColor = when {
        wifiStatus.sipRegState == SipRegState.REGISTERED -> DialerColors.OnlineGreen
        wifiStatus.isWifiConnected -> DialerColors.WarnAmber
        else -> DialerColors.TextMuted
    }

    if (showSetup) {
        val session = otpSession
        val closeSetup = {
            showSetup = false
            setupError = null
            otpSession = null
            otp = ""
        }
        AlertDialog(
            onDismissRequest = { if (!setupBusy) closeSetup() },
            title = { Text("Verify Jio SIP setup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (session == null) {
                        Text("Use the MAC address shown in Android Wi-Fi details for this network.")
                        OutlinedTextField(
                            value = deviceMac,
                            onValueChange = { deviceMac = it },
                            label = { Text("Wi-Fi MAC address") },
                            singleLine = true,
                            enabled = !setupBusy
                        )
                        OutlinedTextField(
                            value = certificatePin,
                            onValueChange = { certificatePin = it },
                            label = { Text("Router certificate SHA-256") },
                            supportingText = { Text("Optional. Use a fingerprint you verified with Jio or your router administrator.") },
                            singleLine = true,
                            enabled = !setupBusy
                        )
                    } else {
                        Text(session.maskedPhone?.let { "Enter the Jio OTP sent to $it." }
                            ?: "Enter the Jio OTP sent to the registered number.")
                        OutlinedTextField(
                            value = otp,
                            onValueChange = { otp = it },
                            label = { Text("Jio OTP") },
                            singleLine = true,
                            enabled = !setupBusy,
                            visualTransformation = PasswordVisualTransformation()
                        )
                    }
                    setupError?.let { Text(it, color = DialerColors.DangerRed) }
                }
            },
            confirmButton = {
                Button(
                    enabled = !setupBusy && if (session == null) deviceMac.isNotBlank() else otp.isNotBlank(),
                    onClick = {
                        setupBusy = true
                        setupError = null
                        scope.launch {
                            try {
                                if (session == null) {
                                    otpSession = provisioner.sendOtp(deviceMac, certificatePin)
                                } else {
                                    val profile = provisioner.verifyOtp(session, otp)
                                    sipServer = profile.sipServer
                                    outboundProxy = profile.outboundProxy
                                    transport = profile.transport
                                    username = profile.username
                                    password = profile.password
                                    onSaveSip(profile.copy(callMode = callMode))
                                    autoFillStatus = null
                                    closeSetup()
                                }
                            } catch (e: JioProvisioningException) {
                                setupError = e.message
                            } finally {
                                setupBusy = false
                            }
                        }
                    }
                ) {
                    Text(if (setupBusy) "Please wait…" else if (session == null) "Send OTP" else "Verify & fill")
                }
            },
            dismissButton = { TextButton(enabled = !setupBusy, onClick = closeSetup) { Text("Cancel") } }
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
                                if (sipConfig.username.isNotBlank() && sipConfig.password.isNotBlank()) {
                                    sipServer = sipConfig.sipServer
                                    outboundProxy = sipConfig.outboundProxy
                                    transport = sipConfig.transport
                                    username = sipConfig.username
                                    password = sipConfig.password
                                    autoFillStatus = null
                                    onSaveSip(sipConfig.copy(callMode = callMode))
                                } else {
                                    isAutoFilling = true
                                    autoFillStatus = "Checking Wi-Fi for the SIP proxy…"
                                    scope.launch {
                                        try {
                                            val proxy = onFindAirFiberProxy()
                                            sipServer = JioWifiDetector.DEFAULT_JIO_DOMAIN
                                            transport = "TLS"
                                            if (proxy != null) {
                                                outboundProxy = proxy
                                                if (username.isBlank() && password.isBlank()) {
                                                    val line = onFindAirFiberVoiceLine(proxy)
                                                    if (line != null && username.isBlank()) username = line
                                                }
                                            }
                                            autoFillStatus = when {
                                                proxy == null -> "Server and TLS filled. SIP proxy on port 5068 could not be reached on this Wi-Fi."
                                                username.isNotBlank() && password.isBlank() ->
                                                    "Line number and SIP network settings filled. Verify with Jio for the password."
                                                username.isBlank() || password.isBlank() ->
                                                    "SIP network settings filled. Verify with Jio to get your username and password."
                                                else -> "SIP network settings filled. Tap Save & Connect."
                                            }
                                            if (proxy != null && (username.isBlank() || password.isBlank())) {
                                                showSetup = true
                                            }
                                        } finally {
                                            isAutoFilling = false
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isAutoFilling) "Scanning..." else "Auto-Fill", fontSize = 13.sp)
                        }
                        Button(
                            enabled = !isAutoFilling,
                            onClick = {
                                autoFillStatus = null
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
                    if (username.isBlank() || password.isBlank()) {
                        OutlinedButton(
                            onClick = { showSetup = true },
                            enabled = !isAutoFilling,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Verify with Jio", fontSize = 13.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            autoFillStatus = null
                            onImportSip()
                        },
                        enabled = !isAutoFilling,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Import SIP profile", fontSize = 13.sp)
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
