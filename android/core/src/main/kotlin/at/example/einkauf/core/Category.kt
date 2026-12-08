package at.example.einkauf.core

/** Fixed categories; declaration order is the order in the shop (SPEC §4). */
enum class Category(val apiValue: String) {
    OBST_GEMUESE("obst_gemuese"),
    BROT_BACKWAREN("brot_backwaren"),
    MILCHPRODUKTE("milchprodukte"),
    FLEISCH_FISCH("fleisch_fisch"),
    TIEFKUEHL("tiefkuehl"),
    VORRAT("vorrat"),
    GETRAENKE("getraenke"),
    SUESSES_SNACKS("suesses_snacks"),
    DROGERIE("drogerie"),
    SONSTIGES("sonstiges"),
    ;

    companion object {
        fun fromApi(value: String?): Category = entries.firstOrNull { it.apiValue == value } ?: SONSTIGES
    }
}
