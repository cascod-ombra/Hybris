package com.hybris.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Icone dell'app: un solo set, su griglia 24 con linea arrotondata da 1,8. Quelle comuni vengono da SumikaIcons
 * (Sumika, Apache-2.0), quelle musicali sono disegnate nello stesso stile. Le versioni piene segnano ciò che è
 * attivo (scheda aperta, preferito) e i comandi di riproduzione. Il logo di Hybris sta in HybrisBrand.
 */
object HybrisIcons {
    // Schede in basso
    val Home: ImageVector by lazy {
        icon(
            "Home",
            shape = "M4.5 10.9L12 4.3L19.5 10.9V18A1.8 1.8 0 0 1 17.7 19.8H6.3A1.8 1.8 0 0 1 4.5 18Z",
            lines = "M9.8 19.8V14.6H14.2V19.8",
        )
    }

    val HomeSolid: ImageVector by lazy {
        icon(
            "HomeSolid",
            shape = "M10.8 3.5A1.9 1.9 0 0 1 13.2 3.5L19.7 9A2 2 0 0 1 20.4 10.5V18A2.7 2.7 0 0 1 17.7 20.7H15.1V14.9A1 1 0 0 0 14.1 13.9H9.9A1 1 0 0 0 8.9 14.9V20.7H6.3A2.7 2.7 0 0 1 3.6 18V10.5A2 2 0 0 1 4.3 9Z",
            solid = true,
            outlined = false,
        )
    }

    val Search: ImageVector by lazy {
        icon(
            "Search",
            shape = "M4.2 10.6A6.4 6.4 0 1 0 17.0 10.6A6.4 6.4 0 1 0 4.2 10.6Z",
            lines = "M15.4 15.4L20 20",
        )
    }

    val SearchSolid: ImageVector by lazy {
        icon(
            "SearchSolid",
            shape = "M4.2 10.6A6.4 6.4 0 1 0 17.0 10.6A6.4 6.4 0 1 0 4.2 10.6Z",
            lines = "M15.4 15.4L20 20",
            width = 2.8f,
        )
    }

    val Cup: ImageVector by lazy {
        icon(
            "Cup",
            shape = "M4.2 8.6H16.4V14.6A4.6 4.6 0 0 1 11.8 19.2H8.8A4.6 4.6 0 0 1 4.2 14.6Z",
            lines = "M16.4 10H17.8A2.4 2.4 0 0 1 17.8 14.8H16.4M8.2 3.8V5.4M12.4 3.8V5.4",
        )
    }

    val Library: ImageVector by lazy {
        icon(
            "Library",
            shape = "M4.7 4.6H6.9A1.1 1.1 0 0 1 8.0 5.7V18.5A1.1 1.1 0 0 1 6.9 19.6H4.7A1.1 1.1 0 0 1 3.6 18.5V5.7A1.1 1.1 0 0 1 4.7 4.6ZM9.1 7.4H11.3A1.1 1.1 0 0 1 12.4 8.5V18.5A1.1 1.1 0 0 1 11.3 19.6H9.1A1.1 1.1 0 0 1 8 18.5V8.5A1.1 1.1 0 0 1 9.1 7.4ZM13.9 7.2L17.2 6.3A.9 .9 0 0 1 18.3 6.9L21 17.4A.9 .9 0 0 1 20.4 18.5L17.3 19.3A.9 .9 0 0 1 16.2 18.7L13.4 8.3A.9 .9 0 0 1 13.9 7.2Z",
        )
    }

    val LibrarySolid: ImageVector by lazy {
        icon(
            "LibrarySolid",
            shape = "M4.3 4H6.3A1.3 1.3 0 0 1 7.6 5.3V18.7A1.3 1.3 0 0 1 6.3 20H4.3A1.3 1.3 0 0 1 3 18.7V5.3A1.3 1.3 0 0 1 4.3 4ZM10.3 7H12.3A1.3 1.3 0 0 1 13.6 8.3V18.7A1.3 1.3 0 0 1 12.3 20H10.3A1.3 1.3 0 0 1 9 18.7V8.3A1.3 1.3 0 0 1 10.3 7ZM14.9 7.3L17.4 6.6A1.3 1.3 0 0 1 19 7.5L21.6 17.2A1.3 1.3 0 0 1 20.7 18.8L18.2 19.5A1.3 1.3 0 0 1 16.6 18.6L14 8.9A1.3 1.3 0 0 1 14.9 7.3Z",
            solid = true,
            outlined = false,
        )
    }

