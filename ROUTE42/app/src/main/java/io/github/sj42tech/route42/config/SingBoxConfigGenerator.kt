package io.github.sj42tech.route42.config

import io.github.sj42tech.route42.model.ConnectionProfile
import io.github.sj42tech.route42.model.ConnectionProfileWithRouting
import io.github.sj42tech.route42.model.AppRoutingMode
import io.github.sj42tech.route42.model.RoutingProfile
import io.github.sj42tech.route42.model.TunStack
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object SingBoxConfigGenerator {
    const val LocalProbeSocksTag = "app-socks"
    const val LocalProbeSocksPort = 39080
    const val EmptySelectedAppsMessage = "Select at least one app for Only selected apps use VPN"

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val JsonFormatter = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    fun generate(profile: ConnectionProfileWithRouting, stack: TunStack = TunStack.GVISOR): String =
        generate(profile.profile, profile.routingProfile, stack)

    fun generate(
        profile: ConnectionProfile,
        routingProfile: RoutingProfile,
        stack: TunStack = TunStack.GVISOR,
    ): String {
        validateAppRouting(routingProfile)
        val config = buildJsonObject {
            put("log", buildJsonObject {
                put("level", "info")
            })
            put("dns", buildDnsConfig(profile, routingProfile))
            put("inbounds", buildInbounds(profile, routingProfile, stack))
            put("outbounds", buildOutbounds(profile))
            put("route", buildRouteConfig(profile, routingProfile))
        }

        return JsonFormatter.encodeToString(JsonObject.serializer(), config)
    }

    private fun validateAppRouting(routingProfile: RoutingProfile) {
        if (routingProfile.appRoutingMode == AppRoutingMode.ONLY_SELECTED_APPS &&
            routingProfile.selectedAppPackages.isEmpty()
        ) {
            throw IllegalArgumentException(EmptySelectedAppsMessage)
        }
    }
}
