package com.pockettavern.app.ui.screens.imagestudio

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageStudioScreen(
    onBack: () -> Unit,
    viewModel: ImageStudioViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Image Studio") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.primary
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scroll)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = state.prompt,
                onValueChange = viewModel::updatePrompt,
                label = { Text("Prompt") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                enabled = !state.isGenerating
            )

            OutlinedTextField(
                value = state.negativePrompt,
                onValueChange = viewModel::updateNegative,
                label = { Text("Negative prompt") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                enabled = !state.isGenerating
            )

            Text("Prompt modes", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = state.useBaeIdentity, onCheckedChange = viewModel::setUseBaeIdentity, enabled = !state.isGenerating)
                Text("Include Bae appearance description")
            }
            Text("Character reference conditioning", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = state.selectedProfileId == null, onClick = { viewModel.selectProfile(null) }, enabled = !state.isGenerating)
                Text("No reference photos")
            }
            state.profiles.forEach { profile ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = state.selectedProfileId == profile.characterId, onClick = { viewModel.selectProfile(profile.characterId) },
                        enabled = !state.isGenerating && profile.references.isNotEmpty())
                    Text(profile.displayName + " (" + profile.references.size + " photos)")
                }
            }
            TextButton(onClick = viewModel::refreshProfiles, enabled = !state.isGenerating) { Text("Refresh profiles") }
            Text("Manage profiles in Image Generation settings. Selecting a profile sends its first three reference photos to your configured ComfyUI server, which retains uploaded inputs. Requires SDXL and IP-Adapter Plus; no Z-Image support yet.", style = MaterialTheme.typography.bodySmall)
            Text("Chat scene memory is not available in Studio yet.", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = state.saveToGallery, onCheckedChange = viewModel::setSaveToGallery, enabled = !state.isGenerating)
                Text("Automatically save to private Studio gallery")
            }

            Text("Advanced", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.width.toString(),
                    onValueChange = { it.toIntOrNull()?.let(viewModel::setWidth) },
                    label = { Text("Width") },
                    modifier = Modifier.weight(1f),
                    enabled = !state.isGenerating
                )
                OutlinedTextField(
                    value = state.height.toString(),
                    onValueChange = { it.toIntOrNull()?.let(viewModel::setHeight) },
                    label = { Text("Height") },
                    modifier = Modifier.weight(1f),
                    enabled = !state.isGenerating
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.steps.toString(),
                    onValueChange = { it.toIntOrNull()?.let(viewModel::setSteps) },
                    label = { Text("Steps") },
                    modifier = Modifier.weight(1f),
                    enabled = !state.isGenerating
                )
                OutlinedTextField(
                    value = state.cfg.toString(),
                    onValueChange = { it.toFloatOrNull()?.let(viewModel::setCfg) },
                    label = { Text("CFG") },
                    modifier = Modifier.weight(1f),
                    enabled = !state.isGenerating
                )
            }
            OutlinedTextField(
                value = state.sampler,
                onValueChange = viewModel::setSampler,
                label = { Text("Sampler") },
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.isGenerating
            )
            OutlinedTextField(
                value = if (state.seed < 0) "-1 (random)" else state.seed.toString(),
                onValueChange = { raw ->
                    val cleaned = raw.filter { it.isDigit() || it == '-' }
                    cleaned.toIntOrNull()?.let(viewModel::setSeed)
                },
                label = { Text("Seed") },
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.isGenerating
            )

            Button(
                onClick = viewModel::generate,
                enabled = !state.isGenerating && state.prompt.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (state.isGenerating) "Generating…" else "Generate")
            }

            if (state.generatedImageBase64 != null) {
                OutlinedButton(
                    onClick = viewModel::regenerate,
                    enabled = !state.isGenerating,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Regenerate")
                }
            }

            if (state.isGenerating) {
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(state.statusMessage ?: "Working…", style = MaterialTheme.typography.bodySmall)
            }

            state.errorMessage?.let { msg ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(
                        text = msg,
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            if (!state.isGenerating) {
                state.statusMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }

            state.generatedImageBase64?.let { b64 ->
                val bitmap = remember(b64) {
                    try {
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                    } catch (_: Exception) {
                        null
                    }
                }
                bitmap?.let {
                    Image(
                        bitmap = it,
                        contentDescription = "Generated image",
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(it.width.toFloat() / it.height.toFloat().coerceAtLeast(1f))
                    )
                }
                OutlinedButton(onClick = viewModel::saveCurrentImage, enabled = !state.isGenerating, modifier = Modifier.fillMaxWidth()) {
                    Text("Save to Studio gallery")
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Pending image jobs (${state.pendingJobs.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = viewModel::refreshPendingJobs, enabled = !state.isGenerating) { Text("Refresh") }
            }
            if (state.pendingJobs.isEmpty()) {
                Text("No interrupted jobs found.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("Recover the original server result without submitting a new prompt. Recovered images are saved privately here, not inserted into chat.", style = MaterialTheme.typography.bodySmall)
                state.pendingJobs.forEach { job ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(job.submittedAt)) + "\n" + job.promptId.take(12), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { viewModel.recoverJob(job) }, enabled = !state.isGenerating) { Text("Recover") }
                    }
                }
            }

            Text("Studio gallery (${state.savedImages.size})", style = MaterialTheme.typography.titleMedium)
            var selectedPath by remember { mutableStateOf<String?>(null) }
            var deletePath by remember { mutableStateOf<String?>(null) }
            state.savedImages.forEach { path ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { selectedPath = path }, modifier = Modifier.weight(1f)) {
                        Text(java.io.File(path).name, maxLines = 1)
                    }
                    TextButton(onClick = { deletePath = path }) { Text("Delete") }
                }
            }
            selectedPath?.let { path ->
                val preview = remember(path) {
                    BitmapFactory.decodeFile(path)?.asImageBitmap()
                }
                AlertDialog(onDismissRequest = { selectedPath = null },
                    title = { Text("Saved image") },
                    text = { if (preview != null) Image(preview, contentDescription = "Saved image", modifier = Modifier.fillMaxWidth()) else Text("Image unavailable") },
                    confirmButton = { TextButton(onClick = { selectedPath = null }) { Text("Close") } })
            }
            deletePath?.let { path ->
                AlertDialog(onDismissRequest = { deletePath = null },
                    title = { Text("Delete saved image?") },
                    text = { Text("This removes the local Studio copy.") },
                    confirmButton = { TextButton(onClick = { viewModel.deleteSavedImage(path); deletePath = null }) { Text("Delete") } },
                    dismissButton = { TextButton(onClick = { deletePath = null }) { Text("Cancel") } })
            }
        }
    }
}
