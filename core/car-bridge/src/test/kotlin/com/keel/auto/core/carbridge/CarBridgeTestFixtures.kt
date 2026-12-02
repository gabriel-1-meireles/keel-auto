package com.keel.auto.core.carbridge

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ChangedPackages
import android.content.pm.FeatureInfo
import android.content.pm.InstrumentationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.PermissionGroupInfo
import android.content.pm.PermissionInfo
import android.content.pm.ProviderInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.content.pm.SharedLibraryInfo
import android.content.pm.VersionedPackage
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RecordedBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal class RecordingCarVideoSource(initialState: VideoSourceState = VideoSourceState.Active) : CarVideoSource {
    override val id: String = "recording-source"
    val mutableState = MutableStateFlow(initialState)
    override val state: StateFlow<VideoSourceState> = mutableState.asStateFlow()
    private val mutableScaleMode = MutableStateFlow(CarScaleMode.FIT)
    override val scaleMode: StateFlow<CarScaleMode> = mutableScaleMode.asStateFlow()

    var attachedDimensions: Pair<Int, Int>? = null
    var detachCount: Int = 0
    var lastVisibleArea: RecordedBounds? = null
    var lastStableArea: RecordedBounds? = null
    val clicks = mutableListOf<Pair<Float, Float>>()
    val scrolls = mutableListOf<Pair<Float, Float>>()

    override fun attachOutputSurface(surface: Surface, width: Int, height: Int) {
        attachedDimensions = width to height
    }

    override fun updateVisibleArea(left: Int, top: Int, right: Int, bottom: Int) {
        lastVisibleArea = RecordedBounds(left, top, right, bottom)
    }

    override fun updateStableArea(left: Int, top: Int, right: Int, bottom: Int) {
        lastStableArea = RecordedBounds(left, top, right, bottom)
    }

    override fun cycleScaleMode(): CarScaleMode {
        val entries = CarScaleMode.entries
        val next = entries[(mutableScaleMode.value.ordinal + 1) % entries.size]
        mutableScaleMode.value = next
        return next
    }

    override fun detachOutputSurface() {
        detachCount += 1
    }

    override fun onTouchClick(x: Float, y: Float) {
        clicks.add(x to y)
    }

    override fun onTouchScroll(dx: Float, dy: Float) {
        scrolls.add(dx to dy)
    }
}

internal class RecordingCarInputSink : CarInputSink {
    var backCount: Int = 0
    var homeCount: Int = 0
    var recentsCount: Int = 0

    override fun performBack() {
        backCount += 1
    }

    override fun performHome() {
        homeCount += 1
    }

    override fun performRecents() {
        recentsCount += 1
    }
}

internal class RecordingSessionController(initialState: VideoSourceState = VideoSourceState.Idle) :
    MirrorSessionController {
    val mutableState = MutableStateFlow(initialState)
    override val state: StateFlow<VideoSourceState> = mutableState.asStateFlow()
    private val mutableForceLandscape = MutableStateFlow(false)
    override val isForceLandscape: StateFlow<Boolean> = mutableForceLandscape.asStateFlow()

    var consentRequestCount: Int = 0
    var stopCount: Int = 0

    override fun requestConsentFromPhone() {
        consentRequestCount += 1
        mutableState.value = VideoSourceState.Active
    }

    override fun stopSession() {
        stopCount += 1
        mutableState.value = VideoSourceState.WaitingPermission
    }

    override fun toggleForceLandscape(): Boolean {
        val next = !mutableForceLandscape.value
        mutableForceLandscape.value = next
        return next
    }
}

internal data class RecordingBridgeBundle(
    val videoSource: RecordingCarVideoSource,
    val inputSink: RecordingCarInputSink,
    val sessionController: RecordingSessionController,
    val dependencies: CarBridgeDependencies
)

