package com.davide.videolibera.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Contrasto adattivo chiesto da Davide: controllo nero -> contorno
 * bianco, controllo bianco -> contorno nero; testo nero con bordo
 * sottile bianco e viceversa. Serve sopra sfondi animati (cerchi/
 * tech/PS2) e sopra il video, dove il solo colore del tema può
 * sparire contro una zona dello stesso tono.
 */

/** Colore di contorno opposto: bianco per colori scuri, nero per chiari. */
fun haloFor(color: Color): Color =
    if (color.luminance() < 0.5f) Color.White else Color.Black

/**
 * Testo con bordo sottile di colore opposto (stroke dietro il
 * riempimento): nero bordato bianco in tema chiaro, bianco bordato
 * nero in tema scuro, leggibile su qualsiasi sfondo.
 */
@Composable
fun HaloText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = MaterialTheme.colorScheme.onBackground,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    softWrap: Boolean = true,
) {
    val halo = haloFor(color).copy(alpha = 0.92f)
    val strokePx = with(LocalDensity.current) {
        (style.fontSize.toPx() * 0.20f).coerceIn(2f, 7f)
    }
    Box(modifier) {
        Text(
            text,
            style = style.copy(
                drawStyle = Stroke(
                    width = strokePx,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            ),
            color = halo,
            fontWeight = fontWeight,
            maxLines = maxLines,
            softWrap = softWrap,
        )
        Text(
            text,
            style = style,
            color = color,
            fontWeight = fontWeight,
            maxLines = maxLines,
            softWrap = softWrap,
        )
    }
}

/**
 * Pulsante icona circolare ad alto contrasto: in tema chiaro cerchio
 * nero, icona e contorno bianchi; in tema scuro cerchio bianco,
 * icona e contorno neri. Visibile sopra video e sfondi animati.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContrastIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 48.dp,
    iconSize: Dp = 26.dp,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
) {
    val control = MaterialTheme.colorScheme.onBackground
    val ink = haloFor(control)
    val alpha = if (enabled) 1f else 0.38f
    if (onLongClick != null) {
        // Variante pressione lunga (pannello rapido): stesso cerchio
        // ad alto contrasto, tocco invariato, azione accessibilita'
        // personalizzata oltre alla pressione lunga.
        Box(
            modifier
                .size(size)
                .clip(CircleShape)
                .background(control.copy(alpha = alpha), CircleShape)
                .border(1.5.dp, ink.copy(alpha = alpha), CircleShape)
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(
                            longClickLabel ?: "Pressione lunga") {
                            onLongClick(); true
                        })
                }
                .combinedClickable(
                    enabled = enabled,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onLongClickLabel = longClickLabel,
                ),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = contentDescription,
                tint = ink.copy(alpha = alpha),
                modifier = Modifier.size(iconSize),
            )
        }
        return
    }
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(control.copy(alpha = alpha), CircleShape)
            .border(1.5.dp, ink.copy(alpha = alpha), CircleShape),
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = ink.copy(alpha = alpha),
            modifier = Modifier.size(iconSize),
        )
    }
}

/** Chip/tab: selezionato pieno nero/bianco con contorno opposto,
 *  non selezionato su superficie quasi opaca con bordo evidente. */
@Composable
fun contrastChipColors(): SelectableChipColors {
    val fg = MaterialTheme.colorScheme.onBackground
    val ink = haloFor(fg)
    return FilterChipDefaults.filterChipColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        labelColor = MaterialTheme.colorScheme.onSurface,
        iconColor = MaterialTheme.colorScheme.onSurface,
        selectedContainerColor = fg,
        selectedLabelColor = ink,
        selectedLeadingIconColor = ink,
        disabledContainerColor =
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f),
        disabledLabelColor =
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
        disabledLeadingIconColor =
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
        disabledSelectedContainerColor = fg.copy(alpha = 0.45f),
    )
}

@Composable
fun contrastChipBorder(selected: Boolean): BorderStroke {
    val fg = MaterialTheme.colorScheme.onBackground
    return FilterChipDefaults.filterChipBorder(
        enabled = true,
        selected = selected,
        borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
        selectedBorderColor = haloFor(fg),
        disabledBorderColor =
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.30f),
        disabledSelectedBorderColor = haloFor(fg).copy(alpha = 0.45f),
        borderWidth = 1.dp,
        selectedBorderWidth = 1.5.dp,
    )
}

/** Slider: pollice e traccia attiva neri in chiaro, bianchi in
 *  scuro; traccia residua ben visibile su card e sfondi. */
@Composable
fun contrastSliderColors(): SliderColors {
    val fg = MaterialTheme.colorScheme.onBackground
    return SliderDefaults.colors(
        thumbColor = fg,
        activeTrackColor = fg,
        inactiveTrackColor =
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        activeTickColor = haloFor(fg),
        inactiveTickColor =
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
        disabledThumbColor = fg.copy(alpha = 0.38f),
        disabledActiveTrackColor = fg.copy(alpha = 0.38f),
        disabledInactiveTrackColor =
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f),
    )
}