    val Settings: ImageVector by lazy {
        icon(
            "Settings",
            shape = "M9.06 6.08Q9.71 5.70 9.80 4.81L9.90 3.81Q9.99 2.92 11.28 2.92L12.72 2.92Q14.01 2.92 14.10 3.81L14.20 4.81Q14.29 5.70 14.94 6.08L15.66 6.50Q16.31 6.87 17.12 6.50L18.04 6.09Q18.86 5.72 19.50 6.83L20.23 8.09Q20.87 9.20 20.14 9.73L19.33 10.31Q18.60 10.84 18.60 11.58L18.60 12.42Q18.60 13.16 19.33 13.69L20.14 14.27Q20.87 14.80 20.23 15.91L19.50 17.17Q18.86 18.28 18.04 17.91L17.12 17.50Q16.31 17.13 15.66 17.50L14.94 17.92Q14.29 18.30 14.20 19.19L14.10 20.19Q14.01 21.08 12.72 21.08L11.28 21.08Q9.99 21.08 9.90 20.19L9.80 19.19Q9.71 18.30 9.06 17.92L8.34 17.50Q7.69 17.13 6.88 17.50L5.96 17.91Q5.14 18.28 4.50 17.17L3.77 15.91Q3.13 14.80 3.86 14.27L4.67 13.69Q5.40 13.16 5.40 12.42L5.40 11.58Q5.40 10.84 4.67 10.31L3.86 9.73Q3.13 9.20 3.77 8.09L4.50 6.83Q5.14 5.72 5.96 6.09L6.88 6.50Q7.69 6.87 8.34 6.50Z",
            lines = "M9.1 12A2.9 2.9 0 1 0 14.9 12A2.9 2.9 0 1 0 9.1 12Z",
        )
    }

    val SettingsSolid: ImageVector by lazy {
        icon(
            "SettingsSolid",
            shape = "M9.06 6.08Q9.71 5.70 9.80 4.81L9.90 3.81Q9.99 2.92 11.28 2.92L12.72 2.92Q14.01 2.92 14.10 3.81L14.20 4.81Q14.29 5.70 14.94 6.08L15.66 6.50Q16.31 6.87 17.12 6.50L18.04 6.09Q18.86 5.72 19.50 6.83L20.23 8.09Q20.87 9.20 20.14 9.73L19.33 10.31Q18.60 10.84 18.60 11.58L18.60 12.42Q18.60 13.16 19.33 13.69L20.14 14.27Q20.87 14.80 20.23 15.91L19.50 17.17Q18.86 18.28 18.04 17.91L17.12 17.50Q16.31 17.13 15.66 17.50L14.94 17.92Q14.29 18.30 14.20 19.19L14.10 20.19Q14.01 21.08 12.72 21.08L11.28 21.08Q9.99 21.08 9.90 20.19L9.80 19.19Q9.71 18.30 9.06 17.92L8.34 17.50Q7.69 17.13 6.88 17.50L5.96 17.91Q5.14 18.28 4.50 17.17L3.77 15.91Q3.13 14.80 3.86 14.27L4.67 13.69Q5.40 13.16 5.40 12.42L5.40 11.58Q5.40 10.84 4.67 10.31L3.86 9.73Q3.13 9.20 3.77 8.09L4.50 6.83Q5.14 5.72 5.96 6.09L6.88 6.50Q7.69 6.87 8.34 6.50Z",
            hole = "M9.1 12A2.9 2.9 0 1 0 14.9 12A2.9 2.9 0 1 0 9.1 12Z",
            solid = true,
        )
    }

    // Riproduzione
    val Play: ImageVector by lazy {
        icon(
            "Play",
            shape = "M7 5.3V18.7A1 1 0 0 0 8.5 19.5L19 12.9A1.05 1.05 0 0 0 19 11.1L8.5 4.5A1 1 0 0 0 7 5.3Z",
            solid = true,
        )
    }

