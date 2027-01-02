# Retain pre-AGP-9 release behavior during the toolchain migration:
# proguard-android.txt disabled R8 optimization. Evaluate enabling it separately.
-dontoptimize

# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified in
# /home/paul/Documents/app/android-sdk/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the proguardFiles
# directive in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Add any project specific keep options here:

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

-dontobfuscate
-optimizations !code/allocation/variable

# Production diagnostics are handled by DiagnosticLog. Remove verbose/info Logcat calls from
# minified release builds, while retaining warnings and errors that may still be useful locally.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

-keep public class * extends io.mrarm.irc.util.EntryRecyclerViewAdapter$EntryHolder {
    <init>(...);
}

-dontwarn org.junit.**
-dontwarn android.test.**

# gson
-keepattributes Signature
-keepattributes *Annotation*

# Retain TypeToken generic signatures and persisted-model adapters across Gson upgrades.
# Backup and settings JSON is deserialized reflectively in release APKs.
-if class com.google.gson.reflect.TypeToken
-keep,allowobfuscation class com.google.gson.reflect.TypeToken
-keep,allowobfuscation class * extends com.google.gson.reflect.TypeToken

-keep class * extends com.google.gson.TypeAdapter
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer

# Gson models used for the saved auto-connect list
-keep class io.mrarm.irc.ServerConnectionManager$ConnectedServerInfo { *; }
-keep class io.mrarm.irc.ServerConnectionManager$ConnectedServersList { *; }
# Preserve TIARCA Gson models and adapters
-keep class io.mrarm.irc.util.theme.ThemeInfo { *; }
-keep class io.mrarm.irc.util.theme.ThemeInfo$ColorsAdapter { *; }

# CommandAlias models used for user command aliases configuration
-keep class io.mrarm.irc.config.CommandAliasManager$CommandAlias { *; }
-keep class io.mrarm.irc.config.CommandAliasManager$UserAliasesSettings { *; }

# Notification rules models used by Gson
-keep class io.mrarm.irc.config.NotificationRuleManager$UserRuleSettings { *; }
-keep class io.mrarm.irc.config.NotificationRule { *; }
-keep class io.mrarm.irc.config.NotificationRule$* { *; }
-keep class io.mrarm.irc.config.NotificationSettings { *; }

# Mention storage record model used by Gson
-keep class io.mrarm.irc.config.MentionStorage$Record { *; }

# Server configurations and order models are read reflectively by Gson. Keeping this model also preserves the
# generic List element signatures required to deserialize monitored users as their concrete types.
-keep,allowoptimization class io.mrarm.irc.config.ServerConfigData { *; }
-keep,allowoptimization class io.mrarm.irc.config.ServerConfigData$* { *; }
-keep class io.mrarm.irc.config.ServerConfigManager$ServerOrderData { *; }

# Network catalog models read reflectively by Gson
-keep class io.mrarm.irc.NetworkCatalogActivity$* { *; }
# Identity network catalog is also read reflectively. Keep the concrete models,
# default constructors, and fields so release shrinking cannot make Gson fall
# back to allocating an unconstructible class or erase its JSON members.
-keep class io.mrarm.irc.identity.IrcNetworkCatalog$Catalog { *; }
-keep class io.mrarm.irc.identity.IrcNetworkCatalog$Entry { *; }

-keepclasseswithmembers,allowobfuscation,includedescriptorclasses class * {
    @com.google.gson.annotations.JsonAdapter <fields>;
}

-keep @com.google.gson.annotations.JsonAdapter class * { *; }

# Preserve IRC command handlers, capabilities, and message filters lookup by class
-keep class * implements io.mrarm.chatlib.irc.CommandHandler { *; }
-keep class * extends io.mrarm.chatlib.irc.cap.Capability { *; }
-keep class * implements io.mrarm.chatlib.irc.MessageFilter { *; }

# Native method symbol is linked by the JNI name, including in release builds.
-keep class io.mrarm.irc.lua.NativeLuaProbe { *; }

# JNI symbols use the declared package/class names; keep names for release R8.
-keep class io.mrarm.irc.lua.NativeLuaRuntime { *; }
