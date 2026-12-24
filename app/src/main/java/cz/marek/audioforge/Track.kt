package cz.marek.audioforge

import java.text.Normalizer
import java.util.Locale

/** Skladba. id = adresa: content://… (telefon), dav://účet/cesta (cloud), http… (rádio). Čas v ms. */
data class Track(
    val id: String, val src: String = LOCAL, val title: String = "", val artist: String = "", val album: String = "",
    val albumArtist: String = "", val duration: Long = 0, val trackNo: Int = 0, val discNo: Int = 0, val year: String = "",
    val genre: String = "", val dir: String = "", val size: Long = 0, val mtime: Long = 0, val added: Long = 0,
    val plays: Int = 0, val last: Long = 0, val tagged: Boolean = true,
    /** V souboru chybí interpret nebo název. */ val bare: Boolean = false, val logo: String = "",
    /** Má srdíčko. */ val fav: Boolean = false,
) {
    val live get() = src == RADIO
    val cloud get() = src != LOCAL && src != RADIO

    /** Skladby jednoho alba mají společný obal, stačí ho načíst jednou. */
    val coverKey: String get() = if (album.isNotEmpty()) "$src|$dir|${fold(album)}" else id
    val search: String by lazy(LazyThreadSafetyMode.NONE) { fold("$title $artist $album $albumArtist $genre $year") }

    companion object {
        const val LOCAL = "local"
        const val RADIO = "radio"
    }
}

private val MARKS = Regex("\\p{Mn}+")

/** Bez diakritiky a malými písmeny – „Zluty kun“ najde „Žlutý kůň“. */
fun fold(s: String): String =
    if (s.all { it.code < 128 }) s.lowercase(Locale.ROOT)
    else MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)

private val DIGITS = Regex("\\d+")

/** Řazení názvů souborů: 2 před 10. */
fun natural(s: String): String = DIGITS.replace(fold(s)) { it.value.padStart(8, '0') }

val AUDIO_EXT = setOf("mp3", "flac", "ogg", "oga", "opus", "m4a", "m4b", "aac", "wav", "mka", "amr", "3gp", "mp4a", "weba")

fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in AUDIO_EXT

private val NUMBERED = Regex("^[-–\\s]*(\\d{1,3})(?:\\s*[.\\-]\\s*|\\s+)(?=\\D)(.+)$")

/** Interpret, název a číslo z názvu souboru, když chybí značky. */
fun guess(file: String): Triple<String, String, Int> {
    var stem = file.substringBeforeLast('.').replace('_', ' ').trim()
    var no = 0
    NUMBERED.find(stem)?.let { no = it.groupValues[1].toInt(); stem = it.groupValues[2].trim() }
    val i = stem.indexOf(" - ")
    return if (i > 0) Triple(stem.substring(0, i).trim(), stem.substring(i + 3).trim(), no) else Triple("", stem, no)
}

fun fmt(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun plural(n: Int) = "$n " + when {
    n == 1 -> "skladba"
    n in 2..4 -> "skladby"
    else -> "skladeb"
}
