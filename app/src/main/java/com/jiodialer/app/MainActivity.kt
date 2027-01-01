package com.jiodialer.app

import android.Manifest
import android.app.NotificationManager
import android.media.AudioManager
import android.os.PowerManager
import android.view.KeyEvent
import android.provider.Settings
import android.content.Intent
import android.database.Cursor
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.jiodialer.app.calling.CallCenter
import com.jiodialer.app.calling.CallService
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.People
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jiodialer.app.model.Contact
import com.jiodialer.app.model.DialerTab
import com.jiodialer.app.model.SipRegState
import com.jiodialer.app.ui.call.CallOverlayScreen
import com.jiodialer.app.ui.components.CreateEditContactDialog
import com.jiodialer.app.ui.components.FavoritePickerDialog
import com.jiodialer.app.ui.contacts.ContactsScreen
import com.jiodialer.app.ui.home.HomeScreen
import com.jiodialer.app.ui.keypad.KeypadScreen
import com.jiodialer.app.ui.settings.SipSettingsDrawer
import com.jiodialer.app.ui.theme.DialerColors
import com.jiodialer.app.ui.theme.JioDialerTheme
import com.jiodialer.app.utils.PhoneFormat
import com.jiodialer.app.viewmodel.DialerViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: DialerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Volume buttons change the call volume
        volumeControlStream = android.media.AudioManager.STREAM_VOICE_CALL
        CallCenter.init(application)
        showOverLockScreen(CallCenter.callManager.activeCall.value != null)
        lifecycleScope.launch {
            CallCenter.callManager.activeCall.collect {
                showOverLockScreen(it != null)
                // Volume buttons change call volume during a call
                volumeControlStream = if (it != null) AudioManager.STREAM_VOICE_CALL
                    else AudioManager.USE_DEFAULT_STREAM_TYPE
            }
        }
        CallService.start(this)
        handleCallIntent(intent)
        setContent {
            JioDialerTheme {
                JioDialerApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleCallIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.syncFromPhone()
        CallService.start(this)
        viewModel.refreshSipOnOpen()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val volumeKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (volumeKey && CallCenter.callManager.activeCall.value?.isRinging == true) {
            CallService.silence?.invoke()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleCallIntent(intent: Intent?) {
        if (intent?.action == CallService.ACTION_ANSWER) {
            intent.action = null
            CallCenter.callManager.answer()
        }
    }

    private fun showOverLockScreen(show: Boolean) {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(show)
            setTurnScreenOn(show)
        }
    }
}

@Composable
private fun JioDialerApp(viewModel: DialerViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    val contacts by viewModel.contacts.collectAsState()
    val recents by viewModel.recents.collectAsState()
    val sipConfig by viewModel.sipConfig.collectAsState()
    val suggestedSipUsername by viewModel.suggestedSipUsername.collectAsState()
    val wifiStatus by viewModel.wifiSipStatus.collectAsState()
    val activeTab by viewModel.activeTab.collectAsState()
    val homeFilter by viewModel.homeFilter.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val favoritesExpanded by viewModel.favoritesExpanded.collectAsState()
    val dialedNumber by viewModel.dialedNumber.collectAsState()
    val activeCall by viewModel.activeCall.collectAsState()

    var showContactDialog by remember { mutableStateOf(false) }
    var editingContact by remember { mutableStateOf<Contact?>(null) }
    var defaultNewFavorite by remember { mutableStateOf(false) }
    var showFavoritePicker by remember { mutableStateOf(false) }

    // Request runtime audio, contacts, and call permissions gracefully
    val permissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.syncFromPhone()
        askToStayAwake(context)
    }

    val contactsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.syncAndroidPhonebook()
        } else {
            Toast.makeText(context, "Contacts permission required to sync phonebook", Toast.LENGTH_SHORT).show()
        }
    }

    // File picker for .vcf and .csv contact imports
    val importFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val fileName = queryFileName(context, uri)
            viewModel.importContactsFromUri(uri, fileName)
        }
    }

    val sipProfileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::importSipProfile)
    }

    // File creator for .vcf export backup
    val exportFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/vcard")
    ) { uri ->
        if (uri != null) {
            viewModel.exportContactsToUri(uri)
        }
    }

    // Voice search launcher
    val voiceSearchLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!spoken.isNullOrBlank()) {
            viewModel.updateSearchQuery(spoken)
        }
    }

    LaunchedEffect(Unit) {
        permissionsLauncher.launch(
            listOfNotNull(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.READ_CALL_LOG,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
            ).toTypedArray()
        )
    }

    LaunchedEffect(Unit) {
        viewModel.toastMessage.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                SipSettingsDrawer(
                    sipConfig = sipConfig,
                    suggestedSipUsername = suggestedSipUsername,
                    wifiStatus = wifiStatus,
                    contactCount = contacts.size,
                    onSaveSip = { viewModel.saveAndRegisterSip(it) },
                    onFindAirFiberProxy = viewModel::findAirFiberProxy,
                    onFindAirFiberVoiceLine = viewModel::findAirFiberVoiceLine,
                    onImportSip = {
                        sipProfileLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    },
                    onImportContacts = {
                        importFileLauncher.launch(arrayOf("*/*"))
                    },
                    onExportContacts = {
                        exportFileLauncher.launch("jio-dialer-contacts.vcf")
                    },
                    onClearRecents = { viewModel.clearCallHistory() },
                    onClose = { scope.launch { drawerState.close() } }
                )
            }
        ) {
            Scaffold(
                containerColor = DialerColors.BgApp,
                topBar = {
                    // Hide floating search header on Keypad tab to match Screenshot 1
                    if (activeTab != DialerTab.KEYPAD) {
                        val dotColor = when {
                            wifiStatus.sipRegState == SipRegState.REGISTERED -> DialerColors.OnlineGreen
                            wifiStatus.isWifiConnected -> DialerColors.WarnAmber
                            else -> DialerColors.TextMuted
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(DialerColors.BgApp)
                                .statusBarsPadding()
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            // Floating Material You Search Pill
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = DialerColors.SurfaceCard,
                                shadowElevation = 1.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 6.dp)
                                ) {
                                    Box {
                                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                            Icon(
                                                imageVector = Icons.Rounded.Menu,
                                                contentDescription = "Open SIP Settings"
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(top = 10.dp, end = 10.dp)
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(dotColor)
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 4.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        if (searchQuery.isEmpty()) {
                                            Text(
                                                text = "Search contacts",
                                                color = DialerColors.TextSecondary,
                                                fontSize = 16.sp
                                            )
                                        }
                                        BasicTextField(
                                            value = searchQuery,
                                            onValueChange = { viewModel.updateSearchQuery(it) },
                                            singleLine = true,
                                            textStyle = TextStyle(
                                                color = DialerColors.TextPrimary,
                                                fontSize = 16.sp
                                            ),
                                            cursorBrush = SolidColor(DialerColors.SectionPurple),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { viewModel.updateSearchQuery("") }) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                                        }
                                    }

                                    IconButton(
                                        onClick = {
                                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                                putExtra(
                                                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                                                )
                                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                                            }
                                            runCatching { voiceSearchLauncher.launch(intent) }
                                        }
                                    ) {
                                        Icon(Icons.Rounded.Mic, contentDescription = "Voice search")
                                    }
                                }
                            }

                            Spacer(Modifier.height(7.dp))

                            // Clickable Wi-Fi / JioFiber SIP Status Pill
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.White.copy(alpha = 0.78f))
                                    .border(1.dp, DialerColors.BorderSubtle, RoundedCornerShape(50))
                                    .clickable { scope.launch { drawerState.open() } }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = wifiStatus.message,
                                    fontSize = 12.sp,
                                    color = DialerColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = DialerColors.LavenderPill
                                ) {
                                    Text(
                                        text = "+91",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = DialerColors.LavenderText,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                },
                bottomBar = {
                    NavigationBar(containerColor = DialerColors.BgApp) {
                        val navItems = listOf(
                            Triple(DialerTab.HOME, Icons.Rounded.Home, "Home"),
                            Triple(DialerTab.CONTACTS, Icons.Rounded.People, "Contacts"),
                            Triple(DialerTab.KEYPAD, Icons.Rounded.Dialpad, "Keypad")
                        )
                        navItems.forEach { (tab, icon, label) ->
                            NavigationBarItem(
                                selected = activeTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label, fontSize = 12.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = DialerColors.LavenderText,
                                    selectedTextColor = DialerColors.TextPrimary,
                                    indicatorColor = DialerColors.LavenderPill,
                                    unselectedIconColor = DialerColors.TextSecondary,
                                    unselectedTextColor = DialerColors.TextSecondary
                                )
                            )
                        }
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    when (activeTab) {
                        DialerTab.HOME -> HomeScreen(
                            contacts = contacts,
                            recents = recents,
                            selectedFilter = homeFilter,
                            searchQuery = searchQuery,
                            favoritesExpanded = favoritesExpanded,
                            onSelectFilter = { viewModel.selectHomeFilter(it) },
                            onToggleFavoritesExpanded = { viewModel.toggleFavoritesExpanded() },
                            onOpenFavoritePicker = { showFavoritePicker = true },
                            onCallContact = { viewModel.callContact(it) },
                            onCallRecent = { viewModel.callRecent(it) }
                        )

                        DialerTab.CONTACTS -> ContactsScreen(
                            contacts = contacts,
                            searchQuery = searchQuery,
                            onCreateContact = {
                                editingContact = null
                                defaultNewFavorite = false
                                showContactDialog = true
                            },
                            onImportFile = { importFileLauncher.launch(arrayOf("*/*")) },
                            onSyncPhonebook = {
                                contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
                            },
                            onExportVcf = { exportFileLauncher.launch("jio-dialer-contacts.vcf") },
                            onEditContact = {
                                editingContact = it
                                defaultNewFavorite = it.favorite
                                showContactDialog = true
                            },
                            onToggleFavorite = { viewModel.toggleFavorite(it) },
                            onCallContact = { viewModel.callContact(it) }
                        )

                        DialerTab.KEYPAD -> KeypadScreen(
                            contacts = contacts,
                            dialedNumber = dialedNumber,
                            onAppendChar = { viewModel.appendDialChar(it) },
                            onSetNumber = { viewModel.setDialedNumber(it) },
                            onBackspace = { viewModel.backspaceDialed() },
                            onClear = { viewModel.clearDialed() },
                            onCallDialed = { viewModel.callDialedNumber() },
                            onCallContact = { viewModel.callContact(it) }
                        )
                    }
                }
            }
        }

        // Full-Screen Native Active SIP Call Overlay
        activeCall?.let { callState ->
            CallOverlayScreen(
                call = callState,
                photoUri = contacts.firstOrNull {
                    PhoneFormat.last10Digits(it.phone) == PhoneFormat.last10Digits(callState.phone)
                }?.photoUri,
                onToggleMute = { viewModel.callManager.toggleMute() },
                onToggleSpeaker = { viewModel.callManager.toggleSpeaker() },
                onToggleHold = { viewModel.callManager.toggleHold() },
                onSendDtmf = { viewModel.callManager.sendDtmf(it) },
                onDialSimFallback = {
                    viewModel.callManager.endCall()
                    viewModel.callManager.dialViaNativeSim(callState.phone)
                },
                onEndCall = { viewModel.callManager.endCall() },
                onAnswer = { viewModel.callManager.answer() }
            )
        }
    }

    if (showContactDialog) {
        CreateEditContactDialog(
            initialContact = editingContact,
            defaultFavorite = defaultNewFavorite,
            onDismiss = { showContactDialog = false },
            onSave = { id, name, phone, fav, spam ->
                viewModel.upsertContact(id, name, phone, fav, spam)
            },
            onDelete = { id -> viewModel.deleteContact(id) }
        )
    }

    if (showFavoritePicker) {
        FavoritePickerDialog(
            contacts = contacts,
            onToggleFavorite = { viewModel.toggleFavorite(it) },
            onCreateNewFavorite = {
                editingContact = null
                defaultNewFavorite = true
                showContactDialog = true
            },
            onDismiss = { showFavoritePicker = false }
        )
    }
}

/** Asks for the settings that let calls ring while the app is closed, one at a time. */
private fun askToStayAwake(context: android.content.Context) {
    val app = android.net.Uri.parse("package:${context.packageName}")
    val power = context.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager
    val notifications = context.getSystemService(NotificationManager::class.java)
    runCatching {
        if (!power.isIgnoringBatteryOptimizations(context.packageName)) {
            context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app))
        } else if (Build.VERSION.SDK_INT >= 34 && !notifications.canUseFullScreenIntent()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, app))
        }
    }
}

private fun queryFileName(context: android.content.Context, uri: android.net.Uri): String? {
    var cursor: Cursor? = null
    return try {
        cursor = context.contentResolver.query(uri, null, null, null, null)
        if (cursor != null && cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) cursor.getString(idx) else uri.lastPathSegment
        } else {
            uri.lastPathSegment
        }
    } catch (_: Exception) {
        uri.lastPathSegment
    } finally {
        cursor?.close()
    }
}
