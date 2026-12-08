package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.apk.ApkStringEntry
import com.example.ui.ApkStudioUiState
import com.example.ui.StringFilter
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.WarningAmber

@Composable
fun StringEditorScreen(
    state: ApkStudioUiState,
    onSearchChange: (String) -> Unit,
    onFilterChange: (StringFilter) -> Unit,
    onToggleSelect: (Int) -> Unit,
    onSelectAllChange: (Boolean) -> Unit,
    onEditEntry: (ApkStringEntry) -> Unit,
    onDismissEditor: () -> Unit,
    onSaveManualEdit: (Int, String) -> Unit,
    onRetranslateSingle: (Int) -> Unit,
    onGoToStudio: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (state.metadata == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.Translate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Încarcă un APK din fila Studio",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "După încărcare, vei putea inspecta, filtra și edita fiecare șir tradus.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onGoToStudio,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("go_to_studio_from_strings")
            ) {
                Text("Mergi la Studio")
            }
        }
        return
    }

    val filtered = state.filteredStrings

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = onSearchChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_strings_input"),
                placeholder = { Text("Caută după cheie sau text EN / ${state.targetLanguage.code}...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Caută") },
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "Șterge căutarea")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = state.filterMode == StringFilter.ALL,
                    onClick = { onFilterChange(StringFilter.ALL) },
                    label = { Text("Toate (${state.strings.size})") },
                    modifier = Modifier.testTag("filter_all_chip")
                )
                FilterChip(
                    selected = state.filterMode == StringFilter.PENDING,
                    onClick = { onFilterChange(StringFilter.PENDING) },
                    label = { Text("Netraduse (${state.strings.count { !it.isTranslated }})") },
                    modifier = Modifier.testTag("filter_pending_chip")
                )
                FilterChip(
                    selected = state.filterMode == StringFilter.TRANSLATED,
                    onClick = { onFilterChange(StringFilter.TRANSLATED) },
                    label = { Text("Traduse (${state.translatedCount})") },
                    modifier = Modifier.testTag("filter_translated_chip")
                )
                FilterChip(
                    selected = state.filterMode == StringFilter.EDITED,
                    onClick = { onFilterChange(StringFilter.EDITED) },
                    label = { Text("Editate (${state.strings.count { it.isEditedManually }})") },
                    modifier = Modifier.testTag("filter_edited_chip")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Afișate: ${filtered.size} • Selectate: ${state.selectedCount}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { onSelectAllChange(true) }) {
                        Text("Selectează tot")
                    }
                    TextButton(onClick = { onSelectAllChange(false) }) {
                        Text("Deselectează")
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(filtered, key = { it.poolIndex }) { entry ->
                StringEntryCard(
                    entry = entry,
                    targetCode = state.targetLanguage.code,
                    isTranslatingThis = state.translatingSinglePoolIndex == entry.poolIndex,
                    onToggleSelect = { onToggleSelect(entry.poolIndex) },
                    onClick = { onEditEntry(entry) }
                )
            }
        }
    }

    val editing = state.editingEntry
    if (editing != null) {
        EditTranslationDialog(
            entry = editing,
            targetLanguageName = state.targetLanguage.displayNameRo,
            isTranslatingThis = state.translatingSinglePoolIndex == editing.poolIndex,
            onDismiss = onDismissEditor,
            onSave = { newText -> onSaveManualEdit(editing.poolIndex, newText) },
            onRetranslate = { onRetranslateSingle(editing.poolIndex) }
        )
    }
}

@Composable
private fun StringEntryCard(
    entry: ApkStringEntry,
    targetCode: String,
    isTranslatingThis: Boolean,
    onToggleSelect: () -> Unit,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("string_card_${entry.poolIndex}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = entry.isSelectedForTranslation,
                    onCheckedChange = { onToggleSelect() },
                    modifier = Modifier.testTag("string_checkbox_${entry.poolIndex}")
                )

                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = entry.keyName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = entry.typeName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                when {
                    isTranslatingThis -> CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    entry.hasPlaceholderWarning -> Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Atenție specificatori format",
                        tint = WarningAmber,
                        modifier = Modifier.size(20.dp)
                    )
                    entry.isTranslated -> Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Tradus",
                        tint = VerifiedEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.padding(start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "EN: ${entry.originalText}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (entry.isTranslated) {
                            "$targetCode: ${entry.translatedText}"
                        } else {
                            "$targetCode: (netradus — atinge pentru editare)"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (entry.isTranslated) FontWeight.Medium else FontWeight.Normal,
                        color = if (entry.isTranslated) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.outline
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "Editează",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }

                if (entry.hasPlaceholderWarning) {
                    Text(
                        text = "Verifică specificatorii (%s, %d) să corespundă cu originalul.",
                        style = MaterialTheme.typography.bodySmall,
                        color = WarningAmber
                    )
                }
            }
        }
    }
}

@Composable
private fun EditTranslationDialog(
    entry: ApkStringEntry,
    targetLanguageName: String,
    isTranslatingThis: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onRetranslate: () -> Unit
) {
    var draftText by remember(entry.poolIndex, entry.translatedText) {
        mutableStateOf(entry.translatedText.orEmpty())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    text = "Editează traducerea",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = entry.keyName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Engleză (original)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = entry.originalText,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    label = { Text("$targetLanguageName (traducere)") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_russian_input"),
                    minLines = 2,
                    maxLines = 5
                )

                OutlinedButton(
                    onClick = onRetranslate,
                    enabled = !isTranslatingThis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("retranslate_single_button")
                ) {
                    if (isTranslatingThis) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Se traduce...")
                    } else {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Traduce automat cu Gemini AI")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(draftText) },
                modifier = Modifier.testTag("save_manual_translation_button")
            ) {
                Text("Salvează")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Anulează")
            }
        }
    )
}
