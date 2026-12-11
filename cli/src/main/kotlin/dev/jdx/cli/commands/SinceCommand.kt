package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import dev.jdx.cli.effectiveJson
import dev.jdx.index.since.JarSince
import dev.jdx.index.since.JdkSince
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * `jdx since <ref>` (issue #266, slice of #27): which JDK release introduced a
 * type or member, read from the running JDK's `lib/ct.sym` plus its runtime
 * image. In-process only: no classpath, no daemon, no network. The same answer is
 * the `since` wire command (MCP `jdx_since`, `GET /v1/since`, batch lines; issue #310).
 * With `--history JAR...` it answers for a library instead, comparing the listed
 * versions of its jar (issue #27).
 */
class SinceCommand(
    private val since: JdkSince = JdkSince(),
    private val terminate: (Int) -> Nothing = ::exitProcess,
) : CoreCliktCommand(name = "since") {
    override fun help(context: Context): String =
        "Which JDK release introduced a type or member: java.lang.String, " +
            "java.lang.String#isBlank (every overload) or java.util.List#of(java.lang.Object). " +
            "Reads the running JDK's lib/ct.sym (releases 8 and up) and its runtime image; " +
            "no classpath, no network. 'since 8 (or earlier)' means the oldest release ct.sym knows; " +
            "'since 19 (preview; final in 21)' marks an API first shipped as a preview. " +
            "Members inherited from a supertype are answered on the declaring type; a member a type " +
            "overrides only in a later release answers the earlier release it was inherited in. " +
            "With --history (repeat it, oldest version first, or name a directory of jars) it answers " +
            "for a library instead: the first listed version with the type or member, the version that " +
            "deprecated it and the version it disappeared in. " +
            "Exits 1 when the JDK (or no listed jar) has no such type or member, 5 when ct.sym or a jar is missing."

    private val ref by argument(
        help = "A fully qualified JDK type, 'Type#member' (every overload) or 'Type#member(params)'.",
    )

    private val history by option(
        "--history",
        help = "A version of the library's jar, oldest first; repeat it per version. A directory " +
            "means its *.jar files in version order. The label is the version in the file name " +
            "(guava-31.1-jre.jar is 31.1-jre). Switches the answer from the JDK to these jars.",
    ).multiple()

    private val json by option(
        "--json",
        help = "Emit machine-readable JSON instead of human-readable text (same information, D-007).",
    ).flag()

    override fun run() {
        val asJson = effectiveJson(json)
        if (history.isNotEmpty()) {
            val outcome = JarSince(JarSince.versionsOf(history.map { Path.of(it) })).query(ref)
            println(if (asJson) outcome.toJson() else outcome.renderText())
            if (outcome.exitCode != 0) terminate(outcome.exitCode)
            return
        }
        val outcome = since.query(ref)
        println(if (asJson) outcome.toJson() else outcome.renderText())
        if (outcome.exitCode != 0) terminate(outcome.exitCode)
    }
}
