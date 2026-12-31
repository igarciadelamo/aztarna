package es.igarciadelamo.aztarna.core.data

/**
 * What `/v1/app-version` tells the app to do (PRODUCT.md §5). The server decides; the app only maps
 * the code. A code this version does not know is [NONE], so a newer server cannot lock an old app
 * out by accident.
 */
enum class UpdateAction {
    FORCE_UPDATE,
    SUGGEST_UPDATE,
    NONE,
    ;

    companion object {
        fun of(code: String?): UpdateAction = entries.firstOrNull { it.name == code } ?: NONE
    }
}
