package com.dlsautopilot.core.vision

/**
 * Interprets OCR text (from any OCR engine) into game-state cues. Pure string logic so it is
 * unit-testable; the Android side feeds it ML Kit output.
 */
object HudText {

    enum class Cue {
        HALF_TIME, FULL_TIME, KICK_OFF, PAUSED, LOADING, MENU, ONLINE, AD, REPLAY, CONTINUE,
        CORNER, FREE_KICK, PENALTY, THROW_IN, GOAL_KICK,
    }

    data class ParsedScore(val left: Int, val right: Int)

    // Keywords are accent-free uppercase (text is normalised the same way). Multi-word phrases
    // preferred; single words only when unambiguous. Languages: en, es, pt, fr, de, it, tr, id.
    private val cueWords: List<Pair<Cue, List<String>>> = listOf(
        Cue.HALF_TIME to listOf(
            "HALF TIME", "HALF-TIME", "HALFTIME",
            "DESCANSO", "MEDIO TIEMPO", "INTERVALO", "MI-TEMPS", "MI TEMPS", "MITEMPS",
            "HALBZEIT", "PRIMO TEMPO FINITO", "DEVRE ARASI", "PARUH WAKTU", "BABAK PERTAMA SELESAI",
        ),
        Cue.FULL_TIME to listOf(
            "FULL TIME", "FULL-TIME", "FULLTIME", "MATCH RESULT", "FINAL SCORE", "MAN OF THE MATCH", "MATCH STATS",
            "FIN DEL PARTIDO", "TIEMPO COMPLETO", "RESULTADO FINAL", "FIM DE JOGO", "TEMPO COMPLETO",
            "RESULTADO DA PARTIDA", "FIN DU MATCH", "TEMPS REGLEMENTAIRE", "RESULTAT FINAL", "RESULTAT DU MATCH",
            "SPIELENDE", "ABPFIFF", "ENDERGEBNIS", "FINE PARTITA", "RISULTATO FINALE", "FISCHIO FINALE",
            "MAC SONU", "MAC SONUCU", "SKOR AKHIR", "PERTANDINGAN SELESAI", "WAKTU PENUH", "HASIL PERTANDINGAN",
        ),
        Cue.KICK_OFF to listOf(
            "KICK OFF", "KICK-OFF", "KICKOFF",
            "SAQUE INICIAL", "SAQUE DE CENTRO", "PONTAPE INICIAL", "COUP D'ENVOI", "COUP D ENVOI",
            "ANSTOSS", "CALCIO D'INIZIO", "CALCIO D INIZIO", "BASLANGIC VURUSU", "TENDANGAN AWAL",
        ),
        Cue.PAUSED to listOf(
            "PAUSED", "RESUME", "QUIT MATCH", "RESTART MATCH",
            "PAUSA", "REANUDAR", "ABANDONAR PARTIDO", "REINICIAR PARTIDO",
            "PAUSADO", "RETOMAR", "ABANDONAR PARTIDA", "REINICIAR PARTIDA",
            "EN PAUSE", "REPRENDRE", "QUITTER LE MATCH", "RECOMMENCER LE MATCH",
            "PAUSIERT", "FORTSETZEN", "SPIEL VERLASSEN", "SPIEL NEU STARTEN",
            "IN PAUSA", "RIPRENDI", "ABBANDONA PARTITA", "RICOMINCIA PARTITA",
            "DURAKLATILDI", "DEVAM ET", "MACTAN AYRIL", "MACI YENIDEN BASLAT",
            "DIJEDA", "LANJUTKAN", "KELUAR PERTANDINGAN", "ULANGI PERTANDINGAN",
        ),
        Cue.LOADING to listOf(
            "LOADING",
            "CARGANDO", "CARREGANDO", "CHARGEMENT", "WIRD GELADEN", "CARICAMENTO", "YUKLENIYOR", "MEMUAT",
        ),
        Cue.MENU to listOf(
            "PLAY MATCH", "MY CLUB", "CAREER", "SETTINGS", "SQUAD", "TRANSFERS", "PLAYER DEVELOPMENT",
            "JUGAR PARTIDO", "MI CLUB", "CARRERA", "AJUSTES", "PLANTILLA", "FICHAJES",
            "JOGAR PARTIDA", "MEU CLUBE", "CARREIRA", "CONFIGURACOES", "TRANSFERENCIAS",
            "JOUER LE MATCH", "MON CLUB", "PARAMETRES", "EFFECTIF", "TRANSFERTS",
            "SPIEL STARTEN", "MEIN VEREIN", "KARRIERE", "EINSTELLUNGEN", "KADER",
            "GIOCA PARTITA", "IL MIO CLUB", "CARRIERA", "IMPOSTAZIONI", "TRASFERIMENTI",
            "MACA BASLA", "KULUBUM", "KARIYER", "AYARLAR", "KADRO", "TRANSFERLER",
            "MAINKAN PERTANDINGAN", "KLUB SAYA", "KARIR", "PENGATURAN", "SKUAD",
        ),
        // Any sign of online play makes the app refuse to act (offline-only product rule).
        Cue.ONLINE to listOf(
            "ONLINE", "LIVE EVENT", "DREAM LEAGUE LIVE", "DIVISION RIVALS", "MATCHMAKING", "OPPONENT FOUND", "PVP", "FRIEND MATCH", "ONLINE MATCH",
            "EN LINEA", "EN VIVO", "EMPAREJAMIENTO", "RIVAL ENCONTRADO", "EVENTO EN VIVO", "LIGA EN LINEA",
            "EVENTO AO VIVO", "AO VIVO", "ADVERSARIO ENCONTRADO", "OPONENTE ENCONTRADO",
            "EN LIGNE", "EVENEMENT EN DIRECT", "EN DIRECT", "ADVERSAIRE TROUVE",
            "GEGNER GEFUNDEN", "LIVE-EVENT", "SPIELERSUCHE", "GEGNERSUCHE",
            "IN LINEA", "EVENTO LIVE", "DAL VIVO", "AVVERSARIO TROVATO", "RICERCA AVVERSARIO",
            "CEVRIMICI", "CANLI ETKINLIK", "CANLI YAYIN", "RAKIP BULUNDU", "ESLESTIRME",
            "DARING", "ACARA LANGSUNG", "LAWAN DITEMUKAN", "MENCARI LAWAN",
        ),
        Cue.AD to listOf(
            "INSTALL", "ADVERTISEMENT", "SKIP AD", "REWARD IN",
            "INSTALAR", "ANUNCIO", "OMITIR ANUNCIO", "PUBLICIDAD",
            "PULAR ANUNCIO", "PUBLICIDADE", "RECOMPENSA EM",
            "INSTALLER", "PUBLICITE", "PASSER LA PUBLICITE", "RECOMPENSE DANS",
            "INSTALLIEREN", "WERBUNG", "WERBUNG UBERSPRINGEN", "BELOHNUNG IN",
            "INSTALLA", "PUBBLICITA", "SALTA PUBBLICITA", "RICOMPENSA TRA",
            "REKLAM", "REKLAMI GEC",
            "IKLAN", "LEWATI IKLAN", "HADIAH DALAM",
        ),
        Cue.REPLAY to listOf(
            "REPLAY",
            "REPETICION", "REPETICAO", "REDIFFUSION", "WIEDERHOLUNG", "TEKRAR OYNAT", "PUTAR ULANG",
        ),
        Cue.CONTINUE to listOf(
            "CONTINUE", "NEXT", "PROCEED", "TAP TO CONTINUE",
            "CONTINUAR", "SIGUIENTE", "TOCA PARA CONTINUAR",
            "SUIVANT", "WEITER", "AVANTI", "DEVAM", "LANJUT",
        ),
        Cue.CORNER to listOf("CORNER", "CORNER KICK", "SAQUE DE ESQUINA", "ESCANTEIO", "CORNER"),
        Cue.FREE_KICK to listOf("FREE KICK", "TIRO LIBRE", "FALTA", "COUP FRANC", "FREISTOSS", "CALCIO DI PUNIZIONE"),
        Cue.PENALTY to listOf("PENALTY", "PENALTY KICK", "PENALTI", "PENAL", "ELFMETER", "RIGORE"),
        Cue.THROW_IN to listOf("THROW IN", "THROW-IN", "SAQUE DE BANDA", "LATERAL", "TOUCHE", "EINWURF", "RIMESSA"),
        Cue.GOAL_KICK to listOf("GOAL KICK", "SAQUE DE META", "SAQUE DE PUERTA", "TIRO DE META", "ABSTOSS"),
    )

