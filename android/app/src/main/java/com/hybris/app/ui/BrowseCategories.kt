package com.hybris.app.ui

import com.hybris.app.ui.theme.readableOn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import com.hybris.app.ui.components.PageHeader
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.data.ytmusic.PlaylistItem
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.components.LocalBarInset
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.LocalHybrisPalette
import com.hybris.app.i18n.tr

/** Playlist editoriale di YouTube Music (ID "RDCLAK5uy_…": YouTube la aggiorna da sola). */
internal class BrowsePlaylist(val id: String, val title: String)

/** Una categoria di "Sfoglia tutto": nome, colore del riquadro e le sue playlist. */
internal class BrowseCategory(val key: String, private val titleIt: String, val color: Long, val playlists: List<BrowsePlaylist>) {
    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val title: String get() = tr(titleIt)
}

/*
 * Le 18 categorie scelte nella 1.21. I nomi della lista sono in gran parte di
 * Apple Music o Spotify e su YouTube Music non esistono: qui c'è, per ognuno, la playlist
 * ufficiale di YouTube Music più vicina (cercate e verificate il 28/11/2026, tutte con brani).
 * Nomi identici trovati: The Hit List, Pop Certified, Rap Italiano, Hip-Hop Classics,
 * Chill R&B ("R&B tranquillo"), '80s Pop, '80s Rock, '90s Dance, '90s Hip Hop, Ambient Focus, Cardio Pop.
 */
