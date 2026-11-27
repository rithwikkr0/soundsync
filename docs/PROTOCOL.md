# SoundSync protocol v1

All audio and control traffic stays on the local IPv4 network. Invite credentials and traffic travel in plaintext TCP, so use a trusted Wi-Fi network or hotspot. The host listens on an ephemeral port and advertises a selected private IPv4 interface. Numeric timestamps are integer nanoseconds on a monotonic clock. Integers on the binary stream are big-endian.

## Invites and control framing

The QR URI is `soundsync://join?v=1&host=IP&port=PORT&token=TOKEN&name=NAME`. The 32 lowercase hex characters encode 128 random bits. Manual entry uses the same IPv4 address and port and a separate six-digit code. Renewing the invite rotates both credentials. Failed short-code attempts are rate-limited per source IP. Active guests can reconnect using a private per-guest key even after the host renews the invitation.

A control socket opens with the four-byte magic `0x53534331`. Each frame is a four-byte length followed by that many UTF-8 bytes. The JSON envelope has integer `v`, string `type`, and object `body`. v1 rejects lengths outside 1 through 524,288 bytes and unknown versions or message types.

| Message | Direction and body |
|---|---|
| HELLO | Guest to host. `id` is a 32-character hex guest identifier, `name` is the nickname, and `credential` is the QR token, manual code, or reconnect key. |
| WELCOME | Host to guest. `name` and `key` are the host nickname and the private reconnect/data credential. |
| ERROR | Host to guest. `reason` is `invite`, `rate`, `duplicate`, or `full`. |
| PING / PONG | Guest sends `client` at send time. Host echoes it plus `received` and `sent`. Guest records local receive time. |
| QUEUE_UPDATE | Host to guest. `queue` is an ordered array of track metadata. `window` lists the transfer priority IDs. `shuffled` and `repeat` describe the queue settings. |
| TRACK_OFFER | Host to guest. Includes `id`, `hash` (SHA-256 hex), `size` in bytes, `title`, `artist`, `album`, and `duration` in milliseconds. |
| TRACK_READY | Guest to host. Echoes `id` and `hash` with `status` of `progress`, `ready`, `storage`, or `failed`. `percent` is present for progress and readiness. |
| PLAY / PAUSE / SEEK / NEXT / PREV | Host to guest. A timeline contains `seq`, `id`, `position` in milliseconds, `at` in host nanoseconds, and `playing`. Guest transport requests use the same types with `request=true` and optional `id` and `position`. The host validates requests and applies them only when guest controls are on. |
| STATE | Host to guest. Sends the current timeline on join or reconnect. A cleared playback state has `seq` and `stopped=true`. |
| DEVICE_UPDATE | Guest reports `rtt`, `offset` (milliseconds), and `accuracy`. The host broadcasts `controls` and the `devices` rows, with optional transfer progress and error reason. |
| BYE | Either direction. The host sends `reason=ended` when ending the session. Guests send it when leaving intentionally. |

Local file URIs stay on the host. Queue IDs are derived from local URIs and are opaque to guests. For the click track, the reserved ID `@click` tells each phone to synthesize the same WAV file locally. Repeat and shuffle use the host's order.

## Data socket

Open a second TCP connection to the same address and port, with the four-byte magic `0x53534431`. The guest sends its ID, reconnect key, and requested hash as three Java `writeUTF` strings. The host checks that the guest is still connected and that it offered this hash to that guest. The host responds with one boolean byte. A successful response is followed by zero or more `int length` and payload pairs with each nonzero length at most 65,536, then a zero-length terminator.

The guest looks for a verified cache or a local library file with matching bytes before opening the data socket. It reserves free space, downloads to a temporary file, verifies the byte count and SHA-256, and renames the file into app-private storage. Host staging uses the source URI, size and modification time for cache reuse where the provider exposes those fields. The prefetch window covers the current track, the next two tracks, and the previous track where available. Cleanup keeps the previous track usable and honors the local auto-delete setting.

## Timeline and recovery

The guest initially requests 12 clock exchanges and then one roughly every three seconds. It estimates RTT and clock offset from four timestamps, ranks samples by RTT, uses the low-delay median, and smooths later estimates. Most scheduled actions use a 450 ms lead. The guest converts host time to local time and applies its own earbud advance. A late guest schedules a fresh local deadline and seeks to the position expected at that deadline.

The player compares its position with the current timeline once a second. It uses a speed adjustment up to 1% for moderate drift and can seek for larger drift. A hard correction is limited to once per three seconds. On a network drop, reconnect retries use exponential backoff for about 60 seconds. Reconnected guests sample the clock again and request any audio they still need. A host whose network address changes displays a new invite address. Guests may need to rejoin using it.

## Host library catalog

The host sends the catalog separately from the shared queue. CATALOG_PAGE and CATALOG_DELTA have a revision, a zero-based page, a last flag, and gzip-compressed Base64 JSON containing up to 200 rows. A delta includes the base revision, changed metadata rows, and removal rows with a remove ID. Metadata consists of stable ID, title, artist, album, duration in milliseconds, and byte size. A catalog packet has no file URI or audio data.

A guest browsing the catalog sends no data requests. SONG_REQUEST is a request to PLAY, NEXT, or ADD a named stable ID. The host resolves the ID against its current library and prioritizes the song on the ordinary transfer lane.