    val Pause: ImageVector by lazy {
        icon(
            "Pause",
            shape = "M7.3 4.8H8.7A1.3 1.3 0 0 1 10 6.1V17.9A1.3 1.3 0 0 1 8.7 19.2H7.3A1.3 1.3 0 0 1 6 17.9V6.1A1.3 1.3 0 0 1 7.3 4.8ZM15.3 4.8H16.7A1.3 1.3 0 0 1 18 6.1V17.9A1.3 1.3 0 0 1 16.7 19.2H15.3A1.3 1.3 0 0 1 14 17.9V6.1A1.3 1.3 0 0 1 15.3 4.8Z",
            solid = true,
        )
    }

    val Next: ImageVector by lazy {
        icon(
            "Next",
            shape = "M5.4 6.2V17.8A.9 .9 0 0 0 6.8 18.6L15.4 12.8A.9 .9 0 0 0 15.4 11.2L6.8 5.4A.9 .9 0 0 0 5.4 6.2Z",
            lines = "M18.8 5.4V18.6",
            solid = true,
        )
    }

    val Previous: ImageVector by lazy {
        icon(
            "Previous",
            shape = "M18.6 6.2V17.8A.9 .9 0 0 1 17.2 18.6L8.6 12.8A.9 .9 0 0 1 8.6 11.2L17.2 5.4A.9 .9 0 0 1 18.6 6.2Z",
            lines = "M5.2 5.4V18.6",
            solid = true,
        )
    }

    val Shuffle: ImageVector by lazy {
        icon(
            "Shuffle",
            lines = "M4 7.4H6.4C8.8 7.4 10 8.8 11.2 10.6L12.8 13.4C14 15.2 15.2 16.6 17.6 16.6H20M17.4 13.8L20.2 16.6L17.4 19.4M4 16.6H6.4C8 16.6 9.2 15.9 10 14.9M14 9.1C14.9 8 16 7.4 17.6 7.4H20M17.4 4.6L20.2 7.4L17.4 10.2",
        )
    }

    val Smart: ImageVector by lazy {
        icon(
            "Smart",
            lines = "M10.6 4.4L12.4 9.4L17.4 11.2L12.4 13L10.6 18L8.8 13L3.8 11.2L8.8 9.4ZM18.2 15.6V19.6M16.2 17.6H20.2",
        )
    }

    val Repeat: ImageVector by lazy {
        icon(
            "Repeat",
            lines = "M4.4 11.2V9.8A3 3 0 0 1 7.4 6.8H19.2M16.4 4L19.2 6.8L16.4 9.6M19.6 12.8V14.2A3 3 0 0 1 16.6 17.2H4.8M7.6 14.4L4.8 17.2L7.6 20",
        )
    }

    val RepeatOne: ImageVector by lazy {
        icon(
            "RepeatOne",
            lines = "M4.4 11.2V9.8A3 3 0 0 1 7.4 6.8H19.2M16.4 4L19.2 6.8L16.4 9.6M19.6 12.8V14.2A3 3 0 0 1 16.6 17.2H4.8M7.6 14.4L4.8 17.2L7.6 20M11 10.8L12.4 9.9V14.2",
        )
    }

    val Queue: ImageVector by lazy {
        icon(
            "Queue",
            lines = "M4 6.4H14.6M4 11.6H11.6M4 16.8H9.6M17.2 17V8.4L20.4 7.6M13.2 17A2 2 0 1 0 17.2 17A2 2 0 1 0 13.2 17Z",
            mirror = true,
        )
    }

    val PlayNext: ImageVector by lazy {
        icon(
            "PlayNext",
            shape = "M14.6 13.6V20L20.2 16.8Z",
            lines = "M4 6.4H20M4 11.6H20M4 16.8H10.6",
            mirror = true,
        )
    }

    val PlaylistAdd: ImageVector by lazy {
        icon(
            "PlaylistAdd",
            lines = "M4 6.4H18M4 11.6H12.8M4 16.8H10M17 12.8V19.6M13.6 16.2H20.4",
            mirror = true,
        )
    }

    val Lyrics: ImageVector by lazy {
        icon(
            "Lyrics",
            shape = "M5.9 4.6H18.1A2.4 2.4 0 0 1 20.5 7V14.6A2.4 2.4 0 0 1 18.1 17H11.4L7 20.4V17H5.9A2.4 2.4 0 0 1 3.5 14.6V7A2.4 2.4 0 0 1 5.9 4.6Z",
            lines = "M7.6 9H16.4M7.6 12.6H13.2",
        )
    }

    val Equalizer: ImageVector by lazy {
        icon(
            "Equalizer",
            lines = "M4.6 10.4V13.6M8.3 7.2V16.8M12 4.6V19.4M15.7 8.4V15.6M19.4 10.6V13.4",
        )
    }

