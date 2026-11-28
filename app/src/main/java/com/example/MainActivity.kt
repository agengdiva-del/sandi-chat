package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.audio.VoiceAudioEngine
import com.example.crypto.E2EECryptoManager
import com.example.data.ChatRepository
import com.example.ui.SandiChatViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.signOutUser
import com.example.ui.components.IncomingCallBanner
import com.example.ui.screens.CallsTabScreen
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.ChatsTabScreen
import com.example.ui.screens.SecurityTabScreen
import com.example.ui.screens.VoiceCallScreen
import com.example.ui.theme.EmeraldDeep
import com.example.ui.theme.MintGlow
import com.example.ui.theme.SandiChatTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

private const val ROUTE_HOME = "home"
private const val ROUTE_CHAT_DETAIL = "chat_detail/{chatId}/{peerId}"
private const val ROUTE_VOICE_CALL = "voice_call/{callId}"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SandiChatTheme {
                AppContent()
            }
        }
    }
}

@Composable
fun AppContent() {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(
            onAuthSuccess = { currentUser = Firebase.auth.currentUser }
        )
    } else {
        key(user.uid) {
            AuthenticatedSandiChatApp(currentUserId = user.uid)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthenticatedSandiChatApp(currentUserId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: SandiChatViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                val crypto = E2EECryptoManager(app)
                val repo = ChatRepository(db = db, cryptoManager = crypto)
                val audioEngine = VoiceAudioEngine(app)
                SandiChatViewModel(
                    repository = repo,
                    audioEngine = audioEngine,
                    currentUserId = currentUserId
                )
            }
        }
    )

    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val chatsState by viewModel.chatListState.collectAsStateWithLifecycle()
    val usersState by viewModel.discoverableUsersState.collectAsStateWithLifecycle()
    val callsState by viewModel.callsState.collectAsStateWithLifecycle()
    val privateUser by viewModel.privateUserState.collectAsStateWithLifecycle()
    val identityKey by viewModel.identityKey.collectAsStateWithLifecycle()
    val incomingCall by viewModel.incomingRingingCall.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()

    LaunchedEffect(statusBanner) {
        val msg = statusBanner
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusBanner()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = ROUTE_HOME,
            modifier = Modifier.fillMaxSize()
        ) {
            composable(ROUTE_HOME) {
                var selectedTab by rememberSaveable { mutableIntStateOf(0) }

                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val useRail = maxWidth >= 600.dp

                    Scaffold(
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        topBar = {
                            TopAppBar(
                                colors = TopAppBarDefaults.topAppBarColors(
                                    containerColor = EmeraldDeep,
                                    titleContentColor = Color.White
                                ),
                                title = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = stringResource(R.string.app_name),
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = "Terenkripsi ujung-ke-ujung",
                                            tint = MintGlow,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            )
                        },
                        bottomBar = {
                            if (!useRail) {
                                NavigationBar {
                                    NavigationBarItem(
                                        selected = selectedTab == 0,
                                        onClick = { selectedTab = 0 },
                                        icon = {
                                            Icon(
                                                if (selectedTab == 0) Icons.Filled.ChatBubble else Icons.Outlined.ChatBubbleOutline,
                                                contentDescription = null
                                            )
                                        },
                                        label = { Text(stringResource(R.string.nav_chats)) },
                                        modifier = Modifier.testTag("tab_chats")
                                    )
                                    NavigationBarItem(
                                        selected = selectedTab == 1,
                                        onClick = { selectedTab = 1 },
                                        icon = {
                                            Icon(
                                                if (selectedTab == 1) Icons.Filled.Call else Icons.Outlined.Call,
                                                contentDescription = null
                                            )
                                        },
                                        label = { Text(stringResource(R.string.nav_calls)) },
                                        modifier = Modifier.testTag("tab_calls")
                                    )
                                    NavigationBarItem(
                                        selected = selectedTab == 2,
                                        onClick = { selectedTab = 2 },
                                        icon = {
                                            Icon(
                                                if (selectedTab == 2) Icons.Filled.Shield else Icons.Outlined.Shield,
                                                contentDescription = null
                                            )
                                        },
                                        label = { Text(stringResource(R.string.nav_security)) },
                                        modifier = Modifier.testTag("tab_security")
                                    )
                                }
                            }
                        }
                    ) { innerPadding ->
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                        ) {
                            if (useRail) {
                                NavigationRail {
                                    NavigationRailItem(
                                        selected = selectedTab == 0,
                                        onClick = { selectedTab = 0 },
                                        icon = {
                                            Icon(
                                                if (selectedTab == 0) Icons.Filled.ChatBubble else Icons.Outlined.ChatBubbleOutline,
                                                contentDescription = null
                                            )
                                        },
                                        label = { Text(stringResource(R.string.nav_chats)) }
                                    )
                                    NavigationRailItem(
                                        selected = selectedTab == 1,
                                        onClick = { selectedTab = 1 },
                                        icon = {
                                            Icon(
                                                if (selectedTab == 1) Icons.Filled.Call else Icons.Outlined.Call,
                                                contentDescription = null
                                            )
                                        },
                                        label = { Text(stringResource(R.string.nav_calls)) }
                                    )
                                    NavigationRailItem(
                                        selected = selectedTab == 2,
                                        onClick = { selectedTab = 2 },
                                        icon = {
                                            Icon(
                                                if (selectedTab == 2) Icons.Filled.Shield else Icons.Outlined.Shield,
                                                contentDescription = null
                                            )
                                        },
                                        label = { Text(stringResource(R.string.nav_security)) }
                                    )
                                }
                            }

                            Box(modifier = Modifier.weight(1f)) {
                                when (selectedTab) {
                                    0 -> ChatsTabScreen(
                                        currentUserId = currentUserId,
                                        chatsState = chatsState,
                                        usersState = usersState,
                                        onOpenChat = { chatId, peerId ->
                                            navController.navigate("chat_detail/$chatId/$peerId")
                                        },
                                        onStartChatWithPeer = { peerId ->
                                            viewModel.startOrOpenChatWithPeer(peerId) { chatId, pId ->
                                                navController.navigate("chat_detail/$chatId/$pId")
                                            }
                                        }
                                    )
                                    1 -> CallsTabScreen(
                                        currentUserId = currentUserId,
                                        callsState = callsState,
                                        usersState = usersState,
                                        onStartVoiceCall = { peer ->
                                            viewModel.initiateVoiceCall(peer) { callId ->
                                                navController.navigate("voice_call/$callId")
                                            }
                                        }
                                    )
                                    else -> SecurityTabScreen(
                                        currentUserId = currentUserId,
                                        identityKey = identityKey,
                                        privateUser = privateUser,
                                        usersState = usersState,
                                        onUpdateProfile = { name, bio ->
                                            viewModel.updateProfile(name, bio)
                                        },
                                        onSignOut = {
                                            signOutUser(
                                                credentialManager = credentialManager,
                                                scope = scope,
                                                beforeFirebaseSignOut = { viewModel.prepareSignOut() }
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            composable(
                route = ROUTE_CHAT_DETAIL,
                arguments = listOf(
                    navArgument("chatId") { type = NavType.StringType },
                    navArgument("peerId") { type = NavType.StringType }
                )
            ) { backStackEntry ->
                val chatId = backStackEntry.arguments?.getString("chatId").orEmpty()
                val peerId = backStackEntry.arguments?.getString("peerId").orEmpty()
                ChatDetailScreen(
                    chatId = chatId,
                    peerId = peerId,
                    viewModel = viewModel,
                    onBack = { navController.popBackStack() },
                    onStartVoiceCall = { peer ->
                        viewModel.initiateVoiceCall(peer) { callId ->
                            navController.navigate("voice_call/$callId")
                        }
                    }
                )
            }

            composable(
                route = ROUTE_VOICE_CALL,
                arguments = listOf(
                    navArgument("callId") { type = NavType.StringType }
                )
            ) { backStackEntry ->
                val callId = backStackEntry.arguments?.getString("callId").orEmpty()
                VoiceCallScreen(
                    callId = callId,
                    viewModel = viewModel,
                    onCallClosed = { navController.popBackStack() }
                )
            }
        }

        // Global Incoming Call Banner Overlay
        val ringing = incomingCall
        val currentRoute = navController.currentBackStackEntry?.destination?.route
        if (ringing != null && currentRoute != ROUTE_VOICE_CALL) {
            Box(modifier = Modifier.align(Alignment.TopCenter)) {
                IncomingCallBanner(
                    call = ringing,
                    onAccept = {
                        viewModel.answerIncomingCall(ringing.id) {
                            navController.navigate("voice_call/${ringing.id}")
                        }
                    },
                    onDecline = {
                        viewModel.declineIncomingCall(ringing.id)
                    }
                )
            }
        }
    }
}
