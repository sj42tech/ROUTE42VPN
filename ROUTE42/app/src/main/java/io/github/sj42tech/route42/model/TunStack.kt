package io.github.sj42tech.route42.model

import kotlinx.serialization.Serializable

@Serializable
enum class TunStack(val configValue: String, val label: String) {
    GVISOR("gvisor", "gVisor"),
    SYSTEM("system", "System"),
}
