# 2026 R8 "Gold Standard" Rules
# Focus: Surgical protection to maximize binary shrinking and startup speed.

# 1. Annotation-based Protection
-keep @androidx.annotation.Keep class * { *; }

# 2. Koin Constructor Preservation
# Scoped to app packages so R8 can still shrink third-party dependencies
-keepclassmembers class com.ogabassey.contactscleaner.di.** { public <init>(...); }
-keepclassmembers class com.ogabassey.contactscleaner.data.** { public <init>(...); }
-keepclassmembers class com.ogabassey.contactscleaner.domain.** { public <init>(...); }

# 3. WorkManager integration
# KoinWorkerFactory is instantiated by Koin for WorkManager; keep Worker class names persisted in WorkManager DB
-keep class com.ogabassey.contactscleaner.di.KoinWorkerFactory { *; }
-keep class com.ogabassey.contactscleaner.data.worker.ContactSyncWorker { *; }

# 4. Room KMP (2026 Rules for BundledSQLiteDriver)
# Keep RoomDatabase subclasses, RoomDatabaseConstructor objects, and DAO accessors
-keep class com.ogabassey.contactscleaner.data.db.** extends androidx.room.RoomDatabase { *; }
-keep class * implements androidx.room.RoomDatabaseConstructor { *; }
-keep class androidx.room.paging.LimitOffsetPagingSource { *; }
-keep interface com.ogabassey.contactscleaner.data.db.dao.** { *; }
-keep @androidx.room.Entity class * { *; }

# 4b. Domain Enums (resolved by name from Room strings & Navigation routes via Enum.valueOf)
-keep enum com.ogabassey.contactscleaner.domain.model.** { *; }

# 5. Kotlinx Serialization & Type-Safe Compose Navigation (@Serializable routes & API models)
# Keep @Serializable classes, Kotlin object INSTANCE singletons, Companion objects, and serializer() methods
-keepattributes Signature, EnclosingMethod, InnerClasses, RuntimeVisibleAnnotations, *Annotation*
-keep @kotlinx.serialization.Serializable class com.ogabassey.contactscleaner.**
-keepclassmembers @kotlinx.serialization.Serializable class com.ogabassey.contactscleaner.** {
    static *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.ogabassey.contactscleaner.** {
    @kotlinx.serialization.SerialName <fields>;
    *** Companion;
}
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keep class kotlinx.serialization.json.** { *; }
-keep,includedescriptorclasses class com.ogabassey.contactscleaner.**$$serializer { *; }
-keepclasseswithmembers class com.ogabassey.contactscleaner.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 6. Compose Multiplatform Resources (CMP)
# CMP loads .cvr resource files at runtime via classloader.
# R8 cannot trace these references, so the accessor classes must be kept.
-keep class contactscleaner.composeapp.generated.resources.** { *; }
-keep class org.jetbrains.compose.resources.** { *; }
