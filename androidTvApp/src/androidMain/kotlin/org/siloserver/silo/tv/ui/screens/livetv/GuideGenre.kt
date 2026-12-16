package org.siloserver.silo.tv.ui.screens.livetv

// IDs are persisted in both guide caches. Zero means no recognized program tag.
// Prefer specific tags over generic ones such as "Series" in either feed order.
internal enum class GuideGenre(val id: Int) {
    Children(1), Documentary(2), Movies(3), Sports(4), News(5), Music(6), Entertainment(7);

    companion object {
        private val byId = entries.associateBy { it.id }
        fun fromId(id: Int) = byId[id]

        private fun category(tag: String): GuideGenre? = when (tag.trim().lowercase()) {
            "children", "children's", "kids", "kids & family", "children's programming", "preschool" -> Children
            "documentary", "documentaries", "docuseries", "nature", "science", "history", "education", "educational" -> Documentary
            "movie", "movies", "film", "films", "feature film", "tv movie", "cinema" -> Movies
            "sports", "sport", "sports event", "sports non-event", "sports news", "sports talk",
            "football", "soccer", "baseball", "basketball", "hockey", "ice hockey", "tennis", "golf",
            "auto racing", "motorsports", "boxing", "wrestling", "rugby", "cricket", "college football",
            "college basketball", "nfl football", "nba basketball", "nhl hockey", "mlb baseball" -> Sports
            "news", "newscast", "news special", "newsmagazine", "current affairs", "news & current affairs",
            "politics", "weather", "public affairs", "business news", "local news", "national news" -> News
            "music", "music special", "music video", "music videos", "concert", "musical" -> Music
            "entertainment", "series", "mini-series", "tv series", "drama", "comedy", "sitcom", "reality", "reality tv",
            "game show", "talk", "talk show", "competition reality", "variety", "soap", "comedy drama", "crime drama" -> Entertainment
            else -> null
        }

        fun parse(value: String): GuideGenre? {
            if (value.length > 256) return null
            category(value)?.let { return it }
            return value.split(',', ';', '|', '/').mapNotNull(::category).minOrNull()
        }
    }
}

internal fun GuideGenre?.including(other: GuideGenre?): GuideGenre? =
    if (this == null || (other != null && other < this)) other else this