    /** Quadrante aperto con lancetta piena: perno tondo e punta sottile. */
    val Speed: ImageVector by lazy {
        icon(
            "Speed",
            shape = "M10.82 11.59A2 2 0 1 0 13.79 14.08L16.41 8.77A0.55 0.55 0 0 0 15.6 8.08Z",
            lines = "M5.46 18.89A8.8 8.8 0 1 1 18.54 18.89",
            solid = true,
            outlined = false,
        )
    }

    val Moon: ImageVector by lazy {
        icon(
            "Moon",
            shape = "M19.8 14.4A8.4 8.4 0 0 1 9.6 4.2A8.4 8.4 0 1 0 19.8 14.4Z",
        )
    }

    val Volume: ImageVector by lazy {
        icon(
            "Volume",
            shape = "M4 9.4H7.2L11.8 5.4V18.6L7.2 14.6H4Z",
            lines = "M15 9A4.2 4.2 0 0 1 15 15M17.6 6.4A7.8 7.8 0 0 1 17.6 17.6",
            mirror = true,
        )
    }

    val Disc: ImageVector by lazy {
        icon(
            "Disc",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M9.8 12A2.2 2.2 0 1 0 14.2 12A2.2 2.2 0 1 0 9.8 12Z",
        )
    }

    val Note: ImageVector by lazy {
        icon(
            "Note",
            lines = "M9.6 17.4V6.4L18.4 4.4V15.4M4.8 17.4A2.4 2.4 0 1 0 9.6 17.4A2.4 2.4 0 1 0 4.8 17.4ZM13.6 15.4A2.4 2.4 0 1 0 18.4 15.4A2.4 2.4 0 1 0 13.6 15.4Z",
        )
    }

    val Person: ImageVector by lazy {
        icon(
            "Person",
            shape = "M8.6 8.2A3.4 3.4 0 1 0 15.4 8.2A3.4 3.4 0 1 0 8.6 8.2ZM5 19.6A7 7 0 0 1 19 19.6Z",
        )
    }

    // Dispositivi
    val Devices: ImageVector by lazy {
        icon(
            "Devices",
            shape = "M15.8 9.6H18.8A1.6 1.6 0 0 1 20.4 11.2V17.8A1.6 1.6 0 0 1 18.8 19.4H15.8A1.6 1.6 0 0 1 14.2 17.8V11.2A1.6 1.6 0 0 1 15.8 9.6Z",
            lines = "M11 15.4H5.4A1.8 1.8 0 0 1 3.6 13.6V6.8A1.8 1.8 0 0 1 5.4 5H17A1.8 1.8 0 0 1 18.7 6.4M7.2 19.4H11",
        )
    }

    val Computer: ImageVector by lazy {
        icon(
            "Computer",
            shape = "M6.6 5H17.4A1.8 1.8 0 0 1 19.2 6.8V13.8A1.8 1.8 0 0 1 17.4 15.6H6.6A1.8 1.8 0 0 1 4.8 13.8V6.8A1.8 1.8 0 0 1 6.6 5Z",
            lines = "M3 19.2H21",
        )
    }

    val Phone: ImageVector by lazy {
        icon(
            "Phone",
            shape = "M8.6 3.4H15.4A2.4 2.4 0 0 1 17.8 5.8V18.2A2.4 2.4 0 0 1 15.4 20.6H8.6A2.4 2.4 0 0 1 6.2 18.2V5.8A2.4 2.4 0 0 1 8.6 3.4Z",
            lines = "M11 17.6H13",
        )
    }

    val Tv: ImageVector by lazy {
        icon(
            "Tv",
            lines = "M3.5 8.6V7.4A2.4 2.4 0 0 1 5.9 5H18.1A2.4 2.4 0 0 1 20.5 7.4V16.6A2.4 2.4 0 0 1 18.1 19H14M3.5 18.9H3.6M3.5 15.4A3.6 3.6 0 0 1 7.1 19M3.5 11.9A7.1 7.1 0 0 1 10.6 19",
        )
    }