internal val BROWSE_CATEGORIES = listOf(
    BrowseCategory("pop", "Pop", 0xFFE0637F, listOf(
        BrowsePlaylist("RDCLAK5uy_ln-TybP1LA9wDmD21Xd2wOPuVYd3kZJYA", "Pop Italiano"),
        BrowsePlaylist("RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs", "The Hit List"),
        BrowsePlaylist("RDCLAK5uy_lBNUteBRencHzKelu5iDHwLF6mYqjL-JU", "Pop Certified"),
        BrowsePlaylist("RDCLAK5uy_nmS3YoxSwVVQk9lEQJ0UX4ZCjXsW_psU8", "I più grandi successi pop di oggi")
    )),
    BrowseCategory("rap_it", "Rap Italiano", 0xFF6A88E3, listOf(
        BrowsePlaylist("RDCLAK5uy_nM3xMi4xm4GLY9G62gDHjx7vI_CDD9DVc", "Rap Italiano"),
        BrowsePlaylist("RDCLAK5uy_kmu_kecevPus9gqhuYZfXX3c1D2beRowM", "Trap italiana anni 10"),
        BrowsePlaylist("RDCLAK5uy_kxsvMbjtV1-yJ5AySFgJRgUMeFBVCcZlI", "Hip hop italiano anni 10"),
        BrowsePlaylist("RDCLAK5uy_niaK7WRkvKQcmZmptih8LJUxLyfw9t3mA", "Top Italian Rap 2018")
    )),
    BrowseCategory("hiphop", "Hip Hop", 0xFFD9822B, listOf(
        BrowsePlaylist("RDCLAK5uy_kw2wIlEv9llILhO0qoMTLsBBhmjzuibAc", "Hip Hop Hits"),
        BrowsePlaylist("RDCLAK5uy_lBGRuQnsG37Akr1CY4SxL0VWFbPrbO4gs", "I successi hip hop del momento"),
        BrowsePlaylist("RDCLAK5uy_kP2172rQNb3KFXz880xp6M98R_ME5CIKA", "Hip-Hop Classics"),
        BrowsePlaylist("RDCLAK5uy_mdFeaJL-S0sClXygtjtCC1WlP1F0-qRRk", "Il meglio dei party hip hop")
    )),
    BrowseCategory("indie", "Indie", 0xFF3FBC7C, listOf(
        BrowsePlaylist("RDCLAK5uy_n3z_KOk95XGtBGDkAz6sGPEDbQ93bkjJw", "IT POP 10"),
        BrowsePlaylist("RDCLAK5uy_latg1ZI9CZNHAJVjUird8WRB6QB0NtA0E", "Alt-Pop Hits"),
        BrowsePlaylist("RDCLAK5uy_kOzMBBJdj2fDNgE-wnHOiQVOQtI1n26PI", "Indie e alternative anni 2010"),
        BrowsePlaylist("RDCLAK5uy_nwv9WTWpCNUphjwSIg0sQLlPqGZQ7pfnA", "Indie Folk Favorites")
    )),
    BrowseCategory("rock", "Rock", 0xFFC4302B, listOf(
        BrowsePlaylist("RDCLAK5uy_k9WrixXcwLYdQ6au61ha-ZVVCM4plLuqY", "Billion Views Club - Rock"),
        BrowsePlaylist("RDCLAK5uy_mKmV5gD_kmjl2lFJYp9Pnw-dKjtidPDHs", "Rock Italiano"),
        BrowsePlaylist("RDCLAK5uy_m_h-nx7OCFaq9AlyXv78lG0AuloqW_NUA", "Anni '90: Alt-Rock"),
        BrowsePlaylist("RDCLAK5uy_klY80tDUG8t6V0eXb5ttfGqRZZb8c5JZg", "Party con i classici del rock")
    )),
    BrowseCategory("electronic", "Elettronica", 0xFF5F5BD9, listOf(
        BrowsePlaylist("RDCLAK5uy_n3hik1j1i-ShX3hNloQZk3OEgXHiZgif0", "Dance & Electronic Hits 2025"),
        BrowsePlaylist("RDCLAK5uy_nBQm8_YpP--R6zU8p3dypKm1QKqzWY6qU", "Musica dance elettronica da urlo"),
        BrowsePlaylist("RDCLAK5uy_l7H4q0R8IUIwZI2gnfpnzQzkVUnnHqH00", "Modulation: Electronic Hits"),
        BrowsePlaylist("RDCLAK5uy_kIDM3Qg7EpNNnPRSkGeLp4vuK95Da8NHI", "Deep House 2026")
    )),
    BrowseCategory("rnb", "R&B", 0xFF8E4A9E, listOf(
        BrowsePlaylist("RDCLAK5uy_nGZRi-an-ruqiZlNJSGhCDHucdp2FBNfI", "R&B Wave"),
        BrowsePlaylist("RDCLAK5uy_mu-BhJj3yO1OXEMzahs_aJVtNWJwAwFEE", "Highline R&B"),
        BrowsePlaylist("RDCLAK5uy_l8gRf-W7IZq0qHUkIiTiMvztkfkR-Q1lU", "Neo-Soul Revival"),
        BrowsePlaylist("RDCLAK5uy_mX4JK0m7lhZ8Egv1E7bbXox_e0k6rGejo", "R&B tranquillo")
    )),
    BrowseCategory("latin", "Latino", 0xFFF2545B, listOf(
        BrowsePlaylist("RDCLAK5uy_mB1zoU6QkDs2Ls369_DU8_JbHCp3Wdd90", "Urbano 2026"),
        BrowsePlaylist("RDCLAK5uy_mFaoBNPmTUVcY51UGFuAYedXv4kXuqg5M", "Reggaeton essenziale"),
        BrowsePlaylist("RDCLAK5uy_lEIMX3v7KtrJVKpVYEJOimWoJpmGAtK1g", "Hits Del Verano 2026"),
        BrowsePlaylist("RDCLAK5uy_kLYyE7wnPy-CdtP7hzzpru0iPr-eY2ea4", "Bachata Mix")
    )),
    BrowseCategory("jazz", "Jazz", 0xFF2E6F8E, listOf(
        BrowsePlaylist("RDCLAK5uy_m7EF_vYZXBhXNuduyXmhT00DYapc8cobs", "I pilastri del jazz"),
        BrowsePlaylist("RDCLAK5uy_nm4NA8cldZNPqj1D0ayZxfySeY89qedRs", "I brani più smooth dello smooth jazz"),
        BrowsePlaylist("RDCLAK5uy_m6aBO70zO2mNRnBrz9vLCLyjMf8hsZKeE", "Jazz da bar"),
        BrowsePlaylist("RDCLAK5uy_mdTxN0bl86mzbRbdr9gW6MEXhBJ8h-mME", "Dive del jazz")
    )),
    BrowseCategory("classical", "Classica", 0xFF8C6B4F, listOf(
        BrowsePlaylist("RDCLAK5uy_mv1P2oVguxLCIDXavV-jcDG1lQyukfSpo", "Essential Classical"),
        BrowsePlaylist("RDCLAK5uy_kmK1aMjb7sJ6eWV95Co02JwJJmdi0z05M", "Assoli classici per piano"),
        BrowsePlaylist("RDCLAK5uy_nBOvRANXhyfsK6oGe_wTHNwOW-0kSMB8w", "Classical Calm"),
        BrowsePlaylist("RDCLAK5uy_kfCVjCCPVWTEtmpQ8b6VfSZLuZLKJm-Yg", "Essential Opera")
    )),
    BrowseCategory("kpop", "K-Pop", 0xFFE85AA6, listOf(
        BrowsePlaylist("RDCLAK5uy_l7wbVbkC-dG5fyEQQsBfjm_z3dLAhYyvo", "K-HITLIST"),
        BrowsePlaylist("RDCLAK5uy_l7K78k4EkjcFojhd1617rmUjY-aet6-t0", "K-Pop Party Hits"),
        BrowsePlaylist("RDCLAK5uy_lRJL69-EgXkWeTAXA3v__oMk-3IWf2NA0", "Cafe Korean Indie Music"),
        BrowsePlaylist("RDCLAK5uy_n0GWMmsPfhEskbfm_bwY5b7iYZa8HA99I", "Korean Hip Hop Hits 2025")
    )),
    BrowseCategory("80s", "Anni '80", 0xFF7E3FB5, listOf(
        BrowsePlaylist("RDCLAK5uy_lMzHW51iFg1Kx0d_2EHpzbOgCrwtu8cgI", "Grandi successi anni '80"),
        BrowsePlaylist("RDCLAK5uy_mkNY0kaMFA8QgJ1_7vAuLHYqAcGKL2_tc", "Successi Italiani: anni '80"),
        BrowsePlaylist("RDCLAK5uy_k1Wu8QbZASiGVqr1wmie9NIYo38aBqscQ", "Pop anni '80"),
        BrowsePlaylist("RDCLAK5uy_lvHI2Z7dSfpD5g8wvmePjWPfYwq5IgkLo", "Anni '80: Pop Rock")
    )),
    BrowseCategory("90s", "Anni '90", 0xFF2D8F9E, listOf(
        BrowsePlaylist("RDCLAK5uy_n6SrZCXHJyauQkV7oJurMirl_-kbQAqEg", "Mega successi degli anni '90"),
        BrowsePlaylist("RDCLAK5uy_lVwO9t80w-EyNanPsrbGnwBgA5De6zd-Q", "Successi Italiani: anni '90"),
        BrowsePlaylist("RDCLAK5uy_ltlS29HmNHZb3oCsEjfXmZhIGaWpaDZck", "'90s Dance"),
        BrowsePlaylist("RDCLAK5uy_l0pAECrSAnyfXn-bgZ6XveIzAjDixOiX0", "Anni '90: Hip Hop")
    )),
    BrowseCategory("2000s", "Anni 2000", 0xFFB5367A, listOf(
        BrowsePlaylist("RDCLAK5uy_l2pHac-aawJYLcesgTf67gaKU-B9ekk1o", "The Hits: '00s"),
        BrowsePlaylist("RDCLAK5uy_nYo9KYRlaeJMxvRC1XfTokzU5XLo0v14k", "Hit pop anni 2000"),
        BrowsePlaylist("RDCLAK5uy_lycn0IZh7mgjhya6dJr1KN2VQ2VirfMw8", "Pop anni 2000"),
        BrowsePlaylist("RDCLAK5uy_keb_mIiClglpMd5ycINvnTwCkoIu5Ce3k", "'00s Rock")
    )),
    BrowseCategory("relax", "Relax", 0xFF4E8F6A, listOf(
        BrowsePlaylist("RDCLAK5uy_kfEoXjtVgX1p_8Fer0ajD9wM5qSn-MGP8", "Chill Tracks 2026"),
        BrowsePlaylist("RDCLAK5uy_kjbesFvpAjQl3z_xUxMArIfRpubFn791o", "Una giornata di relax"),
        BrowsePlaylist("RDCLAK5uy_mkPdnadBmgXk28mbGxm_5uGeKvHrec208", "Pop acustico"),
        BrowsePlaylist("RDCLAK5uy_kb7EBi6y3GrtJri4_ZH56Ms786DFEimbM", "Loft Lo-fi")
    )),
    BrowseCategory("focus", "Concentrazione", 0xFF4A5A73, listOf(
        BrowsePlaylist("RDCLAK5uy_nZJzoZEBYRptA2XXskbxGTvKkevapT_F4", "Concentrazione massima con Lo-Fi"),
        BrowsePlaylist("RDCLAK5uy_nvRGXHpFzon8qbPTZhuoSq3WO4ccYvmHM", "Concentrarsi con l'elettronica"),
        BrowsePlaylist("RDCLAK5uy_kk9Tes94U0LHlttI2bfPQ1Ifm_pdVlBXQ", "Studio classico"),
        BrowsePlaylist("RDCLAK5uy_lX29m3FBic7gGpiZ_4hhJWAzLu4Sz6OME", "Ambient Focus")
    )),
    BrowseCategory("workout", "Allenamento", 0xFFE0472D, listOf(
        BrowsePlaylist("RDCLAK5uy_mcd5hbKGTuwPRREfC4-0foufnfjx90hrg", "HIIT Workout"),
        BrowsePlaylist("RDCLAK5uy_mkE6r615BalCSEv66e0vFgWKbTe8nbq00", "Beast Mode Phonk"),
        BrowsePlaylist("RDCLAK5uy_kPqJ_FiGk-lbXtgM4IF42uokskSJZiVTI", "Cardio Pop"),
        BrowsePlaylist("RDCLAK5uy_nKbdRGm-ovEaiFG7smcm4hgTi2_w01ZLc", "Allenamento a ritmo di hip-hop")
    )),
    BrowseCategory("party", "Festa", 0xFFD4489A, listOf(
        BrowsePlaylist("RDCLAK5uy_kdvWR_QRHLWglseXUQFRCR0vTMLV61QFQ", "Successi da festa degli anni 2000"),
        BrowsePlaylist("RDCLAK5uy_kg7_jf1ZtRzwUpXc1KBMwlBPipFW3JqXw", "Summer hits 2026"),
        BrowsePlaylist("RDCLAK5uy_ntIE9b2pz2SvPq_Ky2l_M4pBK5Bsv1quM", "Underground Dance Party"),
        BrowsePlaylist("RDCLAK5uy_lMOM_CHAx7ddzJ8nBcmrtMH4fS6Us8pGM", "Sounds of Ibiza 2025")
    ))
)

