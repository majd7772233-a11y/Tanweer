package com.magd.tanweer.data.simulations

internal object SimulationAssetPathPolicy {
    fun isAllowed(path: String): Boolean {
        if (path == "/catalog.json") return true
        if (!path.startsWith("/simulations/")) return false
        if (path.contains('\\') || path.contains('?') || path.contains('#') || path.contains('%')) return false
        val segments = path.removePrefix("/").split('/')
        return segments.size >= 4 &&
            segments.first() == "simulations" &&
            segments.all { it.isNotBlank() && it != "." && it != ".." &&
                it.matches(Regex("^[a-zA-Z0-9._-]+$")) }
    }

    fun isSafeIdentifier(value: String): Boolean =
        value.matches(Regex("^[a-zA-Z0-9_-]{1,100}$"))
}
