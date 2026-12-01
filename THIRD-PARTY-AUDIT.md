# Third-party audit — provisional, not redistribution clearance

Baseline RC4: b25f12f4ce93cc08379ede1edc9cc31caf241691.

## Confirmed in repository
- research/fsrcnnx/FSRCNNX_x2_8-0-4-1.glsl: Copyright (C) 2017–2021 igv; LGPL-3.0-or-later.
- research/fsrcnnx/FSRCNNX_x2_16-0-4-1.glsl: header identifies igv model, LGPL-3.0-or-later; upstream https://github.com/igv/FSRCNN-TensorFlow; reference https://github.com/awused/dotfiles.
- source-review/IEC_SOURCE_ATTRIBUTION.txt identifies FFmpeg spdifenc.c LGPL-2.1-or-later derivation and fire-tv-jellyfin-dv-iec/Jellyfin adaptation. Determine which code is shipped after workflow overlays.
- Build workflow explicitly adds jcifs-ng 2.1.10 and stages both FSRCNNX assets.
- Historical source-review Gradle references NextLib media3ext 1.7.1-0.9.0 and Media3 1.11.1; verify resolved runtime versions from final build rather than relying on snapshot.

## Release blockers
Obtain exact upstream license texts and corresponding source/build configurations for all shipped libraries, including FFmpeg and native extensions. Verify GPL combined-work obligations, LGPL replacement/relinking obligations as applicable, all notices, modifications, base project redistribution rights and patent/licensing considerations. Provide actual corresponding source and notices to recipients; a list of links alone is not clearance. Do not publish a Play release or assign a blanket project license until these gates are met.
