package com.hybris.app.ui

import com.hybris.app.i18n.tr

internal enum class HomeFilter(private val labelIt: String) {
    ALL("Tutto"), PLAYLISTS("Playlist"), TRACKS("Brani");

    val label: String get() = tr(labelIt)
}

/** Ordine della Home. Le chiavi sono condivise con Windows, anche se cambia il paese. */
internal enum class HomeSection(val id: String, private val title: String, private val group: HomeFilter) {
    SHORTCUTS("shortcuts", "Scorciatoie playlist", HomeFilter.PLAYLISTS),
    WRAPPED("wrapped", "Il tuo Wrapped settimanale", HomeFilter.ALL),
    RECENT("recent", "Ascoltati di recente", HomeFilter.TRACKS),
    UPCOMING("upcoming", "In arrivo", HomeFilter.TRACKS),
    RELEASES("releases", "Nuove uscite per te", HomeFilter.TRACKS),
    LOCAL("trendsLocal", "", HomeFilter.PLAYLISTS),
    GLOBAL("trendsGlobal", "Tendenze nel mondo", HomeFilter.PLAYLISTS),
    PLAYLISTS("playlists", "Le tue playlist", HomeFilter.PLAYLISTS);

    val label: String get() = tr(if (this == LOCAL) localTrendsTitle() else title)

    fun visible(filter: HomeFilter, hidden: Set<String>) =
        id !in hidden && (filter == HomeFilter.ALL || filter == group)

    fun setVisible(hidden: Set<String>, visible: Boolean) = if (visible) hidden - id else hidden + id
}

internal class HomeContent(filter: HomeFilter, hidden: Set<String>) {
    private val enabled = HomeSection.entries.filter { it.visible(filter, hidden) }

    operator fun contains(section: HomeSection) = section in enabled
    val needsReleases = HomeSection.UPCOMING in enabled || HomeSection.RELEASES in enabled
    val shortcutCount = if (HomeSection.SHORTCUTS in enabled) 8 else 0

    /** Righe con dati, così anche un filtro senza risultati ha un messaggio utile. */
    fun rows(playlists: Int, recent: Boolean, wrapped: Boolean, followed: Boolean, upcoming: Boolean) =
        enabled.filter {
            when (it) {
                HomeSection.SHORTCUTS -> playlists > 0
                HomeSection.WRAPPED -> wrapped
                HomeSection.RECENT -> recent
                HomeSection.UPCOMING -> followed && upcoming
                HomeSection.RELEASES -> followed
                HomeSection.LOCAL, HomeSection.GLOBAL -> true
                HomeSection.PLAYLISTS -> playlists > shortcutCount
            }
        }
}
