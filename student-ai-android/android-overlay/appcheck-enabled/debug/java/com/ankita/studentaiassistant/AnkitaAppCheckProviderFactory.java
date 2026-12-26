package com.ankita.studentaiassistant;

import com.google.firebase.appcheck.FirebaseAppCheck;
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory;

/**
 * DEBUG-ONLY Firebase App Check provider factory.
 * Compiled strictly under the debug source set and debugImplementation dependency.
 * Never included in or treated as verification for release/production APKs.
 */
final class AnkitaAppCheckProviderFactory {

    private AnkitaAppCheckProviderFactory() {}

    static void install(FirebaseAppCheck appCheck) {
        appCheck.installAppCheckProviderFactory(
            DebugAppCheckProviderFactory.getInstance()
        );
    }

    static String getProviderName() {
        return "debug";
    }
}
