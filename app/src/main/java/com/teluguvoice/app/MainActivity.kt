package com.teluguvoice.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    TeluguVoiceScreen()
                }
            }
        }
    }
}

// Lets harmless commands run while the user has just finished speaking (no waiting for the final result).
private class FastCommandState {
    val handler = Handler(Looper.getMainLooper())
    var pending: Runnable? = null
    var executedEarly = false
    var lastPartialAt = 0L

    fun cancelPending() {
        pending?.let { handler.removeCallbacks(it) }
        pending = null
    }
}

@Composable
fun TeluguVoiceScreen() {
    val context = LocalContext.current

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var hasContactsPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var isListening by remember { mutableStateOf(false) }
    var preferOffline by remember { mutableStateOf(false) }
    var lastLatencyMs by remember { mutableStateOf<Long?>(null) }
    val fast = remember { FastCommandState() }

    // Cache apps / contacts / torch once so commands run instantly.
    LaunchedEffect(hasContactsPermission) {
        Thread { CommandHelper.warmUp(context, hasContactsPermission) }.start()
    }
    var statusText by remember { mutableStateOf("Matladataniki Mic button nokkandi") }
    var spokenText by remember { mutableStateOf("Commands: Torch on, 6 ki alarm pettu, Amma ki call cheyi, WhatsApp open cheyi, Song play cheyi") }

    var pendingCallContact by remember { mutableStateOf<ContactMatch?>(null) }
    var multipleContacts by remember { mutableStateOf<List<ContactMatch>>(emptyList()) }
    var askContactsConsentForName by remember { mutableStateOf<String?>(null) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        statusText = if (granted) {
            "Permission vachindi! Ippudu Mic button nokkandi."
        } else {
            "Mic permission lekapothe voice vinadam kudaradu."
        }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasContactsPermission = granted
        val queryName = askContactsConsentForName
        askContactsConsentForName = null
        if (granted && !queryName.isNullOrBlank()) {
            when (val res = CommandHelper.searchContactForCall(context, queryName)) {
                is CommandResult.ConfirmCall -> pendingCallContact = res.contact
                is CommandResult.MultipleContacts -> multipleContacts = res.matches
                is CommandResult.Error -> statusText = res.message
                else -> {}
            }
        } else if (!granted) {
            statusText = "Contacts permission lekapothe peru chusi call cheyadam kudaradu."
        }
    }

    val speechRecognizer = remember {
        SpeechRecognizer.createSpeechRecognizer(context)
    }

    fun handleSpokenCommand(text: String) {
        pendingCallContact = null
        multipleContacts = emptyList()
        askContactsConsentForName = null

        when (val result = CommandHelper.processCommand(context, text, hasContactsPermission)) {
            is CommandResult.Success -> statusText = result.message
            is CommandResult.Error -> statusText = result.message
            is CommandResult.NeedContactsPermission -> {
                askContactsConsentForName = result.queryName
                statusText = "Call cheyadaniki Contacts permission kavali."
            }
            is CommandResult.ConfirmCall -> {
                pendingCallContact = result.contact
                statusText = "${result.contact.name} ki call cheyyala?"
            }
            is CommandResult.MultipleContacts -> {
                multipleContacts = result.matches
                statusText = "Okati kante ekkuva contacts unnayi. Select cheyandi:"
            }
        }
    }

    DisposableEffect(Unit) {
        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                statusText = "Vintunnanu... Telugu lo matladandi"
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                isListening = false
                statusText = "Ardham chesukuntunnanu..."
            }

            override fun onError(error: Int) {
                isListening = false
                fast.cancelPending()
                statusText = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "Sarigga vinapadaledu. Malli try cheyandi."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Meeru emi matladaledu. Malli nokki matladandi."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission kavali."
                    12, 13 -> {
                        preferOffline = false
                        "Offline Telugu pack ledu. Settings > Google > Offline speech lo Telugu download cheyandi."
                    }
                    else -> "Chinni error vachindi (code: $error). Malli try cheyandi."
                }
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                fast.cancelPending()
                if (fast.executedEarly) {
                    fast.executedEarly = false
                    return
                }
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) {
                    val recognized = matches[0]
                    spokenText = recognized
                    if (fast.lastPartialAt > 0L) {
                        lastLatencyMs = SystemClock.elapsedRealtime() - fast.lastPartialAt
                    }
                    handleSpokenCommand(recognized)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!partial.isNullOrEmpty()) {
                    val p = partial[0]
                    spokenText = p
                    fast.lastPartialAt = SystemClock.elapsedRealtime()
                    fast.cancelPending()
                    if (CommandHelper.isFastSafe(p)) {
                        // Same text for 350 ms = user has finished the short command.
                        val task = Runnable {
                            if (!fast.executedEarly) {
                                fast.executedEarly = true
                                lastLatencyMs = SystemClock.elapsedRealtime() - fast.lastPartialAt
                                speechRecognizer.cancel()
                                isListening = false
                                handleSpokenCommand(p)
                            }
                        }
                        fast.pending = task
                        fast.handler.postDelayed(task, 350)
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        }

        speechRecognizer.setRecognitionListener(listener)

        onDispose {
            speechRecognizer.destroy()
        }
    }

    fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            statusText = "Ee phone lo Speech Recognition available ga ledu."
            return
        }
        fast.cancelPending()
        fast.executedEarly = false
        fast.lastPartialAt = 0L
        lastLatencyMs = null
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            // WEB_SEARCH model is tuned for short phrases like commands.
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "te-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // Stop waiting sooner after the user stops talking (the recognizer may ignore these on some phones).
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
        }
        speechRecognizer.startListening(intent)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "Telugu Voice",
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )

        if (!hasMicPermission) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Mic Permission Enduku Kavali?",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Meeru matladina Telugu matalni text ga marchadaniki maatrame Mic vadatamu. Mee voice ekkada store cheyyamu mariyu ye server ki pampamu.",
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                    ) {
                        Text("Sare, Permission Ivvandi")
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 16.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Text(
                        text = spokenText,
                        fontSize = 20.sp,
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // DPDP Consent Card for Contacts
                if (askContactsConsentForName != null) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Contacts Permission Enduku Kavali?",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Meeru cheppina peru tho phone number kanukkovadaniki maatrame Contacts chustamu. Mee contacts ekkada save/upload cheyyamu.",
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row {
                                OutlinedButton(onClick = { askContactsConsentForName = null }) {
                                    Text("Vaddu")
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Button(onClick = {
                                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                }) {
                                    Text("Permission Ivvandi")
                                }
                            }
                        }
                    }
                }

                // Single Contact Confirmation Card
                pendingCallContact?.let { contact ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "${contact.name} (${contact.phoneNumber}) ki call cheyyala?",
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row {
                                OutlinedButton(onClick = {
                                    pendingCallContact = null
                                    statusText = "Call cancel chesanu."
                                }) {
                                    Text("Vaddu")
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Button(onClick = {
                                    CommandHelper.dialNumber(context, contact.phoneNumber)
                                    pendingCallContact = null
                                }) {
                                    Text("Sare, Dial Cheyi")
                                }
                            }
                        }
                    }
                }

                // Multiple Contacts Selection Card (Never Guess)
                if (multipleContacts.isNotEmpty()) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Evariki call cheyalo select cheyandi:",
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            multipleContacts.forEach { contact ->
                                OutlinedButton(
                                    onClick = {
                                        multipleContacts = emptyList()
                                        pendingCallContact = contact
                                        statusText = "${contact.name} ki call cheyyala?"
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                ) {
                                    Text("${contact.name} - ${contact.phoneNumber}")
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = statusText,
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            lastLatencyMs?.let {
                Text(
                    text = "⚡ $it ms",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = "Offline mode (vegam)", fontSize = 14.sp)
                Spacer(modifier = Modifier.width(8.dp))
                Switch(checked = preferOffline, onCheckedChange = { preferOffline = it })
            }
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = {
                    if (!hasMicPermission) {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else if (isListening) {
                        speechRecognizer.stopListening()
                        isListening = false
                    } else {
                        startListening()
                    }
                },
                shape = CircleShape,
                modifier = Modifier.size(110.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isListening) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            ) {
                Text(
                    text = if (isListening) "Stop" else "🎤\nSpeak",
                    fontSize = 18.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
