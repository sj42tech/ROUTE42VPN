package io.github.sj42tech.route42.tunnel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProfileHealthCheckTest {
    @Test
    fun `only incomplete handover checks retry once and never mix results`() = kotlinx.coroutines.test.runTest {
        val good = ResolvedTunnelAddresses(
            publicIp = "203.0.113.10",
            directPublicIp = "198.51.100.10",
            tunnelSiteProbes = listOf(TunnelSiteProbe("Example", "https://example.test", true)),
            tunTcp = TunTcpStatus.PASSED,
        )
        val missingExit = good.copy(publicIp = null)
        val missingDirect = good.copy(directPublicIp = null)
        var calls = 0
        assertEquals(missingExit, checkVpnPath(false) { calls++; missingExit })
        assertEquals(1, calls)
        assertEquals(good, checkVpnPath(true) { calls++; good })
        assertEquals(2, calls)
        assertEquals(missingDirect, checkVpnPath(true) { if (++calls == 3) missingExit else missingDirect })
        assertEquals(4, calls)
        assertEquals(good, checkVpnPath(true) { if (++calls == 5) missingExit else good })
        assertEquals(6, calls)
    }

    @Test
    fun `returns ready when server is reachable but tunnel is not running`() {
        val grade = deriveProfileHealthGrade(
            tcpProbe = ProbeOutcome(reachable = true, latencyMs = 180),
            tlsProbe = ProbeOutcome(reachable = true, latencyMs = 320),
            tunnelState = TunnelState(),
            profileId = "profile-1",
        )

        assertEquals(ProfileHealthGrade.READY, grade)
        assertEquals(
            "Profile is ready to connect",
            summarizeProfileHealth(
                tcpProbe = ProbeOutcome(reachable = true, latencyMs = 180),
                tlsProbe = ProbeOutcome(reachable = true, latencyMs = 320),
                tunnelState = TunnelState(),
                profileId = "profile-1",
            ),
        )
    }

    @Test
    fun `returns broken when tcp probe fails`() {
        val grade = deriveProfileHealthGrade(
            tcpProbe = ProbeOutcome(reachable = false, errorMessage = "timeout"),
            tlsProbe = null,
            tunnelState = TunnelState(),
            profileId = "profile-1",
        )

        assertEquals(ProfileHealthGrade.BROKEN, grade)
        assertEquals(
            "Server is not reachable",
            summarizeProfileHealth(
                tcpProbe = ProbeOutcome(reachable = false, errorMessage = "timeout"),
                tlsProbe = null,
                tunnelState = TunnelState(),
                profileId = "profile-1",
            ),
        )
    }

    @Test
    fun `returns healthy when tunnel exit ip is detected`() {
        val grade = deriveProfileHealthGrade(
            tcpProbe = ProbeOutcome(reachable = true, latencyMs = 210),
            tlsProbe = ProbeOutcome(reachable = true, latencyMs = 450),
            tunnelState = TunnelState(
                status = TunnelStatus.RUNNING,
                tunTcp = TunTcpStatus.PASSED,
                profileId = "profile-1",
                publicIp = "203.0.113.10",
                directPublicIp = "198.51.100.10",
                tunnelSiteProbes = listOf(
                    TunnelSiteProbe(label = "Google", url = "https://google.test", reachable = true),
                    TunnelSiteProbe(label = "GitHub", url = "https://github.test", reachable = true),
                ),
            ),
            profileId = "profile-1",
        )

        assertEquals(ProfileHealthGrade.HEALTHY, grade)
        assertEquals(
            TunnelExitStatus.DETECTED,
            deriveTunnelExitStatus(
                tunnelState = TunnelState(
                    status = TunnelStatus.RUNNING,
                    tunTcp = TunTcpStatus.PASSED,
                    profileId = "profile-1",
                    publicIp = "203.0.113.10",
                    directPublicIp = "198.51.100.10",
                    tunnelSiteProbes = listOf(
                        TunnelSiteProbe(label = "Google", url = "https://google.test", reachable = true),
                        TunnelSiteProbe(label = "GitHub", url = "https://github.test", reachable = true),
                    ),
                ),
                profileId = "profile-1",
            ),
        )
    }

    @Test
    fun `returns degraded when tunnel exit matches direct ip`() {
        val grade = deriveProfileHealthGrade(
            tcpProbe = ProbeOutcome(reachable = true, latencyMs = 200),
            tlsProbe = ProbeOutcome(reachable = true, latencyMs = 300),
            tunnelState = TunnelState(
                status = TunnelStatus.RUNNING,
                tunTcp = TunTcpStatus.PASSED,
                profileId = "profile-1",
                publicIp = "198.51.100.10",
                directPublicIp = "198.51.100.10",
            ),
            profileId = "profile-1",
        )

        assertEquals(ProfileHealthGrade.DEGRADED, grade)
        assertTrue(
            summarizeProfileHealth(
                tcpProbe = ProbeOutcome(reachable = true, latencyMs = 200),
                tlsProbe = ProbeOutcome(reachable = true, latencyMs = 300),
                tunnelState = TunnelState(
                    status = TunnelStatus.RUNNING,
                    tunTcp = TunTcpStatus.PASSED,
                    profileId = "profile-1",
                    publicIp = "198.51.100.10",
                    directPublicIp = "198.51.100.10",
                ),
                profileId = "profile-1",
            ).contains("suspicious", ignoreCase = true),
        )
    }

    @Test
    fun `returns degraded when some popular tunnel sites are unreachable`() {
        val tunnelState = TunnelState(
            status = TunnelStatus.RUNNING,
            tunTcp = TunTcpStatus.PASSED,
            profileId = "profile-1",
            publicIp = "203.0.113.10",
            directPublicIp = "198.51.100.10",
            tunnelSiteProbes = listOf(
                TunnelSiteProbe(label = "Google", url = "https://google.test", reachable = true),
                TunnelSiteProbe(label = "GitHub", url = "https://github.test", reachable = false, detail = "timeout"),
            ),
        )

        val grade = deriveProfileHealthGrade(
            tcpProbe = ProbeOutcome(reachable = true, latencyMs = 220),
            tlsProbe = ProbeOutcome(reachable = true, latencyMs = 340),
            tunnelState = tunnelState,
            profileId = "profile-1",
        )

        assertEquals(ProfileHealthGrade.DEGRADED, grade)
        assertTrue(
            summarizeProfileHealth(
                tcpProbe = ProbeOutcome(reachable = true, latencyMs = 220),
                tlsProbe = ProbeOutcome(reachable = true, latencyMs = 340),
                tunnelState = tunnelState,
                profileId = "profile-1",
            ).contains("popular sites", ignoreCase = true),
        )
    }

    @Test
    fun `successful site and IP checks never mask a missing or failed TUN`() {
        val state = TunnelState(
            status = TunnelStatus.RUNNING,
            profileId = "active",
            publicIp = "203.0.113.10",
            directPublicIp = "198.51.100.10",
            tunnelSiteProbes = List(3) { TunnelSiteProbe("Site $it", "https://example.test", true) },
        )
        val tcp = ProbeOutcome(true)
        fun grade(value: TunnelState) = deriveProfileHealthGrade(tcp, null, value, "active")
        assertEquals(ProfileHealthGrade.DEGRADED, grade(state))
        assertEquals(ProfileHealthGrade.DEGRADED, grade(state.copy(tunTcp = TunTcpStatus.UNAVAILABLE)))
        assertEquals(ProfileHealthGrade.BROKEN, grade(state.copy(tunTcp = TunTcpStatus.FAILED)))
        val good = state.copy(tunTcp = TunTcpStatus.PASSED)
        assertEquals(ProfileHealthGrade.HEALTHY, grade(good))
        assertEquals(ProfileHealthGrade.DEGRADED, grade(good.copy(resolvingPublicIp = true)))
        assertEquals(ProfileHealthGrade.DEGRADED, grade(good.copy(directPublicIp = null)))
        assertEquals(ProfileHealthGrade.DEGRADED, grade(good.copy(tunnelSiteProbes = emptyList())))
        assertEquals(ProfileHealthGrade.READY, deriveProfileHealthGrade(tcp, null, good, "other"))
    }

    @Test
    fun `old results cannot survive handover or reconnect to the same profile`() {
        val stack = io.github.sj42tech.route42.model.TunStack.GVISOR
        val result = ResolvedTunnelAddresses(publicIp = "203.0.113.4", tunTcp = TunTcpStatus.PASSED)
        try {
            TunnelRuntime.setRunning("active", "Example", stack)
            val first = TunnelRuntime.state.value.checkId
            TunnelRuntime.finishCheck(first, result)
            assertEquals(TunTcpStatus.PASSED, TunnelRuntime.state.value.tunTcp)
            TunnelRuntime.requestCheck("active")
            assertEquals(null, TunnelRuntime.state.value.publicIp)
            assertEquals(TunTcpStatus.NOT_CHECKED, TunnelRuntime.state.value.tunTcp)
            val second = TunnelRuntime.state.value.checkId
            TunnelRuntime.finishCheck(first, result)
            assertTrue(TunnelRuntime.state.value.resolvingPublicIp)
            TunnelRuntime.setStopped()
            TunnelRuntime.setRunning("active", "Example", stack)
            TunnelRuntime.finishCheck(second, result)
            assertEquals(null, TunnelRuntime.state.value.publicIp)
            assertEquals(TunTcpStatus.NOT_CHECKED, TunnelRuntime.state.value.tunTcp)
        } finally {
            TunnelRuntime.setStopped()
        }
    }
}
