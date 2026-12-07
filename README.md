# Shining

**Picture-first video playback for NVIDIA Shield TV.**

Shining is the latest evolution of Reflite, an Android TV player focused on natural detail, smooth motion and native audio passthrough. Its reconstruction pipeline aims to make older and poorly mastered video look closer to a careful remaster than a conventional upscale, without aggressive noise reduction.

[![Download Shining](https://img.shields.io/badge/Download-Shining.apk-217346?style=for-the-badge)](https://github.com/mersey1968-tech/LITEPLAYER/releases/download/shining/Shining.apk)

[Release notes](https://github.com/mersey1968-tech/LITEPLAYER/releases/tag/shining) · [Report an issue](https://github.com/mersey1968-tech/LITEPLAYER/issues/new/choose) · [Previous releases](https://github.com/mersey1968-tech/LITEPLAYER/releases)

## Features

| Feature | Description |
| --- | --- |
| Image reconstruction | Detail-preserving processing for 720p and 1080p; source-faithful and Enhanced profiles |
| Optional HDR conversion | SDR-to-HDR10 processing on supported rendering paths |
| Motion | Automatic refresh-rate matching, including 25 fps at 50 Hz |
| Native formats | HDR and Dolby Vision passthrough when supported by the source and device |
| Audio | DTS-HD MA and Dolby TrueHD/Atmos passthrough on compatible HDMI audio chains |
| Network playback | SMB/NAS and DLNA/UPnP browsing |
| External playback | Integration with compatible media frontends, including Plezy |
| Controls | Minimal TV interface, subtitle selection and styling, playback resume and seeking |

## Download and installation

1. Download [Shining.apk](https://github.com/mersey1968-tech/LITEPLAYER/releases/download/shining/Shining.apk).
2. Transfer it to your Shield and install using a trusted sideloading method. Android may ask you to allow installation from the chosen installer.
3. Open Shining directly or select it as an external player in a compatible frontend.
4. Choose an upscaling profile if desired. For comparison, try the same scene with processing disabled.

The current public release is a test build. It is not a Google Play release.

**SHA-256:** `a9af68652194f3af1ea55dd3535dfb7c50be091e82c1c88c12fe2522016d576f`

## Compatibility and known limitations

- The primary test setup is NVIDIA Shield TV and Sony BRAVIA 9.
- Other Android TV devices, Dolby Vision profiles, HDMI chains and network servers may behave differently.
- Poorly converted source cadence cannot be repaired simply by changing display refresh rate.
- Upscaling cannot recover detail that is absent from the source. Results depend on the original material.
- Upgrade compatibility between independently signed test builds is not guaranteed.

## Feedback

Please include device and firmware, player version, video resolution/codec/frame rate, audio format, playback source (local, SMB, DLNA or external app), upscaling profile, and steps to reproduce. Avoid including credentials, private media URLs or access tokens.

## Development

The [published source snapshot](https://github.com/mersey1968-tech/LITEPLAYER/tree/26bb512ff218531135ef5c74e7c9b823ab9df839) is the reference for the current Shining APK. Its [build workflow](https://github.com/mersey1968-tech/LITEPLAYER/blob/26bb512ff218531135ef5c74e7c9b823ab9df839/.github/workflows/reflite-dlna.yml) assembles the Android project using Java 17 and Gradle 8.9, then verifies APK signing and alignment.

Historical LitePlayer and Reflite snapshots are retained for reproducibility. Development changes are tested separately from the approved release.

## Licensing and acknowledgements

Shining incorporates third-party components including AndroidX Media3, FSRCNNX (igv), FFmpeg-derived audio code, Nextlib, jcifs-ng and adaptations from Nova Video Player and Jellyfin-related projects. Third-party components remain subject to their respective licenses. The [third-party component and distribution audit](THIRD_PARTY_NOTICES.md) records exact upstream versions, license evidence and unresolved release blockers. No blanket repository license is asserted.

See the [source attribution](https://github.com/mersey1968-tech/LITEPLAYER/blob/26bb512ff218531135ef5c74e7c9b823ab9df839/source-review/IEC_SOURCE_ATTRIBUTION.txt) for IEC audio code and the model headers for FSRCNNX attribution.

Shining is an independent project, not affiliated with NVIDIA, Sony or the upstream media applications.
