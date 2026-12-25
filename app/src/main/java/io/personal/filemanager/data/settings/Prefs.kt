package io.personal.filemanager.data.settings

enum class RecentSort(val title: String) {
    ADDED("По дате добавления"),
    MODIFIED("По дате изменения"),
    SIZE("По размеру"),
    NAME("По имени"),
}

enum class BrowserSort(val title: String) {
    NAME("По имени"),
    DATE("По дате изменения"),
    SIZE("По размеру"),
    TYPE("По типу"),
}

data class BrowserPrefs(
    val sort: BrowserSort = BrowserSort.NAME,
    val descending: Boolean = false,
    val showHidden: Boolean = false,
)

/** Stable persisted identifiers; the approved blue graphite remains the default. */
enum class NexusTheme(val title: String) {
    NEXUS_FLUID("Nexus Fluid"),
    OBSIDIAN("Obsidian · графит"),
    DEEP_OCEAN("Deep Ocean · тёмный петроль");

    companion object {
        fun fromKey(key: String?): NexusTheme = entries.firstOrNull { it.name == key } ?: NEXUS_FLUID
    }
}
