package io.github.sj42tech.route42

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import io.github.sj42tech.route42.tunnel.TunnelRuntime
import io.github.sj42tech.route42.tunnel.TunTcpStatus
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class TunnelConnectSmokeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun awaitProfiles() {
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithText("Import").assertIsDisplayed() }.isSuccess
        }
    }

    @Test
    fun importsRealityProfileAndReachesRunningState() {
        val link = requireLiveBaselineLink()
        val benchmark = readInstrumentationArgument("route42.benchmark_stack")
        if (benchmark != null) {
            require(benchmark in listOf("gVisor", "System"))
            composeRule.onNodeWithText("Settings").performClick()
            composeRule.onNodeWithText(benchmark).performClick()
            composeRule.onNodeWithText("Done").performClick()
        }
        importProfile(link)
        composeRule.onNodeWithText("Connect").performClick()

        assertRealTunnelConnected(link)
        if (benchmark != null) benchmarkVpn(benchmark)
    }

    @Test
    fun runsLinkHealthCheckFromProfileScreen() {
        importProfile(requireLiveBaselineLink())
        composeRule.onNodeWithText("Details").performClick()
        composeRule.onNodeWithText("Run Check").assertIsDisplayed().performClick()

        composeRule.waitUntil(timeoutMillis = 20_000) {
            runCatching {
                composeRule.onNodeWithText("Server TCP: reachable", substring = true).assertIsDisplayed()
            }.isSuccess
        }

        composeRule.onNodeWithText("Profile is ready to connect").assertIsDisplayed()
        composeRule.onNodeWithText("Server TCP: reachable", substring = true).assertIsDisplayed()
    }

    @Test
    fun rejectsBrokenRealityLinkOnImportScreen() {
        composeRule.onNodeWithText("Import").assertIsDisplayed().performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput(ExampleBrokenRealityLink)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("Reality link is missing SNI").assertIsDisplayed() }.isSuccess
        }
        composeRule.onAllNodesWithText("Save Profile").assertCountEquals(0)
    }

    @Test
    fun sharesRuLocalPresetAcrossTwoProfilesAndConnects() {
        val shared = requireInstrumentationArgument("route42.shared_live_link")
        importProfile(requireLiveBaselineLink())
        composeRule.onNodeWithText("Choose Routing Profile").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Create RU + Local Profile").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("Preset: RU + Local").assertIsDisplayed() }.isSuccess
        }

        composeRule.onNodeWithText("Back").performClick()
        importProfile(shared)
        composeRule.onNodeWithText("Choose Routing Profile").assertIsDisplayed().performClick()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Rule (RU + Local)"))
        composeRule.onNodeWithText("Use Rule", substring = true).assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("Shared with", substring = true).assertIsDisplayed() }.isSuccess
        }
        composeRule.onNodeWithText("Preset: RU + Local").assertIsDisplayed()
        composeRule.onNodeWithText("Connect").performClick()

        assertRealTunnelConnected(shared)
    }

    @Test
    fun changesStackInSettings() {
        composeRule.onNodeWithText("Settings").performClick()
        composeRule.onNodeWithText("System").performClick()
        composeRule.onNodeWithText("Done").performClick()
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithText("VPN  /  System").assertIsDisplayed() }.isSuccess
        }
        composeRule.onNodeWithText("Settings").performClick()
        composeRule.onNodeWithText("gVisor").performClick()
        composeRule.onNodeWithText("Done").performClick()
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithText("VPN  /  gVisor").assertIsDisplayed() }.isSuccess
        }
    }

    @Test
    fun opensShareCodeScreenForImportedProfile() {
        importProfile(ExampleRealityLink)
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Choose Routing Profile"))
        composeRule.onNodeWithText("Choose Routing Profile").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Create RU + Local Profile").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("Preset: RU + Local").assertIsDisplayed() }.isSuccess
        }

        composeRule.onNodeWithText("Show Code").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithContentDescription("Share code for example-smoke").assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithText("Scan this code in Route42 on another device to import the same connection.").assertIsDisplayed()
        composeRule.onNodeWithText("RU + Local", substring = true).assertIsDisplayed()
    }

    @Test
    fun refreshesExistingConnectionWithoutLosingRouting() {
        importProfile(ExampleRealityLinkWithRouting)
        composeRule.onNodeWithText("Back").performClick()

        composeRule.onNodeWithText("Import").assertIsDisplayed().performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput(UpdatedExampleRealityLink)
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Update Connection"))
        composeRule.onNodeWithText("Update Connection").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("example-updated").assertIsDisplayed() }.isSuccess
        }
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Preset: RU + Local"))
        composeRule.onNodeWithText("Preset: RU + Local").assertIsDisplayed()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("2 selected apps."))
        composeRule.onAllNodesWithText("2 selected apps.").assertCountEquals(1)

        composeRule.onNodeWithText("Back").performClick()
        composeRule.onAllNodesWithText("example-updated").assertCountEquals(1)
    }

    private fun importProfile(link: String) {
        composeRule.onNodeWithText("Import").assertIsDisplayed().performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput(link)
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Save Profile"))
        composeRule.onNodeWithText("Save Profile").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("Connect").assertIsDisplayed() }.isSuccess
        }
    }

    private fun assertRealTunnelConnected(link: String) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.wait(Until.findObject(By.text("OK")), 5_000)?.click()
        device.waitForIdle()

        val expected = readInstrumentationArgument("route42.expected_exit_ip")
            ?.takeUnless(String::isBlank) ?: parseExpectedExitIp(link)
        composeRule.waitUntil(timeoutMillis = 60_000) {
            val state = TunnelRuntime.state.value
            state.tunTcp == TunTcpStatus.PASSED && !state.resolvingPublicIp
        }
        val state = TunnelRuntime.state.value
        assertTrue("Unexpected exit IP", state.publicIp != null && (expected == null || state.publicIp == expected))
        assertTrue("Direct path and VPN must differ", state.directPublicIp != null && state.publicIp != state.directPublicIp)
        assertTrue("A VPN HTTPS probe failed", state.tunnelSiteProbes.filter { it.reachable }.map { it.label } == RequiredPopularSiteLabels)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching { composeRule.onNodeWithText("Android VPN TCP  /  Passed").assertIsDisplayed() }.isSuccess
        }
    }

    private fun requireLiveBaselineLink(): String {
        val file = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.resolve("smoke-link")
        if (file.isFile) return file.readText().trim().also { file.delete() }
        return requireInstrumentationArgument("route42.live_link")
    }

    private fun requireInstrumentationArgument(name: String): String {
        val value = readInstrumentationArgument(name)
        assumeTrue("Missing instrumentation argument: $name", !value.isNullOrBlank())
        return checkNotNull(value)
    }

    private fun readInstrumentationArgument(name: String): String? =
        InstrumentationRegistry.getArguments().getString(name)?.trim()

    private fun parseExpectedExitIp(link: String): String? {
        val host = link.substringAfter('@', "").substringBefore(':').substringBefore('?').trim()
        if (!Ipv4Regex.matches(host)) {
            return null
        }
        return if (isPrivateIpv4(host)) null else host
    }

    private fun isPrivateIpv4(host: String): Boolean {
        if (host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("127.")) {
            return true
        }
        if (!host.startsWith("172.")) {
            return false
        }
        val secondOctet = host.split('.').getOrNull(1)?.toIntOrNull() ?: return false
        return secondOctet in 16..31
    }

    private companion object {
        val RequiredPopularSiteLabels = listOf("Google", "GitHub", "Cloudflare")
        val Ipv4Regex = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        const val ExampleRealityLink =
            "vless://11111111-2222-4333-8444-555555555555@203.0.113.10:443?" +
                "encryption=none&security=reality&sni=cdn.example&" +
                "fp=chrome&pbk=AbCdEfGhIjKlMnOpQrStUvWxYz0123456789ABCDE&sid=a1b2&type=tcp#example-smoke"

        const val ExampleBrokenRealityLink =
            "vless://11111111-2222-4333-8444-555555555555@203.0.113.10:443?" +
                "encryption=none&security=reality&" +
                "fp=chrome&pbk=AbCdEfGhIjKlMnOpQrStUvWxYz0123456789ABCDE&sid=a1b2&type=tcp#example-broken"

        const val ExampleRealityLinkWithRouting =
            "vless://22222222-3333-4444-8555-666666666666@203.0.113.11:443?" +
                "encryption=none&security=reality&sni=old-target.example&" +
                "fp=chrome&pbk=AbCdEfGhIjKlMnOpQrStUvWxYz0123456789ABCDE&sid=a1b2&type=tcp&" +
                "x-route42-preset=ru-local-v1&x-route42-mode=rule&x-route42-dns=split&" +
                "x-route42-app-mode=only-selected&" +
                "x-route42-app-package=org.telegram.messenger&" +
                "x-route42-app-package=com.google.android.youtube#example-original"

        const val UpdatedExampleRealityLink =
            "vless://22222222-3333-4444-8555-666666666666@203.0.113.11:443?" +
                "encryption=none&security=reality&sni=new-target.example&" +
                "fp=firefox&pbk=ZyXwVuTsRqPoNmLkJiHgFeDcBa9876543210ABCDE&sid=c3d4&type=tcp#example-updated"
    }
}
