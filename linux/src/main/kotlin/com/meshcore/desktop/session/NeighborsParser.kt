package com.meshcore.desktop.session

/**
 * Textausgabe von `neighbors` (MeshCore/ZephCore `formatNeighborsReply`): je Nachbar `<id-hex8>:<sek_her>:<snr×4>`,
 * neuester zuerst, `-none-` wenn leer.
 *
 * Über USB direkt kommt das als Konsolen-Text, z. B.
 * ```
 * neighbors
 *   -> a1b2c3d4:42:30
 * 0f0e0d0c:3600:-22
 * ```
 * – also mit Echo, `->`-Pfeil nur vor der ersten Zeile, ggf. `>`-Prompt, `\r` und eingestreuten Log-Zeilen.
 * Über LoRa (Companion) dieselben Zeilen ohne Pfeil. Alles, was nicht dem Muster entspricht, wird verworfen.
 */
object NeighborsParser {
    private val LINE = Regex("""^(?:->\s*)?(?:>\s*)?([0-9A-Fa-f]{4,64}):\s*(\d{1,10}):\s*(-?\d{1,4})\s*$""")

    fun parse(reply: String): List<Neighbor> = reply.split('\n', '\r')
        .map { it.trim() }
        .mapNotNull { line ->
            val m = LINE.find(line) ?: return@mapNotNull null
            val (key, secs, snr4) = m.destructured
            Neighbor(
                keyPrefix = key.lowercase(),
                heardSecondsAgo = secs.toLongOrNull(),
                snr = snr4.toIntOrNull()?.let { it / 4.0 },
                raw = line.removePrefix("->").trim().removePrefix(">").trim()
            )
        }
        .distinctBy { it.keyPrefix }
}
