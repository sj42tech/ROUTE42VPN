# Route42 0.1.10 candidate (11)

Not a published release. Keep the existing app ID and release certificate. Update in place without clearing app data or reimporting profiles.

## Changes

- New and existing installations use gVisor by default. Settings > Advanced / VPN stack allows a manual System override for the next connection. The preference is device-wide and is not included in share codes. The Android 17 incident motivates this choice, but its exact cause is still under investigation.
- Route42 checks HTTPS over the Android VPN network and compares the exit address with a separate physical network request. In selected-app mode only the runtime allowlist adds Route42 for this check. Saved selections, shared routing profiles and export data are unchanged. An empty or entirely missing selection cannot become an all-apps VPN.
- A successful server preflight or local proxy session alone cannot produce Healthy. The app needs a verified VPN path, different direct and exit addresses and successful site checks. An unavailable check does not prove a server outage. This tests the Route42 UID, not each selected app, every destination or UDP.
- Physical network changes invalidate old results, refresh the resolver and VPN underlying network, notify libbox and trigger fresh checks. An incomplete check after a handover retries once without combining results across attempts. Existing TCP sessions can still require an app-level retry.
- Fixed-height status summaries, no screen transitions, and expandable diagnostics keep the profile controls in place.

## Device acceptance before release

1. Compare package ID, signer and version code. Install over 0.1.9. Verify all connections, shared routing rules, DNS mode, selected packages and theme before changing anything.
2. On each profile, verify on Wi-Fi and mobile data: expected exit, different direct IP, Android VPN TCP passed and all site checks. Exercise messaging, chat, video and browser apps separately. Verify a non-selected app still takes the regular path.
3. Switch Wi-Fi off and on without pressing Connect. Confirm the underlying network changes, old health disappears and new requests work in both directions. Check offline recovery and Run Check.
4. Reboot with the device owner present. After unlock verify saved settings and reconnect. Automatic connection on boot is not added by this update. Keep any known-good test installation until the owner confirms acceptance.

## Stack comparison

The optional instrumentation argument `route42.benchmark_stack` (`gVisor` or `System`) on
`importsRealityProfileAndReachesRunningState` downloads three 2 MB samples through the VPN after the live check.
Use only a disposable test install with a private test link. The `Route42Bench` log reports elapsed time, process CPU and PSS, not battery drain. These include the test process and TLS. Network variation can dominate throughput.

Userspace packet processing can increase CPU time and memory. Compare repeated equal workloads and idle intervals on the same physical phone, server, signal level and brightness, alternating stacks. Record battery use separately on Wi-Fi and mobile data with charging disconnected. Do not infer battery life from emulator samples.
