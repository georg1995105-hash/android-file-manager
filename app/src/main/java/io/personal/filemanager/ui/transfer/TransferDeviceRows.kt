package io.personal.filemanager.ui.transfer

import java.util.Locale

internal data class TransferDeviceRow(
    val pin: String,
    val name: String,
    val endpoint: String?,
    val selected: Boolean,
)

/** Only verified certificates join advertisements to a trusted row; a label or an IP alone cannot. */
internal fun transferDeviceRows(
    namesToPins: Map<String, String>,
    verifiedByAddress: Map<String, String>,
    liveAddresses: Collection<String>,
    selectedPin: String?,
    selectedName: String,
): List<TransferDeviceRow> {
    val live = liveAddresses.toHashSet()
    val endpoints = verifiedByAddress.entries.filter { it.key in live }
        .groupBy({ it.value }, { it.key })
    // Keep an identical order while a receiver switches interface, disappears, or is selected.
    val names = linkedMapOf<String, String>()
    namesToPins.entries.sortedWith(compareBy({ it.key.lowercase(Locale.ROOT) }, { it.key }, { it.value }))
        .forEach { (name, pin) -> names.putIfAbsent(pin, name) }
    if (selectedPin != null && selectedName.isNotBlank()) names.putIfAbsent(selectedPin, selectedName)
    return names.map { (pin, name) -> TransferDeviceRow(pin, name, endpoints[pin]?.minOrNull(), pin == selectedPin) }
}

/** Keep currently reachable or selected peers above a collapsed list of inactive remembered identities. */
internal fun transferVisibleRows(rows: List<TransferDeviceRow>, showOffline: Boolean): List<TransferDeviceRow> {
    val (active, inactive) = rows.partition { it.endpoint != null || it.selected }
    return if (showOffline) active + inactive else active
}