internal fun browseCategory(key: String): BrowseCategory? = BROWSE_CATEGORIES.firstOrNull { it.key == key }

/**
 * "Sfoglia tutto" come nell'app Apple Music: due colonne, riquadri larghi il doppio dell'altezza con angoli da 20 dp,
 * nel colore della categoria con la copertina della sua prima playlist in bicromia (grigi
 * moltiplicati per il colore) e il nome in basso a sinistra. Un tocco apre la categoria.
 */
@Composable
fun BrowseAllGrid(savedCoverOf: (String) -> String?, coverOf: suspend (String) -> String?, onOpenCategory: (String, String) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp + LocalBarInset.current),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(span = { GridItemSpan(2) }) {
            Text(tr("Sfoglia tutto"), color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp, modifier = Modifier.padding(top = 14.dp))
        }
        items(BROWSE_CATEGORIES, key = { it.key }) { c ->
            // Un po' più scuro dove serve: il nome bianco si deve leggere su ogni colore.
            val base = readableOn(Color(c.color), Color.White)
            // Subito la copertina salvata; poi, se è vecchia o manca, quella aggiornata.
            val first = c.playlists.firstOrNull()
            val cover by produceState(first?.let { savedCoverOf(it.id) }, c.key) {
                first?.let { coverOf(it.id) }?.let { value = it }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(base)
                    .clickable { onOpenCategory(c.key, c.title) },
                contentAlignment = Alignment.BottomStart
            ) {
                if (cover != null) DuotoneArt(cover, base, Modifier.align(Alignment.CenterEnd).fillMaxHeight().aspectRatio(1f))
                Text(
                    c.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 20.sp,
                    style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = if (LocalHybrisPalette.current.light) 0.125f else 0.25f), blurRadius = 6f)),
                    modifier = Modifier.padding(start = 14.dp, end = 10.dp, bottom = 12.dp)
                )
            }
        }
    }
}

