package it.brm4t.desktopmode.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Pezzi comuni delle impostazioni sul monitor (Impostazioni e Funzioni avanzate). Prima ogni file aveva i
 * suoi (Chip, Choice, Button, Section, FlowSection) quasi identici: cambiarne l'aspetto voleva dire
 * ricordarsi di tutti.
 */

private val ChipOn: Color get() = it.brm4t.desktopmode.ui.theme.Fdc.accentFill
private val ChipOff = Color(0xFF2E3138)
private val ChipDisabledText = Color(0xFF7A7F88)

/** Scelta a pillola: accesa col colore d'accento. Un pulsante d'azione è una pillola con [selected] = true. */
@Composable
internal fun SettingsChip(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        label,
        color = if (enabled) Color.White else ChipDisabledText,
        fontSize = 13.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected && enabled) ChipOn else ChipOff)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** Pulsante d'azione: sempre col colore d'accento, grigio se non disponibile. */
@Composable
internal fun SettingsAction(label: String, enabled: Boolean = true, onClick: () -> Unit) =
    SettingsChip(label, selected = true, enabled = enabled, onClick = onClick)

/** Titolo e scelte; le scelte vanno a capo nelle finestre strette (telefono, finestra affiancata). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsSection(title: String, chips: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        SettingsChipRow(chips)
        Spacer(Modifier.height(2.dp))
    }
}

/** Come [SettingsSection] ma col titolo minore, per le scelte dentro una scheda. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsSubsection(title: String, chips: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = Color(0xFFD5D8DE), fontSize = 13.sp)
        SettingsChipRow(chips)
    }
}

/** Pillole affiancate che vanno a capo. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsChipRow(chips: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { chips() }
}