internal fun createRecordingDependencies(
    initialState: VideoSourceState = VideoSourceState.Active
): RecordingBridgeBundle {
    val source = RecordingCarVideoSource(initialState)
    val sink = RecordingCarInputSink()
    val controller = RecordingSessionController(initialState)
    return RecordingBridgeBundle(
        videoSource = source,
        inputSink = sink,
        sessionController = controller,
        dependencies = CarBridgeDependencies(source, sink, controller)
    )
}

@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
internal fun createStubResources(allowlistEntries: Array<String> = emptyArray()): Resources =
    object : Resources(null, null, null) {
        override fun getString(id: Int): String = when (id) {
            R.string.car_app_title -> "Keel Auto"
            R.string.car_action_stop -> "Parar"
            R.string.car_action_resume -> "Retomar"
            R.string.car_precondition_waiting_title -> "Permissão necessária"
            R.string.car_precondition_waiting_desc -> "Conceda no telefone."
            R.string.car_precondition_idle_title -> "Espelhamento pausado"
            R.string.car_precondition_idle_desc -> "Toque em Retomar."
            R.string.car_touch_unsupported -> "API 5+ necessária"
            R.string.car_landscape_on -> "Paisagem ativado"
            R.string.car_landscape_off -> "Paisagem desativado"
            else -> "str_$id"
        }

        override fun getString(id: Int, vararg formatArgs: Any?): String = "str_${id}_${formatArgs.joinToString()}"

        override fun getStringArray(id: Int): Array<String> = allowlistEntries

        override fun getResourceName(resid: Int): String = "com.keel.auto.core.carbridge:drawable/res_$resid"

        override fun getResourcePackageName(resid: Int): String = "com.keel.auto.core.carbridge"

        override fun getResourceEntryName(resid: Int): String = "res_$resid"

        override fun getResourceTypeName(resid: Int): String = "drawable"
    }

internal fun createStubContext(flags: Int = 0, allowlistEntries: Array<String> = emptyArray()): Context {
    val fakeRes = createStubResources(allowlistEntries)
    val appInfo = ApplicationInfo().apply { this.flags = flags }
    val pm = StubPackageManager(fakeRes)
    return object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getApplicationInfo(): ApplicationInfo = appInfo

        override fun getPackageName(): String = "com.keel.auto"

        override fun getResources(): Resources = fakeRes

        override fun getPackageManager(): PackageManager = pm

        override fun getSystemService(name: String): Any? = null
    }
}

