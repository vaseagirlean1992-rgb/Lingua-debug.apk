package com.example.ui.screens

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.apk.BuiltApkInfo
import com.example.ui.ApkStudioUiState
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.WarningAmber

@Composable
fun ExportBuildScreen(
    state: ApkStudioUiState,
    onBuildSignedApkClick: () -> Unit,
    onSaveApkClick: (String) -> Unit,
    onShareApkClick: (String) -> Unit,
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
                imageVector = Icons.Default.Build,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Niciun proiect APK activ",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Încarcă și traduce mai întâi un pachet APK din Studio.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onGoToStudio,
                modifier = Modifier.height(48.dp)
            ) {
                Text("Mergi la Studio")
            }
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Pregătire reconstrucție și semnare",
                        style = MaterialTheme.typography.titleLarge
                    )

                    SummaryMetricRow("Aplicație țintă", state.metadata.appLabel)
                    SummaryMetricRow("Pachet", state.metadata.packageName)
                    SummaryMetricRow(
                        "Șiruri traduse incluse",
                        "${state.strings.count { it.isTranslated && it.isSelectedForTranslation }} / ${state.strings.size}"
                    )
                    SummaryMetricRow(
                        "Semnătură criptografică",
                        "RSA 2048 • APK Scheme v1 + v2 + v3"
                    )

                    if (state.warningCount > 0) {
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
                                    text = "${state.warningCount} șiruri au avertismente la specificatorii de format (%s, %d). Le poți corecta în fila Șiruri.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }

                    Button(
                        onClick = onBuildSignedApkClick,
                        enabled = !state.isBuildingApk && !state.isTranslating && state.translatedCount > 0,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("build_signed_apk_button")
                    ) {
                        if (state.isBuildingApk) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("Se reconstruiește și se semnează APK-ul...")
                        } else {
                            Icon(Icons.Default.Build, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Construiește și semnează APK")
                        }
                    }
                }
            }

            val built = state.builtApkInfo
            if (built != null) {
                BuiltApkResultCard(
                    built = built,
                    packageName = state.metadata.packageName,
                    onSaveClick = { onSaveApkClick(built.outputFileName) },
                    onShareClick = { onShareApkClick(built.outputFilePath) }
                )
            }
        }
    }
}

@Composable
private fun BuiltApkResultCard(
    built: BuiltApkInfo,
    packageName: String,
    onSaveClick: () -> Unit,
    onShareClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("built_apk_result_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = "Semnat criptografic",
                    tint = VerifiedEmerald,
                    modifier = Modifier.size(28.dp)
                )
                Column {
                    Text(
                        text = "APK tradus și semnat cu succes",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = built.outputFileName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            SummaryMetricRow("Dimensiune fișier", formatSize(built.fileSizeBytes))
            SummaryMetricRow("Șiruri ${built.targetLanguage.inLanguageRo} injectate", "${built.translatedCount}")
            SummaryMetricRow("Scheme semnătură", built.signatureSchemes)

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "SHA-256",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = built.sha256Hex,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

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
                        text = "Important la instalare: dacă aplicația originală ($packageName) este deja instalată pe telefon, dezinstaleaz-o mai întâi. Android blochează instalarea peste ea deoarece APK-ul tradus are o semnătură diferită.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = onSaveClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("save_apk_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = "Salvează APK")
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Salvează")
                }

                OutlinedButton(
                    onClick = onShareClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("share_apk_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = "Distribuie APK")
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Distribuie")
                }
            }
        }
    }
}

@Composable
private fun SummaryMetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}
