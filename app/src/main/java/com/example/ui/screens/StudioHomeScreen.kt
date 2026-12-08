package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.apk.ApkMetadata
import com.example.apk.TranslationTargetLanguage
import com.example.ui.ApkStudioUiState
import com.example.ui.theme.HeroDarkBg
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.WarningAmber
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioHomeScreen(
    state: ApkStudioUiState,
    onPickApkClick: () -> Unit,
    onOpenInstalledAppsClick: () -> Unit,
    onLoadSampleClick: () -> Unit,
    onTargetLanguageChange: (TranslationTargetLanguage) -> Unit,
    onTranslateAllClick: () -> Unit,
    onCancelTranslationClick: () -> Unit,
    onOpenStringsClick: () -> Unit,
    onOpenExportClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Hero Localization Banner
            HeroStudioCard(
                isLoadingApk = state.isLoadingApk,
                onPickApkClick = onPickApkClick,
                onOpenInstalledAppsClick = onOpenInstalledAppsClick,
                onLoadSampleClick = onLoadSampleClick
            )

            // Loading Indicator
            AnimatedVisibility(visible = state.isLoadingApk) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Se analizează structura binară resources.arsc...",
                            style = MaterialTheme.typography.titleSmall
                        )
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            // Loaded APK Inspector & Translation Cockpit
            val metadata = state.metadata
            if (metadata != null) {
                ApkInspectorCard(metadata = metadata)

                TranslationCockpitCard(
                    state = state,
                    onTargetLanguageChange = onTargetLanguageChange,
                    onTranslateAllClick = onTranslateAllClick,
                    onCancelTranslationClick = onCancelTranslationClick,
                    onOpenStringsClick = onOpenStringsClick,
                    onOpenExportClick = onOpenExportClick
                )
            } else if (!state.isLoadingApk) {
                EmptyStudioHintCard()
            }
        }
    }
}

