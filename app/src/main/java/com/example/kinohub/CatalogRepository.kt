package com.example.kinohub

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class CatalogRepository(private val store: AppStore) {

    fun loadAll(): List<MediaItem> {
        val result = ArrayList<MediaItem>()

        // 1. Пользовательский JSON-каталог (если добавлен)
        val jsonUrl = store.getJsonCatalogUrl()
        if (jsonUrl.isNotBlank()) {
            runCatching { parseJsonCatalog(httpGet(jsonUrl)) }.getOrNull()?.let { result.addAll(it) }
        }

        // 2. Реальные фильмы, сериалы и аниме/мультфильмы из Internet Archive (с обложками)
        val movies = runCatching {
            fetchArchiveQuery(
                query = "collection:feature_films AND mediatype:movies AND format:MPEG4",
                type = MediaType.MOVIE,
                genreLabel = "Фильм",
                rows = 36
            )
        }.getOrDefault(emptyList())
        result.addAll(movies)

        val series = runCatching {
            fetchArchiveQuery(
                query = "collection:classic_tv AND mediatype:movies AND format:MPEG4",
                type = MediaType.SERIES,
                genreLabel = "Сериал",
                rows = 24
            )
        }.getOrDefault(emptyList())
        result.addAll(series)

        val anime = runCatching {
            fetchArchiveQuery(
                query = "(collection:animationandcartoons OR subject:anime) AND mediatype:movies AND format:MPEG4",
                type = MediaType.ANIME,
                genreLabel = "Анимация / Аниме",
                rows = 28
            )
        }.getOrDefault(emptyList())
        result.addAll(anime)

        // 3. Резервные открытые фильмы Blender с постерами (всегда доступны)
        result.addAll(openBlenderMovies())

        // 4. Бесплатные IPTV-каналы с логотипами (iptv-org)
        val customM3u = store.getM3uUrl()
        if (customM3u.isNotBlank()) {
            runCatching { parseM3uPlaylist(httpGet(customM3u), limit = 120) }
                .getOrNull()?.let { result.addAll(it) }
        } else {
            val ruChannels = runCatching {
                parseM3uPlaylist(httpGet("https://iptv-org.github.io/iptv/languages/rus.m3u"), limit = 40)
            }.getOrDefault(emptyList())
            result.addAll(ruChannels)

            val movieChannels = runCatching {
                parseM3uPlaylist(httpGet("https://iptv-org.github.io/iptv/categories/movies.m3u"), limit = 25)
            }.getOrDefault(emptyList())
            result.addAll(movieChannels)
        }

        // Убираем дубликаты по id
        val unique = LinkedHashMap<String, MediaItem>()
        for (item in result) {
            if (!unique.containsKey(item.id)) unique[item.id] = item
        }
        return unique.values.toList()
    }

    fun searchArchive(rawQuery: String): List<MediaItem> {
        val q = rawQuery.trim()
        if (q.isEmpty()) return emptyList()
        val safe = q.replace("\"", "").replace("'", "")
        val query = "(title:($safe) OR subject:($safe)) AND mediatype:movies AND format:MPEG4"
        return runCatching {
            fetchArchiveQuery(query, MediaType.MOVIE, "Поиск", rows = 28)
        }.getOrDefault(emptyList())
    }

    fun resolveArchiveEpisodes(archiveId: String): List<Episode> {
        if (archiveId.isBlank()) return emptyList()
        return runCatching {
            val raw = httpGet("https://archive.org/metadata/$archiveId")
            val json = JSONObject(raw)
            val files = json.optJSONArray("files") ?: return emptyList()

            val mp4s = ArrayList<Pair<String, Long>>()
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                val name = f.optString("name").trim()
                if (!name.endsWith(".mp4", ignoreCase = true)) continue
                val fmt = f.optString("format").lowercase()
                if (fmt.contains("thumb") || name.contains("sample", ignoreCase = true)) continue
                val size = f.optString("size").toLongOrNull() ?: 0L
                mp4s.add(name to size)
            }

            if (mp4s.isEmpty()) return emptyList()

            val large = mp4s.filter { it.second >= 1_000_000L }
            val candidates = (if (large.isNotEmpty()) large else mp4s)
                .distinctBy { it.first }
                .sortedBy { it.first.lowercase() }
                .take(40)

            candidates.mapIndexed { idx, (name, _) ->
                val encodedPath = name.split("/").joinToString("/") { seg ->
                    URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
                }
                val cleanTitle = name.substringAfterLast("/").substringBeforeLast(".")
                    .replace("_", " ")
                    .replace(".", " ")
                    .trim()
                Episode(
                    number = idx + 1,
                    title = cleanTitle.ifBlank { "Видео ${idx + 1}" },
                    streamUrl = "https://archive.org/download/$archiveId/$encodedPath"
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun fetchArchiveQuery(
        query: String,
        type: MediaType,
        genreLabel: String,
        rows: Int
    ): List<MediaItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://archive.org/advancedsearch.php" +
            "?q=$encoded" +
            "&fl[]=identifier&fl[]=title&fl[]=description&fl[]=year&fl[]=downloads" +
            "&sort[]=downloads+desc&rows=$rows&page=1&output=json"

        val json = JSONObject(httpGet(url))
        val docs = json.optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        val palette = arrayOf("#1D4ED8", "#7C3AED", "#047857", "#B45309", "#BE185D", "#0369A1")
        val list = ArrayList<MediaItem>()

        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val id = doc.optString("identifier").trim()
            if (id.isEmpty()) continue
            val title = optText(doc, "title").ifBlank { id }
            val desc = optText(doc, "description")
                .ifBlank { "Открытый контент из коллекции Internet Archive ($genreLabel)." }
                .take(420)
            val year = doc.optString("year").take(4).toIntOrNull() ?: 0
            val downloads = doc.optLong("downloads", 0L)
            val rating = when {
                downloads > 500_000L -> 8.6
                downloads > 150_000L -> 8.1
                downloads > 50_000L -> 7.6
                downloads > 10_000L -> 7.2
                else -> 6.8
            }

            list.add(
                MediaItem(
                    id = "ia_$id",
                    title = title,
                    type = type,
                    year = year,
                    rating = rating,
                    genre = genreLabel,
                    country = "Archive.org",
                    duration = if (type == MediaType.SERIES) "Серии" else "Онлайн",
                    quality = "MP4",
                    description = desc,
                    posterUrl = "https://archive.org/services/img/$id",
                    archiveId = id,
                    accentHex = palette[i % palette.size]
                )
            )
        }
        return list
    }

    private fun optText(obj: JSONObject, key: String): String {
        val raw = obj.opt(key) ?: return ""
        val joined = when (raw) {
            is JSONArray -> (0 until raw.length()).joinToString(" ") { raw.optString(it) }
            else -> raw.toString()
        }
        return joined.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim()
    }

    private fun httpGet(startUrl: String): String {
        var current = startUrl
        repeat(5) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 12000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: error("Empty redirect")
                    current = URL(URL(current), loc).toString()
                } else if (code in 200..299) {
                    return BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                        it.readText()
                    }
                } else {
                    error("HTTP $code")
                }
            } finally {
                conn.disconnect()
            }
        }
        error("Too many redirects")
    }

    private fun parseJsonCatalog(raw: String): List<MediaItem> {
        val trimmed = raw.trim()
        val array = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONObject(trimmed).optJSONArray("items") ?: JSONArray()
        }
        val list = ArrayList<MediaItem>()
        val palette = arrayOf("#2563EB", "#7C3AED", "#DB2777", "#059669", "#D97706", "#0891B2")

        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val title = obj.optString("title").trim()
            if (title.isEmpty()) continue

            val type = when (obj.optString("type", "movie").lowercase()) {
                "series", "show" -> MediaType.SERIES
                "anime", "animation", "cartoon" -> MediaType.ANIME
                "channel", "tv", "iptv" -> MediaType.CHANNEL
                else -> MediaType.MOVIE
            }
            val episodes = ArrayList<Episode>()
            val epArr = obj.optJSONArray("episodes")
            if (epArr != null) {
                for (j in 0 until epArr.length()) {
                    val eo = epArr.optJSONObject(j) ?: continue
                    val stream = eo.optString("streamUrl").trim()
                    if (stream.isEmpty()) continue
                    episodes.add(
                        Episode(
                            number = eo.optInt("number", j + 1),
                            title = eo.optString("title", "Серия ${j + 1}"),
                            streamUrl = stream
                        )
                    )
                }
            }
            val streamUrl = obj.optString("streamUrl").trim()
            if (streamUrl.isEmpty() && episodes.isEmpty()) continue

            list.add(
                MediaItem(
                    id = obj.optString("id", "json_${title.hashCode()}_$i"),
                    title = title,
                    type = type,
                    year = obj.optInt("year", 2026),
                    rating = obj.optDouble("rating", 7.5),
                    genre = obj.optString("genre", "Каталог"),
                    country = obj.optString("country", ""),
                    duration = obj.optString("duration", ""),
                    quality = obj.optString("quality", "HD"),
                    description = obj.optString("description", "Из пользовательского JSON-каталога."),
                    posterUrl = obj.optString("posterUrl", ""),
                    streamUrl = streamUrl,
                    episodes = episodes,
                    accentHex = palette[i % palette.size]
                )
            )
        }
        return list
    }

    private fun parseM3uPlaylist(raw: String, limit: Int): List<MediaItem> {
        val list = ArrayList<MediaItem>()
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val palette = arrayOf("#0284C7", "#0D9488", "#4F46E5", "#9333EA", "#C026D3")

        var currentTitle = ""
        var currentGroup = "ТВ"
        var currentLogo = ""
        var idx = 0

        for (line in lines) {
            if (list.size >= limit) break
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    currentTitle = line.substringAfterLast(",", "").trim()
                    currentGroup = extractAttr(line, "group-title").ifBlank { "ТВ" }
                    currentLogo = extractAttr(line, "tvg-logo")
                }
                line.startsWith("#") -> Unit
                line.startsWith("http://", true) || line.startsWith("https://", true) -> {
                    val name = currentTitle.ifBlank { "Канал ${idx + 1}" }
                    list.add(
                        MediaItem(
                            id = "m3u_${line.hashCode()}",
                            title = name,
                            type = MediaType.CHANNEL,
                            year = 2026,
                            rating = 0.0,
                            genre = currentGroup,
                            country = "IPTV",
                            duration = "LIVE",
                            quality = if (line.contains("m3u8", true)) "HLS" else "HD",
                            description = "Бесплатный публичный поток ($currentGroup).",
                            posterUrl = currentLogo,
                            streamUrl = line,
                            accentHex = palette[idx % palette.size]
                        )
                    )
                    idx++
                    currentTitle = ""
                    currentGroup = "ТВ"
                    currentLogo = ""
                }
            }
        }
        return list
    }

    private fun extractAttr(extInf: String, attr: String): String {
        val regex = Regex("$attr=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        return regex.find(extInf)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun openBlenderMovies(): List<MediaItem> = listOf(
        MediaItem(
            id = "open_big_buck_bunny",
            title = "Big Buck Bunny",
            type = MediaType.ANIME,
            year = 2008,
            rating = 7.9,
            genre = "3D Мультфильм",
            country = "Нидерланды",
            duration = "10 мин",
            quality = "FHD",
            description = "Открытый анимационный короткометражный фильм Blender Foundation.",
            posterUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/BigBuckBunny.jpg",
            streamUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
            accentHex = "#047857"
        ),
        MediaItem(
            id = "open_sintel",
            title = "Sintel",
            type = MediaType.ANIME,
            year = 2010,
            rating = 8.6,
            genre = "Фэнтези, Анимация",
            country = "Нидерланды",
            duration = "15 мин",
            quality = "FHD",
            description = "Девушка отправляется на поиски похищенного дракончика. Открытый фильм Blender Foundation.",
            posterUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/Sintel.jpg",
            streamUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/Sintel.mp4",
            accentHex = "#B45309"
        ),
        MediaItem(
            id = "open_tears_of_steel",
            title = "Tears of Steel",
            type = MediaType.MOVIE,
            year = 2012,
            rating = 8.3,
            genre = "Фантастика",
            country = "Нидерланды",
            duration = "12 мин",
            quality = "FHD",
            description = "Футуристический Амстердам и борьба с роботами. Открытый фильм Blender Foundation.",
            posterUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/TearsOfSteel.jpg",
            streamUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/TearsOfSteel.mp4",
            accentHex = "#1D4ED8"
        ),
        MediaItem(
            id = "open_elephants_dream",
            title = "Elephants Dream",
            type = MediaType.ANIME,
            year = 2006,
            rating = 7.4,
            genre = "Фантастика, Анимация",
            country = "Нидерланды",
            duration = "11 мин",
            quality = "HD",
            description = "Первый открытый анимационный фильм Blender Foundation.",
            posterUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/ElephantsDream.jpg",
            streamUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ElephantsDream.mp4",
            accentHex = "#6D28D9"
        )
    )

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 12; AndroidTV) KinoHubTV/2.0"
    }
}
