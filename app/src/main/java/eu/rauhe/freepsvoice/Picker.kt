package eu.rauhe.freepsvoice

/** Name-list helpers shared by the sensor and the action picker. */
object Picker {
    /** Editor order: most widely used first, so the noise identifies itself. */
    fun editorOrder(universe: Map<String, Int>): List<String> =
        universe.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }
            .thenBy { it.key.lowercase() }).map { it.key }

    /** Search over names, case-insensitive. */
    fun filter(names: List<String>, query: String): List<String> =
        if (query.isBlank()) names
        else names.filter { it.contains(query.trim(), ignoreCase = true) }
}
