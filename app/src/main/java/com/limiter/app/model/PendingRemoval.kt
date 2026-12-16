package com.limiter.app.model

/**
 * Represents a deferred removal request that matures after [effectiveAtMillis].
 *
 * Used uniformly across Monk Mode, Punishment Engine, and Usage Limit
 * with a mandatory 32-hour (1 day + 8 hours) delay.
 */
data class PendingRemoval(
    val packageName: String,
    val requestedAtMillis: Long,
    val effectiveAtMillis: Long
) {
    fun isMature(nowMillis: Long): Boolean = nowMillis >= effectiveAtMillis

    fun remainingMillis(nowMillis: Long): Long = (effectiveAtMillis - nowMillis).coerceAtLeast(0L)

    companion object {
        fun encodeMap(map: Map<String, PendingRemoval>): String {
            if (map.isEmpty()) return ""
            return map.values.joinToString(separator = "\n") { r ->
                "${r.packageName}|${r.requestedAtMillis}|${r.effectiveAtMillis}"
            }
        }

        fun decodeMap(raw: String): Map<String, PendingRemoval> {
            if (raw.isBlank()) return emptyMap()
            return raw.lines().filter { it.isNotBlank() }.mapNotNull { line ->
                val parts = line.split("|")
                if (parts.size != 3) return@mapNotNull null
                val pkg = parts[0].trim()
                val req = parts[1].toLongOrNull()
                val eff = parts[2].toLongOrNull()
                if (pkg.isBlank() || req == null || eff == null) return@mapNotNull null
                pkg to PendingRemoval(pkg, req, eff)
            }.toMap()
        }
    }
}