@Suppress("TooManyFunctions", "DEPRECATION", "OVERRIDE_DEPRECATION")
internal class StubPackageManager(private val fakeRes: Resources) : PackageManager() {
    override fun getPackageInfo(packageName: String, flags: Int): PackageInfo = PackageInfo()
    override fun getPackageInfo(versionedPackage: VersionedPackage, flags: Int): PackageInfo = PackageInfo()
    override fun currentToCanonicalPackageNames(packageNames: Array<out String>): Array<String> = emptyArray()
    override fun canonicalToCurrentPackageNames(packageNames: Array<out String>): Array<String> = emptyArray()
    override fun getLaunchIntentForPackage(packageName: String): Intent? = null
    override fun getLeanbackLaunchIntentForPackage(packageName: String): Intent? = null
    override fun getPackageGids(packageName: String): IntArray = intArrayOf()
    override fun getPackageGids(packageName: String, flags: Int): IntArray = intArrayOf()
    override fun getPackageUid(packageName: String, flags: Int): Int = 0
    override fun getPermissionInfo(permName: String, flags: Int): PermissionInfo = PermissionInfo()
    override fun queryPermissionsByGroup(group: String?, flags: Int): MutableList<PermissionInfo> = mutableListOf()
    override fun getPermissionGroupInfo(groupName: String, flags: Int): PermissionGroupInfo = PermissionGroupInfo()
    override fun getAllPermissionGroups(flags: Int): MutableList<PermissionGroupInfo> = mutableListOf()
    override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo = ApplicationInfo()
    override fun getActivityInfo(component: ComponentName, flags: Int): ActivityInfo = ActivityInfo()
    override fun getReceiverInfo(component: ComponentName, flags: Int): ActivityInfo = ActivityInfo()
    override fun getServiceInfo(component: ComponentName, flags: Int): ServiceInfo = ServiceInfo()
    override fun getProviderInfo(component: ComponentName, flags: Int): ProviderInfo = ProviderInfo()
    override fun getInstalledPackages(flags: Int): MutableList<PackageInfo> = mutableListOf()
    override fun getPackagesHoldingPermissions(permissions: Array<out String>, flags: Int): MutableList<PackageInfo> =
        mutableListOf()
    override fun checkPermission(permName: String, packageName: String): Int = PERMISSION_DENIED
    override fun isPermissionRevokedByPolicy(permName: String, packageName: String): Boolean = false
    override fun addPermission(info: PermissionInfo): Boolean = false
    override fun addPermissionAsync(info: PermissionInfo): Boolean = false
    override fun removePermission(permName: String) = Unit
    override fun checkSignatures(packageName1: String, packageName2: String): Int = SIGNATURE_NO_MATCH
    override fun checkSignatures(uid1: Int, uid2: Int): Int = SIGNATURE_NO_MATCH
    override fun getPackagesForUid(uid: Int): Array<String>? = null
    override fun getNameForUid(uid: Int): String? = null
    override fun getInstalledApplications(flags: Int): MutableList<ApplicationInfo> = mutableListOf()
    override fun isInstantApp(): Boolean = false
    override fun isInstantApp(packageName: String): Boolean = false
    override fun getInstantAppCookieMaxBytes(): Int = 0
    override fun getInstantAppCookie(): ByteArray = byteArrayOf()
    override fun clearInstantAppCookie() = Unit
    override fun updateInstantAppCookie(cookie: ByteArray?) = Unit
    override fun getSystemSharedLibraryNames(): Array<String>? = null
    override fun getSharedLibraries(flags: Int): MutableList<SharedLibraryInfo> = mutableListOf()
    override fun getChangedPackages(sequenceNumber: Int): ChangedPackages? = null
    override fun getSystemAvailableFeatures(): Array<FeatureInfo> = emptyArray()
    override fun hasSystemFeature(featureName: String): Boolean = false
    override fun hasSystemFeature(featureName: String, version: Int): Boolean = false
    override fun resolveActivity(intent: Intent, flags: Int): ResolveInfo? = null
    override fun queryIntentActivities(intent: Intent, flags: Int): MutableList<ResolveInfo> = mutableListOf()
    override fun queryIntentActivityOptions(
        caller: ComponentName?,
        specifics: Array<out Intent>?,
        intent: Intent,
        flags: Int
    ): MutableList<ResolveInfo> = mutableListOf()
    override fun queryBroadcastReceivers(intent: Intent, flags: Int): MutableList<ResolveInfo> = mutableListOf()
    override fun resolveService(intent: Intent, flags: Int): ResolveInfo? = null
    override fun queryIntentServices(intent: Intent, flags: Int): MutableList<ResolveInfo> = mutableListOf()
    override fun queryIntentContentProviders(intent: Intent, flags: Int): MutableList<ResolveInfo> = mutableListOf()
    override fun resolveContentProvider(authority: String, flags: Int): ProviderInfo? = null
    override fun queryContentProviders(processName: String?, uid: Int, flags: Int): MutableList<ProviderInfo> =
        mutableListOf()
    override fun getInstrumentationInfo(className: ComponentName, flags: Int): InstrumentationInfo =
        InstrumentationInfo()
    override fun queryInstrumentation(targetPackage: String, flags: Int): MutableList<InstrumentationInfo> =
        mutableListOf()
    override fun getDrawable(packageName: String, resid: Int, appInfo: ApplicationInfo?): Drawable? = null
    override fun getActivityIcon(activityName: ComponentName): Drawable = throw NameNotFoundException()
    override fun getActivityIcon(intent: Intent): Drawable = throw NameNotFoundException()
    override fun getActivityBanner(activityName: ComponentName): Drawable? = null
    override fun getActivityBanner(intent: Intent): Drawable? = null
    override fun getDefaultActivityIcon(): Drawable = throw NameNotFoundException()
    override fun getApplicationIcon(info: ApplicationInfo): Drawable = throw NameNotFoundException()
    override fun getApplicationIcon(packageName: String): Drawable = throw NameNotFoundException()
    override fun getApplicationBanner(info: ApplicationInfo): Drawable? = null
    override fun getApplicationBanner(packageName: String): Drawable? = null
    override fun getActivityLogo(activityName: ComponentName): Drawable? = null
    override fun getActivityLogo(intent: Intent): Drawable? = null
    override fun getApplicationLogo(info: ApplicationInfo): Drawable? = null
    override fun getApplicationLogo(packageName: String): Drawable? = null
    override fun getUserBadgedIcon(drawable: Drawable, user: UserHandle): Drawable = drawable
    override fun getUserBadgedDrawableForDensity(
        drawable: Drawable,
        user: UserHandle,
        badgeLocation: Rect?,
        badgeDensity: Int
    ): Drawable = drawable
    override fun getUserBadgedLabel(label: CharSequence, user: UserHandle): CharSequence = label
    override fun getText(packageName: String, resid: Int, appInfo: ApplicationInfo?): CharSequence? = null
    override fun getXml(packageName: String, resid: Int, appInfo: ApplicationInfo?): XmlResourceParser? = null
    override fun getApplicationLabel(info: ApplicationInfo): CharSequence = ""
    override fun getResourcesForActivity(activityName: ComponentName): Resources = fakeRes
    override fun getResourcesForApplication(app: ApplicationInfo): Resources = fakeRes
    override fun getResourcesForApplication(packageName: String): Resources = fakeRes
    override fun verifyPendingInstall(id: Int, verificationCode: Int) = Unit
    override fun extendVerificationTimeout(id: Int, verificationCodeAtTimeout: Int, millisecondsAfterTimeout: Long) =
        Unit
    override fun setInstallerPackageName(targetPackage: String, installerPackageName: String?) = Unit
    override fun getInstallerPackageName(packageName: String): String? = null
    override fun addPackageToPreferred(packageName: String) = Unit
    override fun removePackageFromPreferred(packageName: String) = Unit
    override fun getPreferredPackages(flags: Int): MutableList<PackageInfo> = mutableListOf()
    override fun addPreferredActivity(
        filter: IntentFilter,
        match: Int,
        set: Array<out ComponentName>?,
        activity: ComponentName
    ) = Unit
    override fun clearPackagePreferredActivities(packageName: String) = Unit
    override fun getPreferredActivities(
        outFilters: MutableList<IntentFilter>,
        outActivities: MutableList<ComponentName>,
        packageName: String?
    ): Int = 0
    override fun setComponentEnabledSetting(componentName: ComponentName, newState: Int, flags: Int) = Unit
    override fun getComponentEnabledSetting(componentName: ComponentName): Int = COMPONENT_ENABLED_STATE_DEFAULT
    override fun setApplicationEnabledSetting(packageName: String, newState: Int, flags: Int) = Unit
    override fun getApplicationEnabledSetting(packageName: String): Int = COMPONENT_ENABLED_STATE_DEFAULT
    override fun isSafeMode(): Boolean = false
    override fun setApplicationCategoryHint(packageName: String, categoryHint: Int) = Unit
    override fun getPackageInstaller(): PackageInstaller = throw UnsupportedOperationException()
    override fun canRequestPackageInstalls(): Boolean = false
}
