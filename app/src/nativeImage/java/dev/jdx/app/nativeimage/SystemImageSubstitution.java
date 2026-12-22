package dev.jdx.app.nativeimage;

import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;

/**
 * Makes the native binary's {@code jrt:/} filesystem open the JDK that {@code NativeMain}
 * found (issue #31).
 *
 * <p>The original asks where its own class was loaded from and derives the JDK home from
 * that. In a native image every class reports the executable as its location, so the
 * original either fails or, for a binary kept in some {@code lib/} directory, picks that
 * directory's parent. {@code java.home} is the answer it gives on an ordinary JVM.
 */
@TargetClass(className = "jdk.internal.jrtfs.SystemImage")
final class SystemImageSubstitution {
    private SystemImageSubstitution() {
    }

    @Substitute
    private static String findHome() {
        return System.getProperty("java.home");
    }
}
