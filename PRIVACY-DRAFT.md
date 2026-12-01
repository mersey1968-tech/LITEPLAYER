# Reflite privacy policy — draft, not approved for publication

Reflite plays media selected by the user from local files, external player applications and network media servers. It connects to the media sources selected by the user, including SMB, DLNA and HTTP(S) servers. Those servers may receive connection information and authentication data necessary to provide the requested media. HTTP connections may be unencrypted.

The reviewed source stores recent media identifiers, playback positions, settings, diagnostic summaries, SMB share paths and usernames in Android private app preferences. The reviewed SMB implementation does not intentionally persist supplied passwords and uses credentials in memory during a connection. Media URLs may themselves contain sensitive information. Users may clear locally stored app data through Android Settings > Apps > Reflite > Storage > Clear data. This also removes settings and playback history from the app's local storage.

## Required before publication
- Verify the final generated source and runtime traffic, dependencies, analytics and crash reporting, storage of URLs and credentials, Android backup behavior and retention.
- Confirm whether any information is sent to the developer or third parties beyond the user's requested media connections. Do not assert no collection or sharing until verified.
- Add the responsible developer identity and working privacy contact, accurate retention and deletion provisions, effective date, and publish an accessible policy URL linked in the application and Play Console.
