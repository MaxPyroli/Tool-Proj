package fr.panamedev.pochettes

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.log10

/** Une pochette proposée (album, single ou EP). */
data class Cover(
    val src: String,      // "deezer" ou "apple"
    val id: String,
    val title: String,
    val artist: String,
    val kind: String,     // album | single | ep
    val thumb: String,
    val full: String,
    val fans: Int,
    val pos: Int,
)

/** Cherche des pochettes chez Deezer et Apple (iTunes) à partir d'un titre d'album ou de single. */
object CoverSearch {
    private val sub = Executors.newFixedThreadPool(8)

    fun get(url: String, timeout: Int = 8000): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeout
        c.readTimeout = timeout
        c.setRequestProperty("User-Agent", "PochettesClavier/0.1")
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    private fun getText(url: String, timeout: Int = 8000) = String(get(url, timeout), Charsets.UTF_8)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private val accents = Regex("\\p{Mn}+")
    private val suffix = Regex("\\s*-\\s*(single|ep)\\s*$", RegexOption.IGNORE_CASE)
    private val notAlnum = Regex("[^a-z0-9]+")

    private fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(accents, "")
            .replace(suffix, "")
            .replace(notAlnum, " ")
            .trim()

    private fun deezer(term: String): List<Cover> {
        val d = JSONObject(getText("https://api.deezer.com/search/album?limit=25&q=${enc(term)}"))
        val arr = d.optJSONArray("data") ?: return emptyList()
        val n = minOf(arr.length(), 12)
        // popularité = nombre de fans (un appel par album, pour les 12 premiers)
        val fans = (0 until n).map { i ->
            val id = arr.getJSONObject(i).optLong("id")
            sub.submit(Callable {
                try {
                    JSONObject(getText("https://api.deezer.com/album/$id", 6000)).optInt("fans", 0)
                } catch (e: Exception) {
                    0
                }
            })
        }.map { it.get() }
        return (0 until n).map { i ->
            val a = arr.getJSONObject(i)
            Cover(
                src = "deezer",
                id = "d" + a.optLong("id"),
                title = a.optString("title"),
                artist = a.optJSONObject("artist")?.optString("name") ?: "",
                kind = a.optString("record_type", "album"),
                thumb = a.optString("cover_medium"),
                full = a.optString("cover_xl"),
                fans = fans[i],
                pos = i,
            )
        }.filter { it.thumb.isNotEmpty() && it.full.isNotEmpty() }
    }

    private fun apple(term: String): List<Cover> {
        val d = JSONObject(getText("https://itunes.apple.com/search?media=music&entity=album&limit=25&country=fr&term=${enc(term)}"))
        val arr = d.optJSONArray("results") ?: return emptyList()
        val n = minOf(arr.length(), 12)
        return (0 until n).mapNotNull { i ->
            val a = arr.getJSONObject(i)
            val name = a.optString("collectionName")
            val art = a.optString("artworkUrl100")
            if (name.isEmpty() || art.isEmpty()) return@mapNotNull null
            Cover(
                src = "apple",
                id = "a" + a.optLong("collectionId"),
                title = name.replace(suffix, ""),
                artist = a.optString("artistName"),
                kind = if (Regex("- single$", RegexOption.IGNORE_CASE).containsMatchIn(name)) "single"
                else if (Regex("- ep$", RegexOption.IGNORE_CASE).containsMatchIn(name)) "ep" else "album",
                thumb = art.replace("100x100bb", "300x300bb"),
                full = art.replace("100x100bb", "1000x1000bb"),
                fans = 0,
                pos = i,
            )
        }
    }

    /** Titre exact d'abord, puis popularité (Deezer), puis ordre de la source ; sans doublons. */
    private fun rank(list: List<Cover>, title: String): List<Cover> {
        val nt = norm(title)
        val words = nt.split(" ").filter { it.isNotEmpty() }
        val seen = HashSet<String>()
        return list
            .map { r ->
                var s = 0.0
                val rt = norm(r.title)
                if (rt == nt) s += 1000 else if (rt.startsWith(nt)) s += 300
                // le texte tapé peut contenir aussi l'artiste : on récompense les mots retrouvés (titre + artiste)
                val hay = rt + " " + norm(r.artist)
                s += 1500.0 * words.count { hay.contains(it) } / maxOf(1, words.size)
                s += log10(1.0 + r.fans) * 60
                s -= r.pos * 4
                r to s
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .filter { seen.add(norm(it.title) + "|" + norm(it.artist)) }
    }

    class Result(val covers: List<Cover>, val warning: String?)

    /** Lance Deezer et Apple en même temps. Si Apple échoue, on garde Deezer (et inversement). */
    fun search(term: String): Result {
        val dz = sub.submit(Callable { deezer(term) })
        val ap = sub.submit(Callable { apple(term) })
        var all = emptyList<Cover>()
        var failed = 0
        try { all = all + dz.get() } catch (e: Exception) { failed++ }
        try { all = all + ap.get() } catch (e: Exception) { failed++ }
        if (failed == 2) throw IOException("Pas de connexion")
        return Result(rank(all, term), if (failed == 1) "Une des deux sources ne répond pas" else null)
    }
}
