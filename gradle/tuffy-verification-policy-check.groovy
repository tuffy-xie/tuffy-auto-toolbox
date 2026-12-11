// Run separately with the installed offline Groovy runtime, not by adding a task to the reviewed Gradle graph.
def bridge = new Expando()
new GroovyShell(new Binding([ext: bridge])).evaluate(new File("gradle/tuffy-verification-policy.gradle"))
def policy = bridge.tuffyVerificationPolicy
def roots = [":app:testDebugUnitTest", ":app:testReleaseUnitTest", ":app:lintDebug", ":app:lintRelease",
    ":app:compileReleaseKotlin", ":app:compileReleaseJavaWithJavac"]
def good = [properties: [tuffyVerificationOnly: "true"], tasks: roots, exclusions: [], initScripts: [],
    includedBuilds: [], rootBuild: true, customFiles: false, configurationCache: false, buildCache: false,
    rerun: true, offline: true, continueOnFailure: true, parallel: false, workers: 1, version: "8.9"]
def fail = { String label, Closure operation ->
    try {
        operation.call()
        throw new AssertionError("expected a refused request: " + label)
    } catch (IllegalArgumentException e) {
        assert e.message.startsWith("Tuffy verification-only:")
    }
}
policy.requireInvocation(good)
[
    [tasks: roots.drop(1)], [tasks: roots + ":app:help"], [tasks: roots.drop(1) + "testDebugUnitTest"],
    [tasks: roots.drop(1) + ":app:testReleaseUnitTest"], [tasks: roots + ":app:assembleRelease"],
    [tasks: roots + ":app:installDebug"], [exclusions: [":app:preReleaseBuild"]],
    [initScripts: ["example-init.gradle"]], [includedBuilds: ["example-composite"]],
    [rootBuild: false], [customFiles: true], [buildCache: true], [configurationCache: true],
    [offline: false], [rerun: false], [continueOnFailure: false], [parallel: true], [workers: 2],
    [properties: [tuffyVerificationOnly: "false"]], [properties: good.properties + [extra: "flag"]]
].eachWithIndex { changed, i ->
    fail("invocation " + i) { policy.requireInvocation(good + changed) }
}
def known = new File("gradle/tuffy-verification-task-paths.txt").readLines("UTF-8")
policy.requireGraph(known, known, true)
policy.requireGraph(known, known.reverse(), true)
fail("missing dependency") { policy.requireGraph(known, known.drop(1), true) }
fail("extra dependency or finalizer") { policy.requireGraph(known, known + ":app:unexpected", true) }
fail("unknown replacement") { policy.requireGraph(known, known.drop(1) + ":app:unexpected", true) }
fail("duplicate") { policy.requireGraph(known, known.drop(1) + known[-1], true) }
fail("real APK output task") { policy.requireGraph(known, known.drop(1) + ":app:packageRelease", true) }
fail("composite graph") { policy.requireGraph(known, known, false) }
fail("changed reviewed manifest") { policy.requireGraph(known.drop(1) + ":app:unexpected", known, true) }
for (name in ["Tuffy.apk", "tuffy.AAB", "release.apks", "my.apk.tmp", "split.idsig"]) assert policy.artifactFile(name)
for (name in ["R.jar", "lint-results-release.xml", "AndroidManifest.xml"]) assert !policy.artifactFile(name)
assert policy.artifactTaskType("PackageAndroidArtifact_Decorated")
assert !policy.artifactTaskType("LinkApplicationAndroidResourcesTask_Decorated")
println("verification-only policy: admitted frozen graph, refused altered roots/flags/tasks/artifacts")
