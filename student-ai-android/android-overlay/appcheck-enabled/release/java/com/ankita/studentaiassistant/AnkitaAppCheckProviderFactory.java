package com.ankita.studentaiassistant;

import com.google.firebase.appcheck.FirebaseAppCheck;
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory;

/**
 * RELEASE-ONLY Firebase App Check provider factory.
 * Strictly installs Play Integrity. Debug providers are neither imported nor linked in release APKs.
 */
final class AnkitaAppCheckProviderFactory {

    private AnkitaAppCheckProviderFactory() {}

    static void install(FirebaseAppCheck appCheck) {
        appCheck.installAppCheckProviderFactory(
            PlayIntegrityAppCheckProviderFactory.getInstance()
        );
    }

    static String getProviderName() {
        return "play_integrity";
    }
}
