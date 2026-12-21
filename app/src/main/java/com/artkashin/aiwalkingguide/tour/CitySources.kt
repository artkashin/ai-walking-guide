package com.artkashin.aiwalkingguide.tour

import org.json.JSONObject

/** Reviewed entries bundled with the app. Source URLs are attribution, never fetch instructions. */
internal class CitySources(json: String) {
    private val entries = JSONObject(json).let { root ->
        require(root.getString("city") == "DK-Odense")
        val rows = root.getJSONArray("places")
        List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val names = row.getJSONArray("names")
            val poi = Poi(row.getString("id"), row.getString("title"),
                Position(row.getDouble("lat"), row.getDouble("lon")),
                row.getString("facts"), row.getString("source"))
            require(poi.position.distance(Position(55.396, 10.39)) < 10000)
            poi to List(names.length()) { names.getString(it) }
        }
    }

    fun catalogue() = entries.map { it.first to it.second }

    fun nearby(position: Position, discovered: List<Poi>): List<Poi> {
        val result = discovered.toMutableList()
        for ((entry, names) in entries) {
            if (position.distance(entry.position) > 2000) continue
            val matches = result.filter { other ->
                other.id == entry.id || entry.id in other.aliases ||
                    (!(entry.id.startsWith("wd:") && other.id.startsWith("wd:")) &&
                        other.position.distance(entry.position) <= 60 &&
                        (names + entry.title).any { it.equals(other.title, ignoreCase = true) })
            }
            // Prefer a usable Wikipedia article over a short guidebook entry.
            val preferred = if (entry.source.startsWith("https://www.visitodense.dk/")) entry else
                matches.firstOrNull { !WalkEditor.reject(it.extract) && it.extract.length >= 100 } ?: entry
            result.removeAll(matches.toSet())
            val aliases = matches.flatMap { it.aliases + it.id }.toSet() + entry.id
            result.add(preferred.copy(aliases = aliases - preferred.id))
        }
        return result
    }
}

internal fun Poi.sourceLabel() = when {
    source.startsWith("https://coworkingplus.dk/") -> "Coworking Plus · Оденсе"
    source.startsWith("guide-pack:") -> "Местная достопримечательность"
    source.startsWith("https://www.visitodense.dk/") -> "VisitOdense · Оденсе"
    source.startsWith("https://en.wikivoyage.org/") -> "Wikivoyage · Оденсе · CC BY-SA 4.0"
    else -> "Wikipedia · CC BY-SA"
}
