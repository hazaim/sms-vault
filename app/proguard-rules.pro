# SMS Vault release shrink rules.
# App code is kept intact (source is shared with the owner anyway);
# shrinking mainly removes unused library code (Kotlin/AndroidX/GMS).
-keep class com.haz.smsvault.** { *; }
-keep class androidx.core.app.CoreComponentFactory { *; }

# Components declared in the manifest from Google Play services libraries.
-keep class com.google.android.gms.auth.api.signin.internal.SignInHubActivity { *; }
-keep class com.google.android.gms.auth.api.signin.RevocationBoundService { *; }
-keep class com.google.android.gms.common.api.GoogleApiActivity { *; }

# Google Identity AuthorizationClient entry points.
-keep class com.google.android.gms.auth.api.identity.** { *; }
-keep class com.google.android.gms.common.api.** { *; }

-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-dontwarn **