    // Impostazioni
    val Headphones: ImageVector by lazy {
        icon(
            "Headphones",
            shape = "M4.4 13.4H6.4A1.2 1.2 0 0 1 7.6 14.6V18A1.2 1.2 0 0 1 6.4 19.2H5.8A1.4 1.4 0 0 1 4.4 17.8ZM19.6 13.4H17.6A1.2 1.2 0 0 0 16.4 14.6V18A1.2 1.2 0 0 0 17.6 19.2H18.2A1.4 1.4 0 0 0 19.6 17.8Z",
            lines = "M4.4 13.6V12.2A7.6 7.6 0 0 1 19.6 12.2V13.6",
        )
    }

    val Sliders: ImageVector by lazy {
        icon(
            "Sliders",
            shape = "M12.6 7.4A2.4 2.4 0 1 0 17.4 7.4A2.4 2.4 0 1 0 12.6 7.4ZM6.6 16.6A2.4 2.4 0 1 0 11.4 16.6A2.4 2.4 0 1 0 6.6 16.6Z",
            lines = "M4 7.4H12.6M17.4 7.4H20M4 16.6H6.6M11.4 16.6H20",
        )
    }

    val PlayCircle: ImageVector by lazy {
        icon(
            "PlayCircle",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M10.2 8.8V15.2L15.4 12Z",
        )
    }

    val Storage: ImageVector by lazy {
        icon(
            "Storage",
            shape = "M5.9 4.6H18.1A1.9 1.9 0 0 1 20 6.5V9.1A1.9 1.9 0 0 1 18.1 11.0H5.9A1.9 1.9 0 0 1 4 9.1V6.5A1.9 1.9 0 0 1 5.9 4.6ZM5.9 13H18.1A1.9 1.9 0 0 1 20 14.9V17.5A1.9 1.9 0 0 1 18.1 19.4H5.9A1.9 1.9 0 0 1 4 17.5V14.9A1.9 1.9 0 0 1 5.9 13Z",
            dots = "M7.6 7.8h.01M7.6 16.2h.01",
        )
    }

    val Chart: ImageVector by lazy {
        icon(
            "Chart",
            shape = "M5.1 12H6.9A1.1 1.1 0 0 1 8 13.1V18.7A1.1 1.1 0 0 1 6.9 19.8H5.1A1.1 1.1 0 0 1 4 18.7V13.1A1.1 1.1 0 0 1 5.1 12ZM11.1 4.4H12.9A1.1 1.1 0 0 1 14 5.5V18.7A1.1 1.1 0 0 1 12.9 19.8H11.1A1.1 1.1 0 0 1 10 18.7V5.5A1.1 1.1 0 0 1 11.1 4.4ZM17.1 8.6H18.9A1.1 1.1 0 0 1 20 9.7V18.7A1.1 1.1 0 0 1 18.9 19.8H17.1A1.1 1.1 0 0 1 16 18.7V9.7A1.1 1.1 0 0 1 17.1 8.6Z",
        )
    }

    val Backup: ImageVector by lazy {
        icon(
            "Backup",
            shape = "M7.4 18.5A4.4 4.4 0 0 1 6.9 9.7A5.6 5.6 0 0 1 17.6 10.6A4 4 0 0 1 17 18.5Z",
            lines = "M12 16V11.4M9.8 13.2L12 11L14.2 13.2",
        )
    }

    val Restore: ImageVector by lazy {
        icon(
            "Restore",
            shape = "M7.4 18.5A4.4 4.4 0 0 1 6.9 9.7A5.6 5.6 0 0 1 17.6 10.6A4 4 0 0 1 17 18.5Z",
            lines = "M12 10.8V15.4M9.8 13.4L12 15.6L14.2 13.4",
        )
    }

    val SaveFile: ImageVector by lazy {
        icon(
            "SaveFile",
            shape = "M7.4 3.6H13.4L18.6 8.8V18.6A1.8 1.8 0 0 1 16.8 20.4H7.4A1.8 1.8 0 0 1 5.6 18.6V5.4A1.8 1.8 0 0 1 7.4 3.6Z",
            lines = "M12 9.6V16M9.4 13.6L12 16.2L14.6 13.6",
        )
    }

    val Theme: ImageVector by lazy {
        icon(
            "Theme",
            shape = "M12 3.6C8.2 8.2 5.8 11.4 5.8 14.3A6.2 6.2 0 0 0 18.2 14.3C18.2 11.4 15.8 8.2 12 3.6Z",
            lines = "M9 14.6A3 3 0 0 0 12 17.4",
        )
    }

