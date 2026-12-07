# Tunnel tests

Normal JVM tests cover REST error mapping and idempotent allocation retries, the
WebSocket node byte stream, and HTTP/1.1 over directly layered TLS 1.3. Run them
with:

```bash
./gradlew :app:testDebugUnitTest --tests 'com.colink.android.network.tunnel.*'
```

## Cross-client interop

`TunnelInteropTest` is skipped unless both required environment variables are
set. It consumes a single-use ticket from the fixture described in
`Docs.local/tunnel-impl/interop.md`, so generate a new fixture for each run.
The test uses the production node connector, tunnel OkHttp client, and local HTTPS
forwarder.

```bash
export COLINK_TUNNEL_INTEROP_FIXTURE=/absolute/path/to/fixture.json
export COLINK_TUNNEL_INTEROP_DEVICE=660e8400-e29b-41d4-a716-446655440001
./gradlew :app:testDebugUnitTest \
  --tests 'com.colink.android.network.tunnel.TunnelInteropTest' \
  --rerun --no-build-cache --console=plain
```

For the negative pin test, add:

```bash
export COLINK_TUNNEL_INTEROP_EXPECT=fingerprint-mismatch
```

Run one client process for each fixture device. The TLS server-role process
writes `<fixture>.fingerprint`; start it before or at the same time as the
client-role process. Passing processes print exactly one `INTEROP OK` line.
Fixture contents, tickets, the bearer secret, and fingerprint files must not be
published.
