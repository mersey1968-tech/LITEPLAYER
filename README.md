# Reflite / LitePlayer

Reflite is an Android TV video player developed with NVIDIA Shield TV as the primary target. Its focus is picture quality, smooth playback and native audio passthrough.

## Download

[Download Reflite RC1 (APK)](https://github.com/mersey1968-tech/LITEPLAYER/releases/download/Reflite-RC1/Reflite-RC1.apk)

The current RC1 includes DLNA/UPnP browsing and streaming. Install the APK on Android TV using your preferred sideloading method.

## Features

- Automatic refresh-rate matching (AFR)
- HDR and Dolby Vision playback on compatible devices and sources
- Dolby TrueHD/Atmos and DTS-HD MA passthrough on compatible audio chains
- Experimental detail-preserving upscaling for lower-resolution video
- SMB/NAS and DLNA/UPnP network browsing
- External player integration, including Plezy
- Remote-friendly interface and subtitle support

## Source and development

The default branch contains historical LitePlayer development snapshots. The [Reflite development branch](https://github.com/mersey1968-tech/LITEPLAYER/tree/reflite-dlna-test) contains the current DLNA implementation, source overlays and build workflow. Historical ZIP files are retained for reproducibility and are not separate recommended downloads.

The tested DLNA build corresponds to commit [44b7624](https://github.com/mersey1968-tech/LITEPLAYER/commit/44b76248fde72e6cdac24baea82f954f6cef2fcc).

## Build

The [Android build workflow](https://github.com/mersey1968-tech/LITEPLAYER/blob/reflite-dlna-test/.github/workflows/reflite-dlna.yml) documents the current build process: unpack the base project, apply source overlays and research patches, build using Java 17 and Gradle 8.9, then verify APK alignment and signing. The release-publishing step is not required for local development.

## Compatibility and feedback

Shield TV is the primary test platform. Compatibility with other devices, Dolby Vision profiles and individual DLNA servers varies. Report issues with device model, firmware, playback source, video/audio format and reproduction steps.

## Licensing

Third-party components retain their respective licenses. A consolidated dependency and source-license audit is pending; no blanket open-source license is asserted for this repository.
