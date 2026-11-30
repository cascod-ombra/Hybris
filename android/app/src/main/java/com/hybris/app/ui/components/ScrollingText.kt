package com.hybris.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Testo su una riga che, se non ci sta, scorre dopo una pausa così si legge tutto.
 * Se ci sta resta fermo (nessuna animazione). Lo scorrimento sposta solo il disegno:
 * niente ricomposizioni.
 *
 * [forever] per il brano in riproduzione (player, mini player); nelle liste bastano
 * pochi passaggi, così una lista piena di titoli lunghi non ridisegna lo schermo
 * all'infinito.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.scrollIfLong(forever: Boolean = false): Modifier = basicMarquee(
    iterations = if (forever) Int.MAX_VALUE else 3,
    initialDelayMillis = 1_500,
    repeatDelayMillis = 2_000,
    spacing = MarqueeSpacing(32.dp),
    velocity = 30.dp,
)
