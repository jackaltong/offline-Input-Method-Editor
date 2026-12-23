package com.minime.ime;

/**
 * Compile-time build flags.
 * Default checked-in value is false for local debug / open-source fork / host JVM tests;
 * tools/build_apk.sh overrides this with REQUIRE_NATIVE_INTEGRITY = true when signing
 * official releases with RELEASE_KEYSTORE (closing the deleted-.so fail-open gap).
 */
final class BuildFlags {
    static final boolean REQUIRE_NATIVE_INTEGRITY = false;
    static final boolean IS_PRO = false;
    private BuildFlags() {}
}
