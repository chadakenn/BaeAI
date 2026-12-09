package com.pockettavern.app.ui.screens.identity

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.pockettavern.app.data.repository.IdentityRepository
import com.pockettavern.app.domain.model.IdentityProfile
import com.pockettavern.app.domain.model.ReferenceKind
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject

data class IdentityPanelState(
    val profiles: List<IdentityProfile> = emptyList(),
    val selectedId: String? = null,
    val busy: Boolean = false,
    val error: String? = null
)

@HiltViewModel
class IdentityProfilesViewModel @Inject constructor(
    private val repository: IdentityRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {
    private val _state = MutableStateFlow(IdentityPanelState())
    val state = _state.asStateFlow()

    init { perform { null } }

    private fun perform(action: suspend () -> String?) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val (selected, profiles) = withContext(Dispatchers.IO) {
                    action() to repository.listProfiles()
                }
                _state.update { old ->
                    val id = selected ?: old.selectedId
                    old.copy(profiles = profiles, selectedId = profiles.firstOrNull { it.characterId == id }?.characterId
                        ?: profiles.firstOrNull()?.characterId)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _state.update { it.copy(error = e.message ?: "Profile operation failed") } }
            finally { _state.update { it.copy(busy = false) } }
        }
    }

    fun select(id: String) { if (!_state.value.busy) _state.update { it.copy(selectedId = id) } }
    fun create(name: String) = perform { repository.createProfile(name).characterId }
    fun delete(id: String) = perform { repository.deleteProfile(id); null }
    fun remove(id: String, ref: String) = perform { repository.removeReference(id, ref); id }
    fun appearance(id: String, value: String) = perform {
        val profile = requireNotNull(repository.getProfile(id))
        repository.saveProfile(profile.copy(appearance = value.trim()))
        id
    }
    fun importImage(id: String, kind: ReferenceKind, uri: Uri) = perform {
        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)) {
            "Unable to open selected image"
        }.use { input ->
            val buffer = ByteArray(8192)
            val out = ByteArrayOutputStream()
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size() + n <= 8 * 1024 * 1024) { "Reference exceeds 8 MB" }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        repository.storeReferenceImage(id, kind, bytes)
        id
    }
}

@Composable
fun IdentityProfilesPanel(viewModel: IdentityProfilesViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selected = state.profiles.firstOrNull { it.characterId == state.selectedId }
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(ReferenceKind.FACE) }
    var importTarget by remember { mutableStateOf<Pair<String, ReferenceKind>?>(null) }
    var deleteTarget by remember { mutableStateOf<String?>(null) }
    var appearance by remember(selected?.characterId, selected?.appearance) { mutableStateOf(selected?.appearance.orEmpty()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = importTarget
        importTarget = null
        if (uri != null && target != null) viewModel.importImage(target.first, target.second, uri)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Character reference profiles", style = MaterialTheme.typography.titleLarge)
        Text("Private local reference library. Saving a profile does not enable identity conditioning yet.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(value = name, onValueChange = { name = it.take(100) }, label = { Text("New profile name") },
            enabled = !state.busy, modifier = Modifier.fillMaxWidth())
        Button(onClick = { viewModel.create(name); name = "" }, enabled = !state.busy && name.isNotBlank()) { Text("Create profile") }
        state.profiles.forEach { profile ->
            Row(modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { viewModel.select(profile.characterId) }, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                    Text((if (profile.characterId == state.selectedId) "✓ " else "") + profile.displayName)
                }
                TextButton(onClick = { deleteTarget = profile.characterId }, enabled = !state.busy) { Text("Delete") }
            }
        }
        if (selected != null) {
            OutlinedTextField(value = appearance, onValueChange = { appearance = it.take(4000) }, label = { Text("Appearance notes") },
                enabled = !state.busy, modifier = Modifier.fillMaxWidth(), minLines = 2)
            OutlinedButton(onClick = { viewModel.appearance(selected.characterId, appearance) }, enabled = !state.busy) { Text("Save appearance") }
            Text("Reference category")
            ReferenceKind.entries.forEach { option ->
                Row {
                    RadioButton(selected = kind == option, onClick = { kind = option }, enabled = !state.busy)
                    Text(when (option) { ReferenceKind.FACE -> "Face"; ReferenceKind.FULL_BODY -> "Full body"; ReferenceKind.FEATURE -> "Distinguishing feature" })
                }
            }
            Button(onClick = {
                importTarget = selected.characterId to kind
                picker.launch("image/*")
            }, enabled = !state.busy && selected.references.size < 8) { Text("Import reference photo") }
            selected.references.forEachIndexed { index, ref ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text("${index + 1}. ${ref.kind.name.lowercase().replace('_', ' ')}", modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.remove(selected.characterId, ref.id) }, enabled = !state.busy) { Text("Remove") }
                }
            }
        }
        if (state.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    deleteTarget?.let { id ->
        AlertDialog(onDismissRequest = { deleteTarget = null }, title = { Text("Delete profile?") },
            text = { Text("This deletes the profile and its local reference photos.") },
            confirmButton = { TextButton(onClick = { viewModel.delete(id); deleteTarget = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } })
    }
}
