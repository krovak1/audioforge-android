package cz.marek.audioforge

import android.net.Uri
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class Station(val id: String, val name: String, val url: String, val tags: String, val logo: String, val cc: String, val country: String,
                   val codec: String, val bitrate: Int) {
    val sub get() = listOf(country, tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(3).joinToString(", "),
        listOf(codec, if (bitrate > 0) "$bitrate kb/s" else "").filter { it.isNotEmpty() }.joinToString(" ")).filter { it.isNotEmpty() }.joinToString(" · ")

    fun track() = Track(url, Track.RADIO, name, genre = id, logo = logo)
    fun json(): JSONObject = JSONObject().put("stationuuid", id).put("name", name).put("url_resolved", url).put("tags", tags).put("favicon", logo)
        .put("countrycode", cc).put("country", country).put("codec", codec).put("bitrate", bitrate)

    companion object {
        fun of(o: JSONObject) = Station(o.optString("stationuuid"), o.optString("name").trim().take(120).ifEmpty { "?" },
            o.optString("url_resolved").ifEmpty { o.optString("url") }, o.optString("tags"), o.optString("favicon"), o.optString("countrycode"),
            o.optString("country").let { if (it == "Czechia") "Česko" else it }, o.optString("codec").let { if (it == "UNKNOWN") "" else it },
            o.optInt("bitrate").let { if (it > 5000) it / 1000 else it })
    }
}

/** Rádia celého světa z otevřené databáze radio-browser.info. */
object Radio {
    val ORDERS = listOf("clickcount" to "Nejposlouchanější", "votes" to "Nejoblíbenější", "clicktrend" to "Na vzestupu", "name" to "Podle názvu", "bitrate" to "Podle kvality")
    val COUNTRIES = listOf("" to "Celý svět", "CZ" to "Česko", "SK" to "Slovensko", "PL" to "Polsko", "DE" to "Německo", "AT" to "Rakousko", "HU" to "Maďarsko",
        "GB" to "Velká Británie", "US" to "USA", "FR" to "Francie", "IT" to "Itálie", "ES" to "Španělsko", "NL" to "Nizozemsko", "BE" to "Belgie", "CH" to "Švýcarsko",
        "SE" to "Švédsko", "NO" to "Norsko", "FI" to "Finsko", "DK" to "Dánsko", "HR" to "Chorvatsko", "GR" to "Řecko", "UA" to "Ukrajina", "CA" to "Kanada",
        "BR" to "Brazílie", "MX" to "Mexiko", "AU" to "Austrálie", "JP" to "Japonsko")
    val GENRES = listOf("" to "Všechny žánry", "pop" to "Pop", "rock" to "Rock", "dance" to "Dance", "house" to "House", "techno" to "Techno", "trance" to "Trance",
        "hip hop" to "Hip hop", "jazz" to "Jazz", "classical" to "Klasika", "80s" to "80. léta", "90s" to "90. léta", "oldies" to "Oldies", "metal" to "Metal",
        "country" to "Country", "folk" to "Folk", "chillout" to "Chillout", "news" to "Zprávy", "children" to "Pro děti")
    private val hosts = mutableListOf("de1", "de2", "fi1").apply { shuffle() }

    fun favorites() = App.prefs.objects("radio_fav").map { Station.of(it) }

    fun toggle(s: Station) {
        val l = favorites()
        App.prefs.put("radio_fav", (if (l.any { it.url == s.url }) l.filter { it.url != s.url } else l + s).map { it.json() })
    }

    /** Stanice vestavěné v aplikaci pro případ, že databáze neodpovídá. */
    val builtin by lazy {
        Stations.CZ.trim().lines().map { it.split('|') }.map { Station(it[5], it[0], it[1], it[2], "", "CZ", "Česko", it[3], it[4].toInt()) }
    }

    fun search(q: String, cc: String, tag: String, order: String, offset: Int = 0, limit: Int = 100): List<Station> {
        var err: Exception = CloudError("Databáze rádií neodpovídá")
        for (h in hosts.toList()) try {
            val u = Uri.parse("https://$h.api.radio-browser.info/json/stations/search").buildUpon().appendQueryParameter("hidebroken", "true")
                .appendQueryParameter("limit", "$limit").appendQueryParameter("offset", "$offset").appendQueryParameter("order", order)
                .appendQueryParameter("reverse", if (order == "name") "false" else "true")
            if (q.isNotBlank()) u.appendQueryParameter("name", q.trim())
            if (cc.isNotEmpty()) u.appendQueryParameter("countrycode", cc)
            if (tag.isNotEmpty()) u.appendQueryParameter("tag", tag)
            Clouds.http.newCall(Request.Builder().url(u.build().toString()).build()).execute().use { r ->
                if (!r.isSuccessful) throw CloudError("Databáze rádií odpověděla chybou ${r.code}")
                val a = JSONArray(r.body!!.string())
                return (0 until a.length()).map { Station.of(a.getJSONObject(it)) }.filter { it.url.startsWith("http") }.distinctBy { it.url }
            }
        } catch (e: Exception) {
            err = e
            synchronized(hosts) { hosts.remove(h); hosts.add(h) }       // příště nejdřív jiný server
        }
        throw err
    }

    /** Databáze prosí o započtení poslechu, z toho se počítá oblíbenost. */
    fun click(id: String) {
        if (id.isNotEmpty()) runCatching { Clouds.http.newCall(Request.Builder().url("https://${hosts[0]}.api.radio-browser.info/json/url/${Uri.encode(id)}").build()).execute().close() }
    }
}
