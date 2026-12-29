# R8 rules for the release build.
# Do not add -dontobfuscate: Google Play requires at least 25 % obfuscated, optimized and shrunk code.

# Keep line numbers, so that stack traces can be retraced with the mapping.txt of the release
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Serialized by Moshi with reflection (KotlinJsonAdapterFactory), the property names are the JSON keys.
# LogInterceptor: HTTP logs
-keep class eu.opencloud.android.lib.common.http.logging.** { *; }
# OCLocalAppRegistryDataSource: the JSON is stored in the database, so the names must not change between releases
-keep class eu.opencloud.android.domain.appregistry.model.AppRegistryProvider { *; }

# Referenced by name with app:fragment in res/xml/settings.xml, R8 does not see these references
-keep class eu.opencloud.android.presentation.settings.** extends androidx.preference.PreferenceFragmentCompat { <init>(); }

# Optional TLS providers of OkHttp 4.9 that are not part of the app
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
