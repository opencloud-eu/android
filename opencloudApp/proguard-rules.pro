# R8 rules for the release build.

# Only shrink and optimize. OpenCloud is open source, so obfuscation has no benefit, and without it logs and stack
# traces stay readable. Google Play requires 25 % obfuscation only for apps with at least 10 MB of uncompressed DEX code.
-dontobfuscate

# Keep line numbers for logs and stack traces
-keepattributes SourceFile,LineNumberTable

# Serialized by Moshi with reflection (KotlinJsonAdapterFactory), the property names are the JSON keys.
# LogInterceptor: HTTP logs
-keep class eu.opencloud.android.lib.common.http.logging.** { *; }
# OCLocalAppRegistryDataSource: the JSON is stored in the database, so the names must stay the same
-keep class eu.opencloud.android.domain.appregistry.model.AppRegistryProvider { *; }

# Referenced by name with app:fragment in res/xml/settings.xml, R8 does not see these references
-keep class eu.opencloud.android.presentation.settings.** extends androidx.preference.PreferenceFragmentCompat { <init>(); }

# Optional TLS providers of OkHttp 4.9 that are not part of the app
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
