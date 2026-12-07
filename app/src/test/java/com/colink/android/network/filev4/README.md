# File Transfer v4 tests

Normal JVM coverage exercises path and manifest validation, session transitions,
version selection, checksum retries, staging and no-replace publication, plus the
production Ktor HTTPS routes with TLS 1.3 pinning, authentication, batching, and
Range resume:

```bash
./gradlew :app:testDebugUnitTest --tests 'com.colink.android.network.filev4.*'
```

`FileV4InteropTest` is the opt-in cross-client entry point described by
`Docs.local/file-v4-impl/interop.md`. Both roles run the production
`FileV4Coordinator`, reliable control channel, route state machines, HTTPS data
plane, staging, and publication. The test is skipped unless
`COLINK_FILE_V4_INTEROP_ROLE` is `sender` or `receiver`. Run one JVM for each
peer against the same bus directory; use separate work directories.

```bash
export COLINK_FILE_V4_INTEROP_ROLE=sender
export COLINK_FILE_V4_INTEROP_DEVICE=<sender-device-uuid>
export COLINK_FILE_V4_INTEROP_PEER=<receiver-device-uuid>
export COLINK_FILE_V4_INTEROP_BUS=/absolute/shared/bus
export COLINK_FILE_V4_INTEROP_WORK=/absolute/sender/work
export COLINK_FILE_V4_INTEROP_SCENARIO=lan
export COLINK_FILE_V4_INTEROP_FAULTS=none
./gradlew :app:testDebugUnitTest \
  --tests 'com.colink.android.network.filev4.FileV4InteropTest' \
  --rerun --no-build-cache --console=plain
```

For `tunnel`, `lan-fail`, and `lan` with `cut-once`, also set
`COLINK_FILE_V4_INTEROP_TUNNEL_FIXTURE` to the fixture emitted by the real Go
tunnel node. For `cut-once` over a tunnel, provide two fresh fixture paths in
route order, separated by the platform path separator (`;` on Windows, `:` on
Unix), when recovery can select a second single-use tunnel. Valid fault modes
are `none`, `lossy`, and `cut-once`. The latter uses the production endpoint's
one-shot connection cut hook at 8 MiB of `big.bin`; a LAN cut must permanently
abandon LAN and resume over the supplied tunnel.

A passing process prints exactly one `FILEV4 INTEROP OK` line. Fixtures contain
single-use tickets and must not be published.
