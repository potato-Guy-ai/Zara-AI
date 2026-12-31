package com.zara.assistant.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.zara.assistant.knowledge.KnowledgeBase
import com.zara.assistant.memory.MemoryManager
import com.zara.assistant.permissions.PermissionManager
import com.zara.assistant.services.ZaraForegroundService
import com.zara.assistant.tasks.TaskRepository
import com.zara.assistant.tasks.TaskVaultSync
import com.zara.assistant.ui.theme.ZaraTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: AssistantViewModel by viewModels()

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { vm.onPermissionsResult() }

    /**
     * SAF vault picker: lets the user select their real Obsidian vault folder.
     * Persists the read+write grant so the mirror can use it across restarts,
     * stores the tree URI, then re-mirrors every existing task into the vault.
     */
    private val vaultTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: Exception) {
            // Non-persistable provider — the session grant still works.
        }
        val memory = MemoryManager(applicationContext)
        lifecycleScope.launch {
            try {
                // Await the config write so the re-mirror can't race it.
                TaskVaultSync.persistVaultTreeUri(memory, uri)
                val repo = TaskRepository(memory)
                repo.getAll().forEach { TaskVaultSync.upsert(memory, it) }
            } catch (e: Exception) {
                // Best-effort mirror — log and move on.
            }
        }
    }

    /**
     * Phase D/E — SAF knowledge-folder picker (opt-in, read-only).
     *
     * The user selects an Obsidian folder that Zara may READ as reference
     * material. It is stored SEPARATELY from the task vault (KEY_KNOWLEDGE_URI),
     * so the write-only task mirror is never affected. After persisting the
     * grant + URI we refresh KnowledgeBase's in-memory cache so the folder is
     * loaded once and served for eligible Q&A questions.
     */
    private val knowledgeTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            // Non-persistable provider — the session grant still works for reads.
        }
        val memory = MemoryManager(applicationContext)
        lifecycleScope.launch {
            try {
                TaskVaultSync.persistKnowledgeTreeUri(memory, uri)
                KnowledgeBase.refresh(memory)
            } catch (e: Exception) {
                // Best-effort — knowledge stays disabled until a folder is usable.
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (PermissionManager.has(
                this,
                android.Manifest.permission.RECORD_AUDIO
            )
        ) {
            startZaraService()
        } else {
            permLauncher.launch(PermissionManager.missing(this))
        }

        setContent {
            ZaraTheme {
                ZaraScreen(
                    vm = vm,
                    onPickVault = { vaultTreeLauncher.launch(null) },
                    onPickKnowledge = { knowledgeTreeLauncher.launch(null) }
                )
            }
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (PermissionManager.has(
                this,
                android.Manifest.permission.RECORD_AUDIO
            )
        ) {
            startZaraService()
        }
    }

    private fun startZaraService() {
        startForegroundService(
            Intent(this, ZaraForegroundService::class.java)
        )
    }
}

@Composable
fun ZaraScreen(
    vm: AssistantViewModel,
    onPickVault: () -> Unit,
    onPickKnowledge: () -> Unit
) {
    val messages by vm.messages.collectAsState()
    val isListening by vm.isListening.collectAsState()
    // Layer 6.5G Phase 2 — live transcript
    val transcript by vm.transcript.collectAsState()
    val listState = rememberLazyListState()
    var inputText by remember { mutableStateOf("") }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Zara",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 22.sp,
                modifier = Modifier.padding(16.dp)
            )
            IconButton(
                onClick = onPickKnowledge,
                modifier = Modifier.padding(end = 4.dp)
            ) {
                Icon(
                    Icons.Default.MenuBook,
                    contentDescription = "Set Obsidian knowledge folder",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(
                onClick = onPickVault,
                modifier = Modifier.padding(end = 8.dp)
            ) {
                Icon(
                    Icons.Default.Settings,
                    contentDescription = "Set Obsidian vault",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages) { msg -> MessageBubble(msg) }
        }

        if (isListening) {
            Text(
                "Listening...",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }

        // Layer 6.5G Phase 2 — live transcript display
        if (transcript.isNotBlank()) {
            Text(
                text = transcript,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Type a command...", color = Color.Gray) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    if (inputText.isNotBlank()) { vm.processText(inputText); inputText = "" }
                }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                ),
                shape = RoundedCornerShape(24.dp)
            )
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = {
                if (inputText.isNotBlank()) { vm.processText(inputText); inputText = "" }
            }) {
                Icon(Icons.Default.Send, contentDescription = "Send",
                    tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(onClick = { vm.startVoice() }) {
                Icon(
                    Icons.Default.Mic,
                    contentDescription = "Voice",
                    tint = if (isListening) MaterialTheme.colorScheme.primary else Color.Gray
                )
            }
        }
    }
}

@Composable
fun MessageBubble(msg: ChatMessage) {
    val isUser = msg.role == MessageRole.USER
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Box(
            modifier = Modifier
                .background(
                    if (isUser) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surface,
                    RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .widthIn(max = 280.dp)
        ) {
            Text(
                msg.text,
                color = if (isUser) Color.White else MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp
            )
        }
    }
}
