package com.dlsautopilot.core

import com.dlsautopilot.core.vision.HudText
import com.dlsautopilot.core.vision.HudText.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HudTextLanguagesTest {

    private fun has(text: String, cue: Cue) =
        assertTrue("'$text' should give $cue", cue in HudText.cues(text))

    @Test fun paused() {
        listOf("PAUSA", "Pausado", "EN PAUSE", "Pausiert", "IN PAUSA", "DURAKLATILDI", "DIJEDA")
            .forEach { has(it, Cue.PAUSED) }
    }

    @Test fun halfTime() {
        listOf("DESCANSO", "INTERVALO", "MI-TEMPS", "HALBZEIT", "PRIMO TEMPO FINITO", "DEVRE ARASI", "PARUH WAKTU")
            .forEach { has(it, Cue.HALF_TIME) }
    }

    @Test fun fullTime() {
        listOf("FIN DEL PARTIDO", "FIM DE JOGO", "FIN DU MATCH", "SPIELENDE", "FINE PARTITA", "MAÇ SONU", "SKOR AKHIR")
            .forEach { has(it, Cue.FULL_TIME) }
    }

    @Test fun online() {
        listOf("EN LÍNEA", "AO VIVO", "EN LIGNE", "GEGNER GEFUNDEN", "IN LINEA", "ÇEVRİMİÇİ", "DARING")
            .forEach { has(it, Cue.ONLINE) }
    }

    @Test fun loading() {
        listOf("CARGANDO", "CARREGANDO", "CHARGEMENT", "WIRD GELADEN", "CARICAMENTO", "YÜKLENİYOR", "MEMUAT")
            .forEach { has(it, Cue.LOADING) }
    }

    @Test fun accents() {
        has("REPETICIÓN", Cue.REPLAY)
        has("EN LÍNEA", Cue.ONLINE)
    }

    @Test fun inMatchHudNoCues() {
        assertEquals(emptySet<Cue>(), HudText.cues("1 - 0 45:12 PASE TIRO"))
        assertEquals(emptySet<Cue>(), HudText.cues("PASE DISPARO"))
    }

    @Test fun substringDoesNotMatch() {
        assertEquals(emptySet<Cue>(), HudText.cues("XPVPX"))
        assertEquals(emptySet<Cue>(), HudText.cues("DESCANSOS"))
    }
}
