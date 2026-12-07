# Shining — assembled Android source

Standalone maintenance source generated from the approved Shining release pipeline.
Both ARM architectures are retained; reconstruction and motion algorithms are unchanged.

Build on Linux with Java 17, Android SDK 36, NDK 27.2.12479018 and Gradle 8.9:

    bash native/build.sh
    gradle :app:assembleDebug

Debug build type is non-debuggable but uses the local debug signing key.
Do not publish it as an upgrade. For a permanently signed release, provision a
protected keystore outside the repository and set SHINING_KEYSTORE,
SHINING_STORE_PASSWORD, SHINING_KEY_ALIAS, and SHINING_KEY_PASSWORD in a
trusted environment, then run gradle :app:assembleRelease.
Verify signing certificate and complete licensing review before distribution.

Check the reconstruction lock with sha256sum -c approved-picture-algorithms.sha256.
Upstream dependency versions appear in runtime-dependencies.txt.
This source snapshot is not a release or a declaration of completed license compliance.
