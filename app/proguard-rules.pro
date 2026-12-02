# R8 keep rules for Keel Auto release builds
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# AndroidX Car App Library and Media3 ship targeted consumer ProGuard rules in their AARs
# (IInterface, @KeepFields, ProjectedCarHardwareManager, Media3 reflection factories/renderers).
# Manifest entry points are kept via aapt_rules.txt; keep KeelCarAppService explicitly.
-keep class com.keel.auto.core.carbridge.KeelCarAppService { *; }
-keep class * extends androidx.room.RoomDatabase
-keep class com.keel.auto.feature.mediaplayer.db.** { *; }