    val Globe: ImageVector by lazy {
        icon(
            "Globe",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M3.5 12H20.5M12 3.5C8 8 8 16 12 20.5C16 16 16 8 12 3.5",
        )
    }

    val Flag: ImageVector by lazy {
        icon(
            "Flag",
            shape = "M5.6 5H18L15.6 9L18 13H5.6Z",
            lines = "M5.6 20.4V4",
        )
    }

    val Info: ImageVector by lazy {
        icon(
            "Info",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M12 11.2V16.2",
            dots = "M12 7.9h.01",
        )
    }

    // Libreria e azioni
    val Heart: ImageVector by lazy {
        icon(
            "Heart",
            shape = "M12 20C5.5 15.4 3.5 12.4 3.5 9.2A4.4 4.4 0 0 1 12 7.4A4.4 4.4 0 0 1 20.5 9.2C20.5 12.4 18.5 15.4 12 20Z",
        )
    }

    val HeartSolid: ImageVector by lazy {
        icon(
            "HeartSolid",
            shape = "M12 20C5.5 15.4 3.5 12.4 3.5 9.2A4.4 4.4 0 0 1 12 7.4A4.4 4.4 0 0 1 20.5 9.2C20.5 12.4 18.5 15.4 12 20Z",
            solid = true,
        )
    }

    val Bookmark: ImageVector by lazy {
        icon(
            "Bookmark",
            shape = "M7.2 4H16.8A1.7 1.7 0 0 1 18.5 5.7V20L12 15.6L5.5 20V5.7A1.7 1.7 0 0 1 7.2 4Z",
        )
    }

    val BookmarkSolid: ImageVector by lazy {
        icon(
            "BookmarkSolid",
            shape = "M7.2 4H16.8A1.7 1.7 0 0 1 18.5 5.7V20L12 15.6L5.5 20V5.7A1.7 1.7 0 0 1 7.2 4Z",
            solid = true,
        )
    }

    val Download: ImageVector by lazy {
        icon(
            "Download",
            lines = "M12 4V15M7.2 10.6L12 15.4L16.8 10.6M5 19.8H19",
        )
    }

    val DownloadDone: ImageVector by lazy {
        icon(
            "DownloadDone",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M12 7.4V14.8M8.8 11.8L12 15L15.2 11.8",
        )
    }

    val Upload: ImageVector by lazy {
        icon(
            "Upload",
            lines = "M12 15.4V4.2M7.2 8.8L12 4L16.8 8.8M5 19.8H19",
        )
    }

    val Share: ImageVector by lazy {
        icon(
            "Share",
            lines = "M12 14.4V3.8M8.2 7.4L12 3.6L15.8 7.4M7.4 10.6H6.4A1.6 1.6 0 0 0 4.8 12.2V18.6A1.6 1.6 0 0 0 6.4 20.2H17.6A1.6 1.6 0 0 0 19.2 18.6V12.2A1.6 1.6 0 0 0 17.6 10.6H16.6",
        )
    }

    val Link: ImageVector by lazy {
        icon(
            "Link",
            lines = "M10 14A3.6 3.6 0 0 0 15.1 14L18.8 10.3A3.6 3.6 0 0 0 13.7 5.2L12.6 6.3M14 10A3.6 3.6 0 0 0 8.9 10L5.2 13.7A3.6 3.6 0 0 0 10.3 18.8L11.4 17.7",
        )
    }

    val Folder: ImageVector by lazy {
        icon(
            "Folder",
            shape = "M3.6 7A1.8 1.8 0 0 1 5.4 5.2H9.2L11.4 7.8H18.6A1.8 1.8 0 0 1 20.4 9.6V17A1.8 1.8 0 0 1 18.6 18.8H5.4A1.8 1.8 0 0 1 3.6 17Z",
        )
    }

    val MoveTo: ImageVector by lazy {
        icon(
            "MoveTo",
            shape = "M3.6 7A1.8 1.8 0 0 1 5.4 5.2H9.2L11.4 7.8H18.6A1.8 1.8 0 0 1 20.4 9.6V17A1.8 1.8 0 0 1 18.6 18.8H5.4A1.8 1.8 0 0 1 3.6 17Z",
            lines = "M8.6 13.3H15.2M12.8 10.9L15.4 13.3L12.8 15.7",
            mirror = true,
        )
    }

