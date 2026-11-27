# SoundSync 1.1 session protocol

All session traffic stays on the local IPv4 network. Credentials and payloads travel over plaintext TCP. Use a trusted Wi-Fi network or hotspot. Integers on the binary stream are big-endian. Timestamps are in monotonic nanoseconds.

## Invitation and framing

The host advertises an ephemeral TCP port on a private IPv4 address. The QR uses `soundsync://join?v=1&host=IP&port=PORT&token=TOKEN&name=NAME`. The token is 128 random bits encoded as 32 lowercase hex characters. The alternative credential is a six-digit manual code. Invite renewal rotates both. A private per-guest key authorizes data and reconnects after renewal.

Control TCP streams start with the four-byte magic `0x53534331`. Frames contain a four-byte length, from 1 to 524,288 bytes, then a UTF-8 JSON object with `v:1`, `type`, and `body`. The bootstrap envelope and invite syntax stay compatible with v1.0. v1.1 requires `body.protocol:2` on both HELLO and WELCOME. A host rejects a valid invitation from an older guest with `ERROR(reason=version)`. A v1.1 guest treats a WELCOME without protocol 2 as a version mismatch. The v1.1 side displays “Update SoundSync on both phones.”

## Control messages

| Message | Direction and body |
|---|---|
| HELLO | Guest to host. `id` (32 lowercase hex characters), `name`, `credential`, and session `protocol`. |
| WELCOME / ERROR | Host to guest. WELCOME carries host `name`, private `key`, and session `protocol`. ERROR reasons include `invite`, `rate`, `duplicate`, `full`, and `version`. |
| PING / PONG | Guest sends `client`. Host echoes it with `received` and `sent`. Guest records local receive time. |
| CATALOG_PAGE / CATALOG_DELTA | Host to guest. Fields are `revision`, zero-based `page`, `last`, and `gzip`. A delta adds `base`, the prior revision. The `gzip` field is Base64-encoded gzip of a JSON array with up to 200 metadata rows. Each row has stable `id`, `title`, `artist`, `album`, `duration` in ms, and `size` in bytes. A deletion row has a `remove` ID. Pages contain no local URIs, artwork, audio data, or offers. |
| SONG_REQUEST | Guest to host. Includes stable catalog `id` and `action` of `PLAY`, `NEXT`, or `ADD`. |
| QUEUE_EDIT | Guest to host. Includes `edit` of `REMOVE` or `MOVE`, track `id`, and for a move, a current queue `target` ID and boolean `after`. |
| QUEUE_UPDATE | Host to guest. `queue` is ordered metadata, `window` lists prioritized transfer IDs, and `shuffled` and `repeat` describe host queue settings. |
| TRACK_OFFER | Host to guest. Includes `id`, SHA-256 `hash`, `size`, title, artist, album, and duration. |
| TRACK_READY | Guest to host. Echoes `id` and `hash`, with `status` of `progress`, `ready`, `storage`, or `failed`. `percent` is present for progress and readiness. |
| PLAY / PAUSE / SEEK / NEXT / PREV | Host timeline carries increasing `seq`, track `id`, `position` in ms, `at` in host nanoseconds, and `playing`. Guest requests use a separate `command` sequence. A PLAY request with a track ID is a queue selection. |
| STATE | Host snapshot of a timeline for new or reconnected guests. A clear operation carries `seq` and `stopped=true`. |
| DEVICE_UPDATE | Both directions. A guest supplies `rtt`, `offset` in ms, and `accuracy`. The host reports `devices` and the independent boolean permissions `playback` and `queue`. |
| COMMAND_NOTICE | Host to all guests. `command` is the authoritative order of accepted requests, with guest `name` and `action`. |
| BYE | Either direction. The host uses `reason=ended` to terminate a session. |

Guest commands carry `request=true` and a rising `command` per guest. The host ignores stale IDs, rejects unauthorized requests, limits each guest to five requests per rolling second, and applies queue edits by stable ID in host reception order. Accepted queue state and playback timelines come from the host. Catalog packets are scheduled behind ordinary control packets in the writer. Guests apply a revision only when all its pages have arrived.

## Data lane and playback

A data TCP stream starts with `0x53534431`, then guest ID, reconnect key, and requested hash as three Java `writeUTF` strings. An authenticated guest can fetch an offered hash. The response is one boolean byte, then on success a sequence of 32-bit chunk lengths and payloads of up to 65,536 bytes. A zero length ends the transfer. The guest hashes bytes during receive, checks length and digest, and renames the temporary file after verification.

The download window puts the selected track first and prefetches the next two in host queue order when available. It protects the current and last audible tracks during a switch. A guest’s request can interrupt older prefetch. The host throttles background data transfers while audio plays. The active target and an imminent next track can use full speed. The host starts a new shared song only after its source is verified and all currently connected guests acknowledge verified files.

Initial sync uses 12 clock exchanges followed by roughly one every three seconds. Most transport actions schedule 450 ms ahead. Each phone converts the host deadline to its local monotonic time and applies its selected Bluetooth advance. Late joiners catch up after verification. Drift corrections use a five-sample median, a 30 ms entry and 18 ms exit threshold, and ±0.5% speed limits. After a start or seek corrections pause for three seconds. Automatic hard seeks require more than 250 ms of median drift and are at least ten seconds apart. Network loss triggers reconnect for about one minute.
