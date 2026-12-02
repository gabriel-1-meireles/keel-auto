package android.net

import android.os.Parcel
import java.net.URI

/** Pure-JVM [Uri] test double bypassing the Android stub constructor via Unsafe allocation. */
@Suppress("TooManyFunctions")
internal class TestJvmUri : Uri() {
    var rawValue: String = ""

    override fun isHierarchical(): Boolean = true

    override fun isRelative(): Boolean = false

    override fun getScheme(): String? = runCatching { URI(rawValue).scheme }.getOrNull()

    override fun getSchemeSpecificPart(): String = rawValue.substringAfter(':', "")

    override fun getEncodedSchemeSpecificPart(): String = getSchemeSpecificPart()

    override fun getAuthority(): String? = runCatching { URI(rawValue).authority }.getOrNull()

    override fun getEncodedAuthority(): String? = runCatching { URI(rawValue).rawAuthority }.getOrNull()

    override fun getUserInfo(): String? = runCatching { URI(rawValue).userInfo }.getOrNull()

    override fun getEncodedUserInfo(): String? = runCatching { URI(rawValue).rawUserInfo }.getOrNull()

    override fun getHost(): String? = runCatching { URI(rawValue).host }.getOrNull()

    override fun getPort(): Int = runCatching { URI(rawValue).port }.getOrDefault(-1)

    override fun getPath(): String? = runCatching { URI(rawValue).path }.getOrNull()

    override fun getEncodedPath(): String? = runCatching { URI(rawValue).rawPath }.getOrNull()

    override fun getQuery(): String? = runCatching { URI(rawValue).query }.getOrNull()

    override fun getEncodedQuery(): String? = runCatching { URI(rawValue).rawQuery }.getOrNull()

    override fun getFragment(): String? = runCatching { URI(rawValue).fragment }.getOrNull()

    override fun getEncodedFragment(): String? = runCatching { URI(rawValue).rawFragment }.getOrNull()

    override fun getPathSegments(): MutableList<String> =
        getPath().orEmpty().split('/').filter(String::isNotEmpty).toMutableList()

    override fun getLastPathSegment(): String? = pathSegments.lastOrNull()

    override fun buildUpon(): Builder = throw UnsupportedOperationException()

    override fun toString(): String = rawValue

    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) = Unit

    companion object {
        fun of(raw: String): Uri {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = field.get(null)
            val allocated =
                unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, TestJvmUri::class.java)
            return (allocated as TestJvmUri).apply { rawValue = raw }
        }
    }
}