    val AudioFile: ImageVector by lazy {
        icon(
            "AudioFile",
            shape = "M7.4 3.6H13.4L18.6 8.8V18.6A1.8 1.8 0 0 1 16.8 20.4H7.4A1.8 1.8 0 0 1 5.6 18.6V5.4A1.8 1.8 0 0 1 7.4 3.6Z",
            lines = "M12.4 15.6V11.2L15 10.6M9.6 15.6A1.4 1.4 0 1 0 12.4 15.6A1.4 1.4 0 1 0 9.6 15.6Z",
        )
    }

    val Tag: ImageVector by lazy {
        icon(
            "Tag",
            shape = "M4.2 5.6A1.4 1.4 0 0 1 5.6 4.2H11.4L19.7 12.5A1.5 1.5 0 0 1 19.7 14.6L14.6 19.7A1.5 1.5 0 0 1 12.5 19.7L4.2 11.4Z",
            dots = "M8.4 8.4h.01",
        )
    }

    val Edit: ImageVector by lazy {
        icon(
            "Edit",
            shape = "M5 15.4L15.6 4.8A1.7 1.7 0 0 1 18 4.8L19.2 6A1.7 1.7 0 0 1 19.2 8.4L8.6 19L4.2 19.8Z",
            lines = "M13.6 6.8L17.2 10.4",
        )
    }

    val Delete: ImageVector by lazy {
        icon(
            "Delete",
            shape = "M6 7L6.9 18.6A1.8 1.8 0 0 0 8.7 20.3H15.3A1.8 1.8 0 0 0 17.1 18.6L18 7Z",
            lines = "M4.2 7H19.8M9 6.8V5A1.4 1.4 0 0 1 10.4 3.6H13.6A1.4 1.4 0 0 1 15 5V6.8M10.2 11V16M13.8 11V16",
        )
    }

    val Select: ImageVector by lazy {
        icon(
            "Select",
            lines = "M4 6.6L5.6 8.2L8.4 5.2M4 13L5.6 14.6L8.4 11.6M12 6.8H20M12 13.2H20M4.6 19.4H20",
        )
    }

    val Sort: ImageVector by lazy {
        icon(
            "Sort",
            lines = "M8 19V5M4.6 8.4L8 5L11.4 8.4M16 5V19M12.6 15.6L16 19L19.4 15.6",
        )
    }

    val Image: ImageVector by lazy {
        icon("Image",
            shape = "M6.2 4.8H17.8A2.4 2.4 0 0 1 20.2 7.2V16.8A2.4 2.4 0 0 1 17.8 19.2H6.2A2.4 2.4 0 0 1 3.8 16.8V7.2A2.4 2.4 0 0 1 6.2 4.8Z",
            lines = "M4 16.6L8.8 11.8L13 16L15.4 13.6L20 18",
            dots = "M15.6 9h.01",
        )
    }

    val Clock: ImageVector by lazy {
        icon("Clock",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M12 7.4V12.2L15.2 14",
        )
    }

    val History: ImageVector by lazy {
        icon(
            "History",
            lines = "M4.4 5.2V9.4H8.6M4.7 9.2A8.2 8.2 0 1 1 3.9 13.4M12 7.8V12.4L15 14.2",
        )
    }

    val Refresh: ImageVector by lazy {
        icon(
            "Refresh",
            lines = "M19.4 12.2A7.4 7.4 0 1 1 17 6.6L19.6 9M19.6 4.4V9H15",
        )
    }

    val Block: ImageVector by lazy {
        icon(
            "Block",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M6.2 6.2L17.8 17.8",
        )
    }

    val Add: ImageVector by lazy {
        icon(
            "Add",
            lines = "M12 5V19M5 12H19",
        )
    }

    val AddCircle: ImageVector by lazy {
        icon(
            "AddCircle",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M12 8.2V15.8M8.2 12H15.8",
        )
    }

    val RemoveCircle: ImageVector by lazy {
        icon(
            "RemoveCircle",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M8.2 12H15.8",
        )
    }

    val RemoveCircleSolid: ImageVector by lazy {
        icon(
            "RemoveCircleSolid",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            hole = "M8.4 11.1H15.6A.9 .9 0 0 1 15.6 12.9H8.4A.9 .9 0 0 1 8.4 11.1Z",
            solid = true,
        )
    }