/**
 * Copertina "a colori della categoria": in bianco e nero e poi moltiplicata per [tint], cosi' le
 * luci prendono il colore del riquadro e le ombre restano scure; il bordo sinistro sfuma nel
 * colore pieno, come le foto dei riquadri di Apple Music.
 */
@Composable
private fun DuotoneArt(url: String?, tint: Color, modifier: Modifier) {
    val gray = androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) })
    val request = com.hybris.app.ui.components.rememberCoverRequest(url)
    // Ritaglio sul riquadro: l'immagine ingrandita non deve uscire oltre la sfumatura.
    Box(modifier.clipToBounds()) {
        coil.compose.AsyncImage(
            model = request.model, contentDescription = null, onError = request.onError,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            colorFilter = gray,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // Ingrandita verso l'alto: taglia le scritte che YouTube mette in basso sulle copertine.
                    scaleX = 1.45f; scaleY = 1.45f
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0.12f)
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                }
                .drawWithContent {
                    drawContent()
                    drawRect(lerp(tint, Color.White, 0.15f), blendMode = androidx.compose.ui.graphics.BlendMode.Multiply)
                }
        )
        // Tre colori al massimo per sfumatura: con quattro il rendering software dell'emulatore si chiude.
        Box(
            Modifier.fillMaxHeight().fillMaxWidth(0.55f)
                .background(Brush.horizontalGradient(0f to tint, 0.36f to tint.copy(alpha = 0.85f), 1f to tint.copy(alpha = 0f)))
        )
    }
}