    private val diacritics = Regex("""\p{M}+""")
    private val spaces = Regex("""\s+""")

    private fun normalize(s: String): String =
        java.text.Normalizer.normalize(s.uppercase(), java.text.Normalizer.Form.NFD)
            .replace(diacritics, "")
            .replace(spaces, " ")
            .trim()

    private val cueRegexes: List<Pair<Cue, Regex>> = cueWords.map { (cue, words) ->
        val alt = words.map { normalize(it) }.distinct().joinToString("|") { Regex.escape(it) }
        cue to Regex("(?<![A-Z])(?:$alt)(?![A-Z])")
    }

    fun cues(text: String): Set<Cue> {
        val t = normalize(text)
        return cueRegexes.filter { (_, re) -> re.containsMatchIn(t) }.map { it.first }.toSet()
    }

    private val scoreRegex = Regex("""(?<!\d)(\d{1,2})\s*[-–:]\s*(\d{1,2})(?!\d)""")

    /** Parses "N - N" from the scoreboard text. Returns null if absent or ambiguous. */
    fun parseScore(text: String): ParsedScore? {
        val t = text.replace('O', '0').replace('o', '0')
        val matches = scoreRegex.findAll(t).toList()
        if (matches.size != 1) return null
        val (a, b) = matches[0].destructured
        val l = a.toInt()
        val r = b.toInt()
        if (l > 30 || r > 30) return null
        return ParsedScore(l, r)
    }

    private val timerRegex = Regex("""(?<!\d)(\d{1,3}):(\d{2})(?!\d)""")

    /** Parses a match clock "mm:ss" into seconds, or null. */
    fun parseClock(text: String): Int? {
        val m = timerRegex.find(text) ?: return null
        val (mm, ss) = m.destructured
        val s = ss.toInt()
        if (s >= 60) return null
        return mm.toInt() * 60 + s
    }

}