@Composable
private fun HeroStudioCard(
    isLoadingApk: Boolean,
    onPickApkClick: () -> Unit,
    onOpenInstalledAppsClick: () -> Unit,
    onLoadSampleClick: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(HeroDarkBg)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_translator_hero_1796741083141),
                contentDescription = "Ilustrație studio traducere APK din engleză în rusă",
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
                alpha = 0.55f
            )

            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                HeroDarkBg.copy(alpha = 0.35f),
                                HeroDarkBg.copy(alpha = 0.92f)
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    color = Color(0xFF3F37C9).copy(alpha = 0.85f),
                    shape = RoundedCornerShape(50)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Translate,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "EN → RU / RO • resources.arsc",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White
                        )
                    }
                }

                Text(
                    text = "Traduce aplicații APK în rusă sau română",
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White
                )

                Text(
                    text = "Extrage automat șirurile din APK, traduce în rusă sau română cu AI păstrând specificatorii (%s, %d), reconstruiește binar și semnează pachetul.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFCBD5E1)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onPickApkClick,
                        enabled = !isLoadingApk,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("pick_apk_button"),
                        contentPadding = PaddingValues(horizontal = 14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderOpen,
                            contentDescription = "Selectează fișier APK",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Selectează APK",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    FilledTonalButton(
                        onClick = onLoadSampleClick,
                        enabled = !isLoadingApk,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("load_sample_apk_button"),
                        contentPadding = PaddingValues(horizontal = 14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Science,
                            contentDescription = "Încarcă APK demonstrativ",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "APK Demo",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                OutlinedButton(
                    onClick = onOpenInstalledAppsClick,
                    enabled = !isLoadingApk,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color.White,
                        containerColor = Color.White.copy(alpha = 0.08f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("extract_installed_app_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Apps,
                        contentDescription = "Extrage APK din aplicație instalată",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Extrage APK din aplicație instalată",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApkInspectorCard(metadata: ApkMetadata) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("apk_inspector_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Android,
                        contentDescription = "Pictogramă APK",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(26.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = metadata.appLabel,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = metadata.packageName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (metadata.isSampleApk) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "DEMO",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                InfoBadge(label = "Versiune ${metadata.versionName} (${metadata.versionCode})")
                InfoBadge(label = "SDK ${metadata.minSdk}–${metadata.targetSdk}")
                InfoBadge(label = formatSize(metadata.fileSizeBytes))
                InfoBadge(label = "${metadata.translatableCount} șiruri EN")
                if (metadata.existingLocales.isNotEmpty()) {
                    InfoBadge(label = "Locale: ${metadata.existingLocales.take(4).joinToString(", ")}")
                }
            }

            if (metadata.isSplitBaseApk) {
                Surface(
                    color = WarningAmber.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = WarningAmber
                        )
                        Text(
                            text = "Atenție: acesta este doar base.apk dintr-un pachet Split AAB (Google Play) și nu se poate instala singur pe Android. Folosește un fișier .apk complet (universal).",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            val framework = metadata.detectedFramework
            if (framework != null) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        val note = when (framework) {
                            "React Native" -> "Framework detectat: React Native. O mare parte din interfață este în cod JavaScript / server (nu în resources.arsc), deci doar elementele Android native se traduc în rusă."
                            "Flutter" -> "Framework detectat: Flutter. Interfața este compilată în cod nativ Dart (libapp.so), nu în resources.arsc — traducerea va acoperi doar dialogurile și permisiunile Android."
                            else -> "Engine detectat: $framework. Textele afișate direct din engine sau de pe server nu se află în resources.arsc și nu pot fi traduse complet."
                        }
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoBadge(label: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun TranslationCockpitCard(
    state: ApkStudioUiState,
    onTargetLanguageChange: (TranslationTargetLanguage) -> Unit,
    onTranslateAllClick: () -> Unit,
    onCancelTranslationClick: () -> Unit,
    onOpenStringsClick: () -> Unit,
    onOpenExportClick: () -> Unit
) {
    val total = state.selectedCount.coerceAtLeast(1)
    val translated = state.translatedCount
    val progressFraction = (translated.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    val targetLang = state.targetLanguage

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Progres traducere EN → ${targetLang.code}",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "$translated / ${state.strings.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (translated == state.strings.size && state.strings.isNotEmpty()) {
                        VerifiedEmerald
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    fontWeight = FontWeight.Bold
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Alege limba țintă:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val languages = TranslationTargetLanguage.entries
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    languages.forEachIndexed { index, lang ->
                        SegmentedButton(
                            selected = targetLang == lang,
                            onClick = { onTargetLanguageChange(lang) },
                            enabled = !state.isTranslating,
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = languages.size),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("target_lang_${lang.code.lowercase()}")
                        ) {
                            Text(
                                text = "${lang.displayNameRo} (${lang.code})",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            LinearProgressIndicator(
                progress = { progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(50))
            )

            // Live Timer & ETA Card
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("translation_timer_card")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Timp scurs",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val displayElapsed = when {
                                state.isTranslating -> com.example.ai.ApkTranslationService.formatDuration(state.elapsedMillis)
                                state.lastCompletedDurationMillis != null -> com.example.ai.ApkTranslationService.formatDuration(state.lastCompletedDurationMillis)
                                else -> "00:00"
                            }
                            Text(
                                text = displayElapsed,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = if (state.isTranslating) "Timp estimat rămas" else "Durată estimată",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val etaString = when {
                                state.isTranslating && state.estimatedRemainingMillis != null ->
                                    "~${com.example.ai.ApkTranslationService.formatDuration(state.estimatedRemainingMillis)}"
                                state.pendingSelectedCount > 0 ->
                                    "~${com.example.ai.ApkTranslationService.formatDuration(state.estimatedTotalRemainingTextSeconds * 1000L)}"
                                else -> "Finalizat"
                            }
                            Text(
                                text = etaString,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Text(
                        text = if (state.isTranslating) {
                            "Serviciu activ (${state.translatedBatchProgress}/${state.totalBatchTarget}) • Continuă și cu ecranul blocat"
                        } else {
                            "Rulează în fundal (serviciu dedicat) — poți bloca ecranul în timpul traducerii."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.isTranslating) {
                            VerifiedEmerald
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            if (state.isTranslating) {
                Button(
                    onClick = onCancelTranslationClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("stop_translation_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Oprește traducerea"
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Oprește traducerea")
                }
            } else {
                Button(
                    onClick = onTranslateAllClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("translate_all_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Pornește traducerea ${targetLang.inLanguageRo}",
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        if (translated == 0) "Traduce ${targetLang.inLanguageRo} (EN → ${targetLang.code})"
                        else "Traduce șirurile rămase (${targetLang.code})"
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenStringsClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("open_strings_tab_button")
                ) {
                    Text("Revizuiește (${state.strings.size})")
                }

                FilledTonalButton(
                    onClick = onOpenExportClick,
                    enabled = translated > 0 && !state.isTranslating,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("open_export_tab_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Build,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Construiește APK")
                }
            }
        }
    }
}

@Composable
private fun EmptyStudioHintCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Cum funcționează",
                style = MaterialTheme.typography.titleMedium
            )
            StepRow(number = "1", text = "Selectezi orice fișier .apk sau încarci APK-ul demonstrativ.")
            StepRow(number = "2", text = "Aplicația extrage automat tabela binară resources.arsc cu cheile și textele în engleză.")
            StepRow(number = "3", text = "Gemini AI traduce fiecare șir în rusă, păstrând variabilele (%s, %d) și HTML-ul.")
            StepRow(number = "4", text = "Reconstruiești resources.arsc, semnezi criptografic APK-ul (v1+v2+v3) și îl salvezi.")
        }
    }
}

@Composable
private fun StepRow(number: String, text: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(8.dp)
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

fun formatSize(bytes: Long): String {
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}
