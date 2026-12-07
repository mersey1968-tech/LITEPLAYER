# Third-party components and distribution audit

Status: ongoing, not a declaration of compliance. Applies to the published Shining APK (commit 26bb512ff218531135ef5c74e7c9b823ab9df839, SHA-256 a9af68652194f3af1ea55dd3535dfb7c50be091e82c1c88c12fe2522016d576f).

## Verified components

| Component | Published version / origin | License evidence |
| --- | --- | --- |
| AndroidX Media3 | 1.11.1 | Apache 2.0; [upstream](https://github.com/androidx/media) |
| jcifs-ng | 2.1.10 | [upstream](https://github.com/AgNO3/jcifs-ng); check exact artifact notices |
| Bouncy Castle | bcprov-jdk18on 1.76 | [upstream licenses](https://www.bouncycastle.org/licence.html); 1.87 being evaluated separately |
| NextLib Media3 extension | 1.7.1-0.9.0 | [GPL-3.0 license](https://github.com/anilbeesetti/nextlib/blob/76f988cf2a4acdf66c243a222a99349a79ae3eea/LICENSE); [exact source](https://github.com/anilbeesetti/nextlib/tree/76f988cf2a4acdf66c243a222a99349a79ae3eea) |
| FFmpeg | 6.0 | Binary reports LGPL version 3 or later, compiled with --enable-version3; [source archive](https://ffmpeg.org/releases/ffmpeg-6.0.tar.gz) |
| libvpx | 1.13.0 | [exact source](https://github.com/webmproject/libvpx/tree/v1.13.0); inspect license and patent notice |
| Mbed TLS | 3.4.1 | [exact source](https://github.com/Mbed-TLS/mbedtls/tree/v3.4.1); inspect license choice and bundled notices |
| FSRCNNX model shaders | 8-0-4-1 and 16-0-4-1, igv | LGPL-3.0-or-later per preserved model headers; [upstream](https://github.com/igv/FSRCNN-TensorFlow) |
| IEC packer | FFmpeg spdifenc.c derivative | LGPL-2.1-or-later, [source attribution](https://github.com/mersey1968-tech/LITEPLAYER/blob/26bb512ff218531135ef5c74e7c9b823ab9df839/source-review/IEC_SOURCE_ATTRIBUTION.txt) |
| IEC output/provider | fire-tv-jellyfin-dv-iec and Jellyfin Android TV adaptation | Upstream declares GPL-2.0; [source](https://github.com/backcountrymountains/fire-tv-jellyfin-dv-iec). Verify exact revision and whether any additional permissions or GPL-2.0-or-later terms apply. |
| SMB configuration | Adapted from Nova Video Player | Apache-2.0 attribution in SmbAccess.kt; identify exact revision and preserve notices |

The exact NextLib [build script](https://github.com/anilbeesetti/nextlib/blob/76f988cf2a4acdf66c243a222a99349a79ae3eea/ffmpeg/setup.sh) identifies FFmpeg 6.0, libvpx 1.13.0 and Mbed TLS 3.4.1. The FFmpeg version and license were also inspected directly in the native libraries inside the published APK.

## Release blockers

- GPL-2.0-only code and GPL-3.0 code can be incompatible when combined into a single distributed work. Determine exact license scope and permissions for the IEC adaptation. If required, obtain permission or replace that component with an independently implemented equivalent; preserve bitstream behavior through tests.
- Identify all resolved transitive dependencies and license texts. Package complete required notices, corresponding source, build scripts and any relinking materials required by the applicable licenses. Upstream links alone are not proof of fulfilling those obligations.
- Confirm authorship and rights before selecting a project-wide license. No blanket license is granted here.
- Update vulnerable legacy dependencies on a separate test branch. Security fixes must not silently change decoder output, picture processing or native audio passthrough.
- The public APK is debug-key signed, even though debugging is disabled. A future release needs a stable protected signing key. Existing APK updates require matching signing identity or a valid authorized signing lineage.

Do not treat this inventory as legal clearance. Consider suspending further distribution until outstanding licensing obligations are resolved. No public APK has been replaced during this audit.
