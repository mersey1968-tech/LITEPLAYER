# Reflite Google Play release gates

Baseline: b25f12f4ce93cc08379ede1edc9cc31caf241691. Preserve the original RC4 release. Do not publish this branch until all gates pass.

## Technical gates
- Verify successful CI, both ARM ABIs, every 64-bit ELF LOAD alignment, bundletool PAGE_ALIGNMENT_16K, and generated APK alignment.
- Test on a 16 KB device/emulator and 32-bit Shield-compatible environment.
- Inspect merged manifest, target SDK, exported components and permissions. Provide TV banner and test all D-pad navigation, back and external player launches.
- Use a developer-controlled upload key and Play App Signing. Never commit private keys.
- Keep R8/resource shrinking disabled; compare RC4 playback, 720p/1080p scaling, 4K HDR/DV, AFR, six-frame rewind, lossless passthrough, subtitles, SMB/DLNA and episode transitions.

## Licensing gates — not cleared
Inventory exact resolved runtime dependencies and packaged assets from the built release. Verify original source, licenses, copyright, modification notices and complete corresponding source/build instructions as required. In particular:
- NextLib media3ext and bundled FFmpeg: https://github.com/anilbeesetti/nextlib (GPL-3.0 upstream; inspect exact shipped version/configuration and combined-work obligations).
- jcifs-ng: https://github.com/AgNO3/jcifs-ng (verify exact version LGPL terms).
- FSRCNNX shaders/weights: https://github.com/igv/FSRCNN-TensorFlow (verify shipped headers, version and license).
- Media3 and AndroidX: verify resolved versions and notices.
- IEC audio adaptations: establish exact code provenance and compatible licenses; see source-review/IEC_SOURCE_ATTRIBUTION.txt.
Do not assert a blanket license until rights to the original base and all contributions are verified. Free distribution does not waive copyleft or patent obligations. Do not remove codecs or alter playback without regression tests.

## Privacy and Play Console
Confirm actual data flows, network endpoints, local history/preferences, SMB credentials handling, backups, and third-party behavior. Publish an accurate accessible privacy policy naming Reflite, with a verified contact, retention/deletion terms and security practices; link inside the app. Complete Data safety, content rating, app access, ads, target audience and other required declarations. Do not claim no collection before verification.
