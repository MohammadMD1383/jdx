package dev.jdx.core.paths

/**
 * Whether this process is the GraalVM native binary (issue #31) or an ordinary JVM.
 *
 * The native binary cannot define classes at run time, has no fat jar and no running
 * JDK. Code that needs one of those asks here and says so, instead of failing with a
 * class-loading error that reads like a broken install.
 */
public object NativeImage {
    /** GraalVM sets this property to `runtime` inside an image (and `buildtime` while building one). */
    public const val IMAGE_CODE_PROPERTY: String = "org.graalvm.nativeimage.imagecode"

    /** True inside the native binary. Read on every call: image build time must not bake it in. */
    public fun isNative(): Boolean = System.getProperty(IMAGE_CODE_PROPERTY) == "runtime"
}