    val CheckCircleSolid: ImageVector by lazy {
        icon(
            "CheckCircleSolid",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            hole = "M8.64 11.66L10.87 13.90L15.54 8.79A.9 .9 0 0 1 16.86 10.01L10.93 16.50L7.36 12.94A.9 .9 0 0 1 8.64 11.66Z",
            solid = true,
        )
    }

    val Done: ImageVector by lazy {
        icon(
            "Done",
            lines = "M5 12.6L9.8 17.4L19 7",
        )
    }

    // Navigazione
    val Back: ImageVector by lazy {
        icon(
            "Back",
            lines = "M14.8 4.8L7.6 12L14.8 19.2",
            mirror = true,
        )
    }

    val Chevron: ImageVector by lazy {
        icon(
            "Chevron",
            lines = "M9.4 5.6L15.8 12L9.4 18.4",
            mirror = true,
        )
    }

    val Down: ImageVector by lazy {
        icon(
            "Down",
            lines = "M5.6 9L12 15.4L18.4 9",
        )
    }

    val ArrowUp: ImageVector by lazy {
        icon(
            "ArrowUp",
            lines = "M12 19.4V5M6 10.8L12 4.8L18 10.8",
        )
    }

    val ArrowDown: ImageVector by lazy {
        icon(
            "ArrowDown",
            lines = "M12 4.6V19M6 13.2L12 19.2L18 13.2",
        )
    }

    val Close: ImageVector by lazy {
        icon(
            "Close",
            lines = "M6 6L18 18M18 6L6 18",
        )
    }

    val More: ImageVector by lazy {
        icon(
            "More",
            dots = "M12 5.6h.01M12 12h.01M12 18.4h.01",
        )
    }

    val Grid: ImageVector by lazy {
        icon(
            "Grid",
            shape = "M5.4 4.4H9A1 1 0 0 1 10 5.4V9A1 1 0 0 1 9 10H5.4A1 1 0 0 1 4.4 9V5.4A1 1 0 0 1 5.4 4.4ZM15 4.4H18.6A1 1 0 0 1 19.6 5.4V9A1 1 0 0 1 18.6 10H15A1 1 0 0 1 14 9V5.4A1 1 0 0 1 15 4.4ZM5.4 14H9A1 1 0 0 1 10 15V18.6A1 1 0 0 1 9 19.6H5.4A1 1 0 0 1 4.4 18.6V15A1 1 0 0 1 5.4 14ZM15 14H18.6A1 1 0 0 1 19.6 15V18.6A1 1 0 0 1 18.6 19.6H15A1 1 0 0 1 14 18.6V15A1 1 0 0 1 15 14Z",
        )
    }

    val ListLines: ImageVector by lazy {
        icon(
            "ListLines",
            lines = "M9 6.4H20M9 12H20M9 17.6H20",
            dots = "M4.8 6.4h.01M4.8 12h.01M4.8 17.6h.01",
            mirror = true,
        )
    }

    val Drag: ImageVector by lazy {
        icon(
            "Drag",
            lines = "M5 9.4H19M5 14.6H19",
        )
    }

    private const val STROKE = 1.8f
    private const val DOT = 2.7f

    /**
     * [shape] è chiusa e si può riempire, [lines] sono tratti aperti, [dots] tratti più spessi. [hole] si ritaglia
     * dalla forma piena: un solo contorno, senza parti sovrapposte. Tutto è bianco: il colore lo dà chi la usa.
     */
    private fun icon(
        name: String,
        shape: String = "",
        lines: String = "",
        dots: String = "",
        hole: String = "",
        solid: Boolean = false,
        outlined: Boolean = true,
        mirror: Boolean = false,
        width: Float = STROKE,
    ): ImageVector = ImageVector.Builder("Hybris.$name", 24.dp, 24.dp, 24f, 24f, autoMirror = mirror).apply {
        val white = SolidColor(Color.White)
        fun stroke(path: String, w: Float) = addPath(
            addPathNodes(path), stroke = white, strokeLineWidth = w,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
        if (solid) {
            addPath(
                addPathNodes(shape + hole), fill = white,
                pathFillType = if (hole.isEmpty()) PathFillType.NonZero else PathFillType.EvenOdd,
            )
        }
        if (shape.isNotEmpty() && outlined) stroke(shape, width)
        if (lines.isNotEmpty()) stroke(lines, width)
        if (dots.isNotEmpty()) stroke(dots, DOT)
    }.build()
}