/**
 * Pagina di una categoria, come su Spotify: in alto il colore della categoria che sfuma nel
 * fondo, freccia indietro e nome grande; sotto le sue playlist (copertine caricate da YouTube
 * Music, poi in cache). Un tocco apre la playlist.
 */
@Composable
internal fun CategoryScreen(detail: Detail.Category, viewModel: MainViewModel, nav: BrowseNav) {
    val category = browseCategory(detail.key)
    val base = category?.let { Color(it.color) } ?: AppBackground
    val top = lerp(base, AppBackground, if (LocalHybrisPalette.current.light) 0.65f else 0.40f)
    val ground = AppBackground
    val statusBar = WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    Box(
        Modifier
            .fillMaxSize()
            // Il colore parte da dietro la barra di stato: la pagina comincia sotto, e lì si vedrebbe uno stacco.
            .drawBehind {
                val h = size.height + statusBar
                drawRect(
                    Brush.verticalGradient(0f to top, 0.42f to ground, startY = -statusBar, endY = size.height),
                    topLeft = Offset(0f, -statusBar), size = Size(size.width, h)
                )
            }
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp + LocalBarInset.current),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item(span = { GridItemSpan(2) }) {
                Column {
                    PageHeader(null, nav.back, inset = 16.dp)
                    Text(
                        detail.title, color = TextPrimary, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp,
                        modifier = Modifier.padding(top = 10.dp, bottom = 6.dp)
                    )
                    Text(tr("Playlist"), color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                }
            }
            items(category?.playlists.orEmpty(), key = { it.id }) { p ->
                val page by produceState<com.hybris.app.data.ytmusic.PlaylistPage?>(null, p.id) {
                    value = viewModel.untilLoaded { viewModel.loadPlaylist(p.id).getOrNull() }
                }
                Column(
                    Modifier.clickable {
                        nav.playlist(PlaylistItem(p.id, p.title, "YouTube Music", page?.thumbUrl))
                    }
                ) {
                    CoverImage(page?.thumbUrl, Modifier.fillMaxWidth().aspectRatio(1f), cornerRadius = 8.dp)
                    Text(
                        p.title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp)
                    )
                    Text(
                        page?.let { tr("YouTube Music · {0} brani", it.tracks.size) } ?: "YouTube Music",
                        color = TextSecondary, fontSize = 12.sp, maxLines = 1
                    )
                }
            }
        }
    }
}
