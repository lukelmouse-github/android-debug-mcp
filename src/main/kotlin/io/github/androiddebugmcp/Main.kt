package io.github.androiddebugmcp

import com.sun.jdi.ArrayReference
import com.sun.jdi.Bootstrap
import com.sun.jdi.BooleanValue
import com.sun.jdi.ByteValue
import com.sun.jdi.CharValue
import com.sun.jdi.ClassType
import com.sun.jdi.DoubleValue
import com.sun.jdi.Field
import com.sun.jdi.FloatValue
import com.sun.jdi.IntegerValue
import com.sun.jdi.InterfaceType
import com.sun.jdi.LongValue
import com.sun.jdi.LocalVariable
import com.sun.jdi.ObjectReference
import com.sun.jdi.ShortValue
import com.sun.jdi.StackFrame
import com.sun.jdi.StringReference
import com.sun.jdi.ThreadReference
import com.sun.jdi.Value
import com.sun.jdi.VirtualMachine
import com.sun.jdi.event.BreakpointEvent
import com.sun.jdi.event.ClassPrepareEvent
import com.sun.jdi.event.EventSet
import com.sun.jdi.request.BreakpointRequest
import com.sun.jdi.request.ClassPrepareRequest
import com.sun.jdi.request.EventRequest
import org.w3c.dom.Element
import java.io.BufferedInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.min

fun main() {
    McpServer(AndroidDebugService()).serve()
}

private class McpServer(private val service: AndroidDebugService) {
    private val input = BufferedInputStream(System.`in`)

    fun serve() {
        while (true) {
            val raw = readFrame() ?: break
            val request = Json.parse(raw) as? Map<*, *> ?: continue
            val id = request["id"]
            val method = request["method"] as? String ?: continue
            val params = request["params"] as? Map<*, *> ?: emptyMap<String, Any?>()

            val response = try {
                when (method) {
                    "initialize" -> ok(id, mapOf("protocolVersion" to "2024-11-05", "capabilities" to mapOf("tools" to mapOf<String, Any>()), "serverInfo" to mapOf("name" to "android-debug-mcp", "version" to "0.1.0")))
                    "tools/list" -> ok(id, mapOf("tools" to tools()))
                    "tools/call" -> {
                        val name = params["name"] as? String ?: error("missing tool name")
                        val args = (params["arguments"] as? Map<*, *>) ?: emptyMap<String, Any?>()
                        ok(id, mapOf("content" to listOf(mapOf("type" to "text", "text" to Json.stringify(service.call(name, args))))))
                    }
                    "notifications/initialized" -> null
                    else -> ok(id, mapOf<String, Any?>())
                }
            } catch (t: Throwable) {
                err(id, -32000, t.message ?: t.javaClass.name)
            }
            if (response != null) writeFrame(Json.stringify(response))
        }
    }

    private fun tools(): List<Map<String, Any?>> = listOf(
        tool("device_list", "List adb devices", mapOf()),
        tool("screen_snapshot", "Capture Android screen UI tree, screenshot path, size, and activity", mapOf(
            "deviceSerial" to str(false), "sessionId" to str(false), "includeScreenshot" to bool(false), "includeUiTree" to bool(false)
        )),
        tool("action_execute", "Execute an allowlisted Android input action", mapOf(
            "deviceSerial" to str(false), "sessionId" to str(false), "action" to obj(true)
        )),
        tool("source_resolve", "Resolve a JVM/Kotlin class name to candidate source files across modules and source sets", mapOf(
            "sessionId" to str(false), "className" to str(true), "projectRoot" to str(false), "projectRoots" to arr(false, "string"), "sourceRoots" to arr(false, "string"),
            "sourceSets" to arr(false, "string"), "includeGenerated" to bool(false), "maxResults" to num(false)
        )),
        tool("debug_attach", "Attach to a debuggable Android app process", mapOf(
            "packageName" to str(true), "processName" to str(false), "deviceSerial" to str(false), "port" to num(false)
        )),
        tool("debug_detach", "Detach a debug session", mapOf("sessionId" to str(true))),
        tool("debug_set_breakpoint", "Set class + line breakpoint", mapOf(
            "sessionId" to str(true), "className" to str(true), "line" to num(true), "condition" to str(false)
        )),
        tool("debug_clear_breakpoint", "Clear breakpoint", mapOf("sessionId" to str(true), "breakpointId" to str(true))),
        tool("debug_list_breakpoints", "List breakpoints", mapOf("sessionId" to str(true))),
        tool("debug_wait_event", "Wait for breakpoint hit", mapOf(
            "sessionId" to str(true), "timeoutMs" to num(false), "includeLocals" to bool(false), "includeScreen" to bool(false)
        )),
        tool("debug_read_variables", "Read selected variables or fields from the current suspended breakpoint frame", mapOf(
            "sessionId" to str(true), "frameId" to num(false), "paths" to arr(true, "string"),
            "autoResolveFrame" to bool(false), "frameSearchLimit" to num(false), "pathAliases" to obj(false),
            "maxDepth" to num(false), "maxFields" to num(false), "maxArrayItems" to num(false), "maxStringLength" to num(false),
            "projection" to obj(false), "includeFields" to arr(false, "string"), "excludeFields" to arr(false, "string"),
            "includeTypes" to arr(false, "string"), "excludeTypes" to arr(false, "string"),
            "artifactThresholdBytes" to num(false), "outputDir" to str(false), "forceArtifact" to bool(false)
        )),
        tool("debug_set_breakpoint_group", "Set multiple candidate breakpoints and optionally continue until required variables are readable", mapOf(
            "sessionId" to str(true), "name" to str(false), "candidates" to arrObj(true),
            "requiredPaths" to arr(false, "string"), "autoResumeUntilReadable" to bool(false), "frameSearchLimit" to num(false)
        )),
        tool("debug_clear_breakpoint_group", "Clear a candidate breakpoint group", mapOf("sessionId" to str(true), "groupId" to str(true))),
        tool("debug_list_breakpoint_groups", "List candidate breakpoint groups", mapOf("sessionId" to str(true))),
        tool("debug_resume", "Resume suspended debug event", mapOf("sessionId" to str(true))),
        tool("debug_frame_snapshot", "Capture and cache stack frames from the current suspended debug event", mapOf(
            "sessionId" to str(true), "depth" to num(false), "includeLocals" to bool(false)
        )),
        tool("debug_get_snapshot", "Return a cached frame snapshot by snapshotId", mapOf(
            "sessionId" to str(true), "snapshotId" to str(true)
        )),
        tool("debug_breakpoint_results", "Return breakpoint evidence grouped by source line and ordered by hit sequence", mapOf(
            "sessionId" to str(true), "key" to str(false), "maxHits" to num(false)
        )),
        tool("debug_clear_breakpoint_results", "Clear recorded breakpoint evidence for a debug session", mapOf(
            "sessionId" to str(true)
        )),
        tool("debug_run_plan", "Run a one-off debug plan inside the MCP server", mapOf(
            "sessionId" to str(true), "plan" to obj(true)
        )),
        tool("debug_plan_events", "Wait for or read debug plan progress events", mapOf(
            "sessionId" to str(true), "planId" to str(true), "afterSeq" to num(false), "timeoutMs" to num(false)
        )),
        tool("debug_get_plan_report", "Return the current or final report for a debug plan", mapOf(
            "sessionId" to str(true), "planId" to str(true)
        )),
        tool("debug_abort_plan", "Abort a running debug plan and resume any paused event it owns", mapOf(
            "sessionId" to str(true), "planId" to str(true)
        )),
        tool("debug_pause_plan", "Ask a running debug plan to pause at the next handled debug event", mapOf(
            "sessionId" to str(true), "planId" to str(true)
        )),
        tool("timeline_get", "Return the recorded runtime timeline for a debug session", mapOf(
            "sessionId" to str(true)
        )),
        tool("timeline_export", "Export the recorded runtime timeline as session.json and optional session.html", mapOf(
            "sessionId" to str(true), "outputDir" to str(false), "includeHtml" to bool(false)
        )),
        tool("timeline_clear", "Clear a recorded runtime timeline", mapOf("sessionId" to str(true)))
    )

    private fun tool(name: String, description: String, props: Map<String, Map<String, Any?>>): Map<String, Any?> {
        val required = props.filter { it.value["required"] == true }.keys.toList()
        val properties = props.mapValues { (_, v) -> v.filterKeys { it != "required" } }
        return mapOf(
            "name" to name,
            "description" to description,
            "inputSchema" to mapOf("type" to "object", "properties" to properties, "required" to required)
        )
    }

    private fun str(required: Boolean) = mapOf("type" to "string", "required" to required)
    private fun num(required: Boolean) = mapOf("type" to "number", "required" to required)
    private fun bool(required: Boolean) = mapOf("type" to "boolean", "required" to required)
    private fun obj(required: Boolean) = mapOf("type" to "object", "required" to required)
    private fun arr(required: Boolean, itemType: String) = mapOf("type" to "array", "items" to mapOf("type" to itemType), "required" to required)
    private fun arrObj(required: Boolean) = mapOf("type" to "array", "items" to mapOf("type" to "object"), "required" to required)

    private fun ok(id: Any?, result: Any?) = mapOf("jsonrpc" to "2.0", "id" to id, "result" to result)
    private fun err(id: Any?, code: Int, message: String) = mapOf("jsonrpc" to "2.0", "id" to id, "error" to mapOf("code" to code, "message" to message))

    private fun readFrame(): String? {
        val headers = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            headers.append(b.toChar())
            if (headers.endsWith("\r\n\r\n")) break
        }
        val length = headers.lines().firstNotNullOfOrNull {
            val parts = it.split(":", limit = 2)
            if (parts.size == 2 && parts[0].equals("Content-Length", true)) parts[1].trim().toIntOrNull() else null
        } ?: error("missing Content-Length")
        val bytes = input.readNBytes(length)
        return bytes.toString(StandardCharsets.UTF_8)
    }

    private fun writeFrame(json: String) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        System.out.write("Content-Length: ${bytes.size}\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
        System.out.write(bytes)
        System.out.flush()
    }
}

private class AndroidDebugService {
    private val adb = AdbClient(System.getenv("ANDROID_DEBUG_MCP_ADB") ?: "adb")
    private val sessions = ConcurrentHashMap<String, DebugSession>()
    private val timelines = ConcurrentHashMap<String, TimelineRecorder>()
    private val breakpointEvidenceArchives = ConcurrentHashMap<String, Map<String, Any?>>()

    fun call(name: String, args: Map<*, *>): Any? = when (name) {
        "device_list" -> adb.devices()
        "screen_snapshot" -> screenSnapshot(args)
        "action_execute" -> executeAction(args)
        "source_resolve" -> sourceResolve(args)
        "debug_attach" -> debugAttach(args)
        "debug_detach" -> debugDetach(str(args, "sessionId"))
        "debug_set_breakpoint" -> debugSetBreakpoint(args)
        "debug_clear_breakpoint" -> debugClearBreakpoint(args)
        "debug_list_breakpoints" -> session(str(args, "sessionId")).listBreakpoints()
        "debug_wait_event" -> debugWaitEvent(args)
        "debug_read_variables" -> debugReadVariables(args)
        "debug_set_breakpoint_group" -> debugSetBreakpointGroup(args)
        "debug_clear_breakpoint_group" -> debugClearBreakpointGroup(args)
        "debug_list_breakpoint_groups" -> session(str(args, "sessionId")).listBreakpointGroups()
        "debug_resume" -> debugResume(str(args, "sessionId"))
        "debug_frame_snapshot" -> debugFrameSnapshot(args)
        "debug_get_snapshot" -> debugGetSnapshot(args)
        "debug_breakpoint_results" -> debugBreakpointResults(args)
        "debug_clear_breakpoint_results" -> debugClearBreakpointResults(args)
        "debug_run_plan" -> debugRunPlan(args)
        "debug_plan_events" -> debugPlanEvents(args)
        "debug_get_plan_report" -> debugGetPlanReport(args)
        "debug_abort_plan" -> debugAbortPlan(args)
        "debug_pause_plan" -> debugPausePlan(args)
        "timeline_get" -> timelineWithEvidence(str(args, "sessionId"))
        "timeline_export" -> timelineExport(args)
        "timeline_clear" -> timelineClear(str(args, "sessionId"))
        else -> error("unknown tool: $name")
    }

    private fun debugAttach(args: Map<*, *>): Map<String, Any?> {
        val device = args["deviceSerial"] as? String
        val pkg = str(args, "packageName")
        val processName = args["processName"] as? String
        val port = int(args, "port", 8700)
        val pid = adb.pidOf(device, processName ?: pkg)
        adb.forward(device, port, pid)
        val vm = JdiConnector.attach(port)
        val id = "session-" + UUID.randomUUID().toString()
        sessions[id] = DebugSession(id, device, pkg, processName, pid, port, vm, adb)
        val result = mapOf("sessionId" to id, "packageName" to pkg, "processName" to processName, "pid" to pid, "port" to port)
        timelines[id] = TimelineRecorder(id, device, pkg, processName, pid, port).also {
            it.record("debug_attach", "Attached to ${processName ?: pkg}", result)
        }
        return result
    }

    private fun sourceResolve(args: Map<*, *>): Map<String, Any?> {
        val result = SourceResolver.resolve(sourceResolveOptions(args))
        (args["sessionId"] as? String)?.let { sessionId ->
            timelineOrNull(sessionId)?.record(
                "source_resolve",
                "Resolved source for ${result["className"]}",
                result
            )
        }
        return result
    }

    private fun debugDetach(sessionId: String): Map<String, Any?> {
        val s = sessions.remove(sessionId) ?: error("session not found: $sessionId")
        runCatching { s.abortRunningPlan("debug_detach") }
        val evidence = s.breakpointResults(maxHits = 5000)
        breakpointEvidenceArchives[sessionId] = evidence
        runCatching { s.vm.dispose() }
        runCatching { adb.removeForward(s.deviceSerial, s.port) }
        val result = mapOf("detached" to true, "sessionId" to sessionId, "breakpointEvidence" to evidence)
        timelineOrNull(sessionId)?.record("debug_detach", "Detached debug session", result)
        return result
    }

    private fun executeAction(args: Map<*, *>): Map<String, Any?> {
        val device = args["deviceSerial"] as? String
        val action = args["action"] as? Map<*, *> ?: error("action must be object")
        (args["sessionId"] as? String)?.let { session(it).requireNoRunningPlan("action_execute") }
        val result = adb.executeAction(device, action)
        optionalTimeline(args)?.record("action_execute", "Executed Android input action ${action["type"]}", mapOf("action" to action, "result" to result))
        return result
    }

    private fun screenSnapshot(args: Map<*, *>): Map<String, Any?> {
        val device = args["deviceSerial"] as? String
        val includeScreenshot = bool(args, "includeScreenshot", true)
        val includeUiTree = bool(args, "includeUiTree", true)
        val id = "screen-" + Instant.now().toEpochMilli()
        val outDir = File(System.getProperty("java.io.tmpdir"), "android-debug-mcp").also { it.mkdirs() }
        val screenshot = if (includeScreenshot) {
            val file = File(outDir, "$id.png")
            adb.screenshot(device, file)
            mapOf("mimeType" to "image/png", "path" to file.absolutePath)
        } else null
        val ui = if (includeUiTree) adb.uiTree(device) else ""
        val nodes = if (includeUiTree) UiNodeParser.parse(ui) else emptyList()
        val result = mapOf(
            "snapshotId" to id,
            "deviceSerial" to device,
            "screenSize" to adb.screenSize(device),
            "currentActivity" to adb.currentActivity(device),
            "screenshot" to screenshot,
            "nodes" to nodes
        )
        optionalTimeline(args)?.record("screen_snapshot", "Captured Android screen snapshot", result)
        return result
    }

    private fun session(id: String) = sessions[id] ?: error("session not found: $id")
    private fun sessionOrNull(id: String) = sessions[id]
    private fun timeline(id: String) = timelines[id] ?: error("timeline not found: $id")
    private fun timelineOrNull(id: String) = timelines[id]
    private fun optionalTimeline(args: Map<*, *>) = (args["sessionId"] as? String)?.let { timelineOrNull(it) }

    private fun debugSetBreakpoint(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val className = str(args, "className")
        val line = int(args, "line")
        val condition = args["condition"] as? String
        val s = session(sessionId)
        s.requireNoRunningPlan("debug_set_breakpoint")
        val result = s.setBreakpoint(className, line, condition)
        timelineOrNull(sessionId)?.record(
            "debug_set_breakpoint",
            "Set breakpoint $className:$line",
            mapOf("className" to className, "line" to line, "condition" to condition, "result" to result)
        )
        return result
    }

    private fun debugClearBreakpoint(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val breakpointId = str(args, "breakpointId")
        val s = session(sessionId)
        s.requireNoRunningPlan("debug_clear_breakpoint")
        val result = s.clearBreakpoint(breakpointId)
        timelineOrNull(sessionId)?.record("debug_clear_breakpoint", "Cleared breakpoint $breakpointId", result)
        return result
    }

    private fun debugWaitEvent(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val s = session(sessionId)
        s.requireNoRunningPlan("debug_wait_event")
        val result = s.waitEvent(long(args, "timeoutMs", 15000L), bool(args, "includeLocals", false), bool(args, "includeScreen", false)) {
            screenSnapshot(mapOf("deviceSerial" to it.deviceSerial, "includeScreenshot" to true, "includeUiTree" to true))
        }
        val event = result["event"]?.toString() ?: "debug_wait_event"
        val summary = when (event) {
            "breakpoint_hit" -> "Breakpoint hit ${result["className"]}:${result["line"]}"
            "breakpoint_skipped" -> "Breakpoint skipped by condition"
            "timeout" -> "Wait event timed out"
            else -> "Wait event returned $event"
        }
        timelineOrNull(sessionId)?.record(event, summary, result)
        return result
    }

    private fun debugReadVariables(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val frameId = int(args, "frameId", 0)
        val paths = stringList(args, "paths")
        val s = session(sessionId)
        s.requireNoRunningPlan("debug_read_variables")
        val result = s.readVariables(frameId, paths, renderOptions(args), variableResolveOptions(args))
        timelineOrNull(sessionId)?.record(
            "debug_read_variables",
            "Read ${paths.size} variable path(s) from frame $frameId",
            mapOf("frameId" to frameId, "paths" to paths, "result" to result)
        )
        return result
    }

    private fun debugSetBreakpointGroup(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val name = args["name"] as? String
        val candidates = objectList(args, "candidates")
        val requiredPaths = (args["requiredPaths"] as? Iterable<*>)?.mapNotNull { it?.toString() } ?: emptyList()
        val autoResumeUntilReadable = bool(args, "autoResumeUntilReadable", requiredPaths.isNotEmpty())
        val frameSearchLimit = int(args, "frameSearchLimit", 20).coerceIn(1, 100)
        val s = session(sessionId)
        s.requireNoRunningPlan("debug_set_breakpoint_group")
        val result = s.setBreakpointGroup(name, candidates, requiredPaths, autoResumeUntilReadable, frameSearchLimit)
        timelineOrNull(sessionId)?.record("debug_set_breakpoint_group", "Set candidate breakpoint group ${result["groupId"]}", result)
        return result
    }

    private fun debugClearBreakpointGroup(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val groupId = str(args, "groupId")
        val s = session(sessionId)
        s.requireNoRunningPlan("debug_clear_breakpoint_group")
        val result = s.clearBreakpointGroup(groupId)
        timelineOrNull(sessionId)?.record("debug_clear_breakpoint_group", "Cleared candidate breakpoint group $groupId", result)
        return result
    }

    private fun debugResume(sessionId: String): Map<String, Any?> {
        val s = session(sessionId)
        s.requireNoRunningPlan("debug_resume")
        val result = s.resume()
        timelineOrNull(sessionId)?.record("debug_resume", "Resumed suspended debug event", result)
        return result
    }

    private fun debugFrameSnapshot(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val result = session(sessionId).frameSnapshot(
            depth = int(args, "depth", 8).coerceIn(1, 100),
            includeLocals = bool(args, "includeLocals", false),
            reason = "manual"
        )
        timelineOrNull(sessionId)?.record(
            "debug_frame_snapshot",
            "Captured frame snapshot ${result["snapshotId"]}",
            result
        )
        return result
    }

    private fun debugGetSnapshot(args: Map<*, *>): Map<String, Any?> =
        session(str(args, "sessionId")).getSnapshot(str(args, "snapshotId"))

    private fun debugBreakpointResults(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val key = args["key"] as? String
        val maxHits = int(args, "maxHits", 200).coerceIn(1, 5000)
        return sessionOrNull(sessionId)?.breakpointResults(key, maxHits)
            ?: breakpointEvidenceArchives[sessionId]?.let { archivedBreakpointResults(it, key, maxHits) }
            ?: error("session not found: $sessionId")
    }

    private fun debugClearBreakpointResults(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val activeSession = sessionOrNull(sessionId)
        activeSession?.requireNoRunningPlan("debug_clear_breakpoint_results")
        val activeCleared = activeSession?.let {
            it.clearBreakpointResults()
            true
        } ?: false
        val archivedCleared = breakpointEvidenceArchives.remove(sessionId) != null
        if (!activeCleared && !archivedCleared) error("session not found: $sessionId")
        return mapOf("sessionId" to sessionId, "cleared" to true, "activeCleared" to activeCleared, "archivedCleared" to archivedCleared)
    }

    private fun debugRunPlan(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        val plan = args["plan"] as? Map<*, *> ?: error("plan must be object")
        val result = session(sessionId).runPlan(plan, adb, timelineOrNull(sessionId))
        timelineOrNull(sessionId)?.record("debug_run_plan", "Started debug plan ${result["planId"]}", result)
        return result
    }

    private fun debugPlanEvents(args: Map<*, *>): Map<String, Any?> =
        session(str(args, "sessionId")).planEvents(
            planId = str(args, "planId"),
            afterSeq = long(args, "afterSeq", 0L),
            timeoutMs = long(args, "timeoutMs", 0L).coerceIn(0L, 120000L)
        )

    private fun debugGetPlanReport(args: Map<*, *>): Map<String, Any?> =
        session(str(args, "sessionId")).planReport(str(args, "planId"))

    private fun debugAbortPlan(args: Map<*, *>): Map<String, Any?> =
        session(str(args, "sessionId")).abortPlan(str(args, "planId"), "debug_abort_plan")

    private fun debugPausePlan(args: Map<*, *>): Map<String, Any?> =
        session(str(args, "sessionId")).pausePlan(str(args, "planId"))

    private fun timelineWithEvidence(sessionId: String): Map<String, Any?> =
        timeline(sessionId).snapshot(mapOf("breakpointEvidence" to breakpointEvidenceFor(sessionId)))

    private fun timelineExport(args: Map<*, *>): Map<String, Any?> {
        val sessionId = str(args, "sessionId")
        return timeline(sessionId).export(
            outputDir = args["outputDir"] as? String,
            includeHtml = bool(args, "includeHtml", true),
            extra = mapOf("breakpointEvidence" to breakpointEvidenceFor(sessionId))
        )
    }

    private fun breakpointEvidenceFor(sessionId: String): Map<String, Any?> =
        sessionOrNull(sessionId)?.breakpointResults(maxHits = 500)
            ?: breakpointEvidenceArchives[sessionId]
            ?: emptyBreakpointEvidence(sessionId)

    private fun emptyBreakpointEvidence(sessionId: String): Map<String, Any?> = mapOf(
        "sessionId" to sessionId,
        "hitCount" to 0,
        "groupCount" to 0,
        "breakpointResults" to emptyMap<String, Any?>(),
        "breakpointOrder" to emptyList<Map<String, Any?>>()
    )

    private fun archivedBreakpointResults(evidence: Map<String, Any?>, key: String?, maxHits: Int): Map<String, Any?> {
        if (key == null && maxHits >= 5000) return evidence
        val groups = evidence["breakpointResults"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val filteredGroups = linkedMapOf<String, Map<String, Any?>>()
        var selectedHitCount = 0
        groups.forEach { (groupKey, groupValue) ->
            val displayKey = groupKey?.toString() ?: return@forEach
            val group = groupValue as? Map<*, *> ?: return@forEach
            val canonicalKeys = (group["canonicalKeys"] as? Iterable<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            if (key != null && displayKey != key && !canonicalKeys.contains(key)) return@forEach
            val hits = (group["hits"] as? Iterable<*>)?.mapNotNull { it as? Map<*, *> } ?: emptyList()
            val hitCount = (group["hitCount"] as? Number)?.toInt() ?: hits.size
            selectedHitCount += hitCount
            filteredGroups[displayKey] = mapOf(
                "displayKey" to displayKey,
                "canonicalKeys" to canonicalKeys,
                "hitCount" to hitCount,
                "returnedHits" to min(maxHits, hits.size),
                "firstSeq" to group["firstSeq"],
                "lastSeq" to group["lastSeq"],
                "hits" to hits.takeLast(maxHits).map { hit -> hit.entries.associate { it.key.toString() to it.value } }
            )
        }
        val order = (evidence["breakpointOrder"] as? Iterable<*>)?.mapNotNull { item ->
            val event = item as? Map<*, *> ?: return@mapNotNull null
            val displayKey = event["displayKey"]?.toString()
            val canonicalKey = event["canonicalKey"]?.toString()
            if (key == null || displayKey == key || canonicalKey == key) {
                event.entries.associate { it.key.toString() to it.value }
            } else {
                null
            }
        } ?: emptyList()
        return mapOf(
            "sessionId" to (evidence["sessionId"] ?: ""),
            "hitCount" to selectedHitCount,
            "groupCount" to filteredGroups.size,
            "breakpointResults" to filteredGroups,
            "breakpointOrder" to order
        )
    }

    private fun timelineClear(sessionId: String): Map<String, Any?> {
        val removed = timelines.remove(sessionId) != null
        breakpointEvidenceArchives.remove(sessionId)
        return mapOf("cleared" to removed, "sessionId" to sessionId)
    }
}

private class AdbClient(private val adbPath: String = "adb") {
    fun devices(): List<Map<String, Any?>> {
        val out = run(listOf(adbPath, "devices")).stdout.lines().drop(1)
        return out.mapNotNull {
            val parts = it.trim().split(Regex("\\s+"))
            if (parts.size >= 2) mapOf("serial" to parts[0], "state" to parts[1]) else null
        }
    }

    fun pidOf(device: String?, processName: String): Int {
        val out = run(adb(device, "shell", "pidof", "-s", processName)).stdout.trim()
        return out.toIntOrNull() ?: error("pid not found for $processName")
    }

    fun forward(device: String?, port: Int, pid: Int) {
        run(adb(device, "forward", "tcp:$port", "jdwp:$pid"))
    }

    fun removeForward(device: String?, port: Int) {
        run(adb(device, "forward", "--remove", "tcp:$port"), check = false)
    }

    fun screenshot(device: String?, file: File) {
        val result = run(adb(device, "exec-out", "screencap", "-p"), binary = true)
        file.writeBytes(result.bytes)
    }

    fun uiTree(device: String?): String {
        run(adb(device, "shell", "uiautomator", "dump", "--compressed", "/sdcard/window.xml"), check = false)
        return run(adb(device, "exec-out", "cat", "/sdcard/window.xml"), check = false).stdout
    }

    fun screenSize(device: String?): Map<String, Int>? {
        val out = run(adb(device, "shell", "wm", "size"), check = false).stdout
        val match = Regex("(\\d+)x(\\d+)").find(out) ?: return null
        return mapOf("width" to match.groupValues[1].toInt(), "height" to match.groupValues[2].toInt())
    }

    fun currentActivity(device: String?): String? {
        val out = run(adb(device, "shell", "dumpsys", "window"), check = false).stdout
        return Regex("mCurrentFocus=.*? ([^} ]+)}").find(out)?.groupValues?.getOrNull(1)
            ?: Regex("mFocusedApp=.*? ([^} ]+)}").find(out)?.groupValues?.getOrNull(1)
    }

    fun executeAction(device: String?, action: Map<*, *>): Map<String, Any?> {
        val type = action["type"] as? String ?: error("action.type is required")
        return when (type) {
            "tap" -> runSingleAction(type, adb(device, "shell", "input", "tap", int(action, "x").toString(), int(action, "y").toString()))
            "swipe" -> runSingleAction(type, adb(device, "shell", "input", "swipe", int(action, "x1").toString(), int(action, "y1").toString(), int(action, "x2").toString(), int(action, "y2").toString(), int(action, "durationMs", 300).toString()))
            "text" -> runSingleAction(type, adb(device, "shell", "input", "text", (action["text"] as? String ?: "").replace(" ", "%s")))
            "keyevent" -> runSingleAction(type, adb(device, "shell", "input", "keyevent", action["key"]?.toString() ?: error("action.key is required")))
            "back" -> runSingleAction(type, adb(device, "shell", "input", "keyevent", "KEYCODE_BACK"))
            "home" -> runSingleAction(type, adb(device, "shell", "input", "keyevent", "KEYCODE_HOME"))
            "enter" -> runSingleAction(type, adb(device, "shell", "input", "keyevent", "KEYCODE_ENTER"))
            "launch" -> runSingleAction(type, adb(device, "shell", "monkey", "-p", action["packageName"]?.toString() ?: error("packageName required"), "-c", "android.intent.category.LAUNCHER", "1"))
            "tap_bounds" -> tapBounds(device, action)
            "tap_text" -> tapNode(device, action, "text", str(action, "text"))
            "tap_content_desc" -> tapNode(device, action, "contentDescription", contentDescriptionQuery(action))
            "scroll_to_text" -> scrollToText(device, action)
            "pull_to_refresh" -> pullToRefresh(device, action)
            else -> error("unsupported action type: $type")
        }
    }

    private fun runSingleAction(type: String, command: List<String>, extra: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        run(command)
        return actionResult(type, listOf(command), extra)
    }

    private fun tapBounds(device: String?, action: Map<*, *>): Map<String, Any?> {
        val bounds = UiBounds.fromAction(action)
        val center = bounds.center()
        val command = tapCommand(device, center.x, center.y)
        return runSingleAction(
            "tap_bounds",
            command,
            mapOf("bounds" to bounds.toMap(), "center" to center.toMap())
        )
    }

    private fun tapNode(device: String?, action: Map<*, *>, field: String, query: String): Map<String, Any?> {
        val nodes = UiNodeParser.parse(uiTree(device))
        val match = UiNodeMatcher.find(nodes, field, query, action)
            ?: error("no UI node matched $field=${query.quoteForError()}")
        val center = UiNodeMatcher.center(match) ?: error("matched UI node has no bounds")
        val command = tapCommand(device, center.x, center.y)
        return runSingleAction(
            action["type"]?.toString() ?: "tap_node",
            command,
            mapOf(
                "query" to query,
                "field" to field,
                "match" to match,
                "center" to center.toMap()
            )
        )
    }

    private fun scrollToText(device: String?, action: Map<*, *>): Map<String, Any?> {
        val query = str(action, "text")
        val maxSwipes = int(action, "maxSwipes", 8).coerceIn(0, 50)
        val waitMs = int(action, "waitMs", 400).coerceIn(0, 5000)
        val commands = mutableListOf<List<String>>()
        for (attempt in 0..maxSwipes) {
            val nodes = UiNodeParser.parse(uiTree(device))
            val match = UiNodeMatcher.find(nodes, "text", query, action)
            if (match != null) {
                return actionResult(
                    "scroll_to_text",
                    commands,
                    mapOf(
                        "found" to true,
                        "query" to query,
                        "swipes" to attempt,
                        "match" to match,
                        "center" to UiNodeMatcher.center(match)?.toMap()
                    )
                )
            }
            if (attempt == maxSwipes) break
            val command = scrollCommand(device, action)
            run(command)
            commands += command
            if (waitMs > 0) Thread.sleep(waitMs.toLong())
        }
        return actionResult(
            "scroll_to_text",
            commands,
            mapOf("ok" to false, "found" to false, "query" to query, "swipes" to commands.size)
        )
    }

    private fun pullToRefresh(device: String?, action: Map<*, *>): Map<String, Any?> {
        val size = screenSize(device) ?: error("screen size unavailable")
        val width = size["width"] ?: error("screen width unavailable")
        val height = size["height"] ?: error("screen height unavailable")
        val x = int(action, "x", width / 2)
        val y1 = int(action, "startY", (height * 0.24).toInt())
        val y2 = int(action, "endY", (height * 0.78).toInt())
        val duration = int(action, "durationMs", 650).coerceIn(1, 5000)
        val repeat = int(action, "repeat", 1).coerceIn(1, 5)
        val waitMs = int(action, "waitMs", 800).coerceIn(0, 10000)
        val commands = (0 until repeat).map {
            adb(device, "shell", "input", "swipe", x.toString(), y1.toString(), x.toString(), y2.toString(), duration.toString())
        }
        commands.forEach { command ->
            run(command)
            if (waitMs > 0) Thread.sleep(waitMs.toLong())
        }
        return actionResult(
            "pull_to_refresh",
            commands,
            mapOf(
                "screenSize" to size,
                "start" to mapOf("x" to x, "y" to y1),
                "end" to mapOf("x" to x, "y" to y2),
                "durationMs" to duration,
                "repeat" to repeat
            )
        )
    }

    private fun scrollCommand(device: String?, action: Map<*, *>): List<String> {
        val size = screenSize(device) ?: error("screen size unavailable")
        val width = size["width"] ?: error("screen width unavailable")
        val height = size["height"] ?: error("screen height unavailable")
        val duration = int(action, "durationMs", 450).coerceIn(1, 5000)
        val direction = action["direction"]?.toString()?.lowercase() ?: "down"
        val left = (width * 0.20).toInt()
        val right = (width * 0.80).toInt()
        val midX = width / 2
        val top = (height * 0.25).toInt()
        val bottom = (height * 0.78).toInt()
        val midY = height / 2
        val (x1, y1, x2, y2) = when (direction) {
            "down" -> listOf(midX, bottom, midX, top)
            "up" -> listOf(midX, top, midX, bottom)
            "right" -> listOf(right, midY, left, midY)
            "left" -> listOf(left, midY, right, midY)
            else -> error("unsupported scroll_to_text direction: $direction")
        }
        return adb(device, "shell", "input", "swipe", x1.toString(), y1.toString(), x2.toString(), y2.toString(), duration.toString())
    }

    private fun tapCommand(device: String?, x: Int, y: Int): List<String> =
        adb(device, "shell", "input", "tap", x.toString(), y.toString())

    private fun actionResult(type: String, commands: List<List<String>>, extra: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val rendered = commands.map { it.joinToString(" ") }
        return linkedMapOf<String, Any?>(
            "ok" to true,
            "type" to type,
            "adbCommand" to rendered.firstOrNull(),
            "adbCommands" to rendered
        ).also { it.putAll(extra) }
    }

    private fun contentDescriptionQuery(action: Map<*, *>): String =
        action["contentDescription"]?.toString()
            ?: action["contentDesc"]?.toString()
            ?: action["desc"]?.toString()
            ?: error("contentDescription is required")

    private fun adb(device: String?, vararg args: String): List<String> = buildList {
        add(adbPath)
        if (!device.isNullOrBlank()) {
            add("-s")
            add(device)
        }
        addAll(args)
    }

    private fun run(command: List<String>, check: Boolean = true, binary: Boolean = false): CommandResult {
        val process = ProcessBuilder(command).redirectErrorStream(false).start()
        val stdoutBytes = process.inputStream.readBytes()
        val stderr = process.errorStream.readBytes().toString(StandardCharsets.UTF_8)
        val code = process.waitFor()
        if (check && code != 0) error("command failed(${code}): ${command.joinToString(" ")}\n$stderr")
        return CommandResult(code, stdoutBytes, if (binary) "" else stdoutBytes.toString(StandardCharsets.UTF_8), stderr)
    }
}

private data class CommandResult(val code: Int, val bytes: ByteArray, val stdout: String, val stderr: String)

private class TimelineRecorder(
    private val sessionId: String,
    private val deviceSerial: String?,
    private val packageName: String,
    private val processName: String?,
    private val pid: Int,
    private val port: Int
) {
    private val startedAt = Instant.now().toString()
    private val sequence = AtomicLong(0)
    private val events = mutableListOf<Map<String, Any?>>()

    @Synchronized
    fun record(type: String, summary: String, data: Map<String, Any?> = emptyMap()) {
        events.add(
            mapOf(
                "seq" to sequence.incrementAndGet(),
                "timestamp" to Instant.now().toString(),
                "type" to type,
                "summary" to summary,
                "data" to data
            )
        )
    }

    @Synchronized
    fun snapshot(extra: Map<String, Any?> = emptyMap()): Map<String, Any?> = mapOf(
        "meta" to mapOf(
            "sessionId" to sessionId,
            "deviceSerial" to deviceSerial,
            "packageName" to packageName,
            "processName" to processName,
            "pid" to pid,
            "port" to port,
            "startedAt" to startedAt,
            "exportedAt" to Instant.now().toString()
        ),
        "events" to events.toList()
    ) + extra

    @Synchronized
    fun export(outputDir: String?, includeHtml: Boolean, extra: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val root = if (outputDir.isNullOrBlank()) {
            File(System.getProperty("java.io.tmpdir"), "android-debug-mcp/timeline")
        } else {
            File(outputDir)
        }
        val dir = File(root, safeFileName(sessionId)).also { it.mkdirs() }
        val data = snapshot(extra)
        val jsonFile = File(dir, "session.json")
        jsonFile.writeText(Json.stringify(data), StandardCharsets.UTF_8)
        val htmlFile = if (includeHtml) {
            File(dir, "session.html").also { it.writeText(renderHtml(data), StandardCharsets.UTF_8) }
        } else null
        return mapOf(
            "sessionId" to sessionId,
            "eventCount" to events.size,
            "jsonPath" to jsonFile.absolutePath,
            "htmlPath" to htmlFile?.absolutePath
        )
    }

    private fun renderHtml(data: Map<String, Any?>): String {
        val meta = data["meta"] as Map<*, *>
        val breakpointEvidence = data["breakpointEvidence"] as? Map<*, *>
        val breakpointEvidenceSection = renderBreakpointEvidenceSection(breakpointEvidence)
        val eventRows = events.joinToString("\n") { event ->
            val seq = event["seq"]
            val time = event["timestamp"]
            val type = event["type"]
            val summary = event["summary"]
            val payload = Json.stringify(event["data"])
            """
            <tr>
              <td>${escapeHtml(seq.toString())}</td>
              <td>${escapeHtml(time.toString())}</td>
              <td><code>${escapeHtml(type.toString())}</code></td>
              <td>${escapeHtml(summary.toString())}</td>
              <td><details><summary>data</summary><pre>${escapeHtml(payload)}</pre></details></td>
            </tr>
            """.trimIndent()
        }
        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>Android Debug MCP Timeline</title>
              <style>
                :root { color-scheme: light; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif; }
                body { margin: 0; color: #162027; background: #f5f7f8; }
                header { padding: 24px 28px; background: #fff; border-bottom: 1px solid #d9e1e6; }
                main { padding: 22px 28px 40px; }
                h1 { margin: 0 0 8px; font-size: 24px; }
                h2 { margin: 0 0 12px; font-size: 18px; }
                p { margin: 0; color: #60717b; line-height: 1.55; }
                section { margin: 0 0 22px; }
                .meta { display: grid; grid-template-columns: repeat(6, minmax(120px, 1fr)); gap: 10px; margin-top: 16px; }
                .box { padding: 10px; border: 1px solid #d9e1e6; border-radius: 8px; background: #fff; }
                .box b { display: block; color: #60717b; font-size: 12px; margin-bottom: 4px; }
                .box span { overflow-wrap: anywhere; font-size: 13px; }
                table { width: 100%; border-collapse: collapse; background: #fff; border: 1px solid #d9e1e6; }
                th, td { padding: 10px; border-bottom: 1px solid #d9e1e6; text-align: left; vertical-align: top; font-size: 13px; line-height: 1.45; }
                th { background: #eef3f5; color: #42545d; }
                code, pre { font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace; }
                pre { max-height: 420px; overflow: auto; white-space: pre-wrap; background: #0f1720; color: #e1ebf0; padding: 12px; border-radius: 6px; }
                details summary { cursor: pointer; color: #0b6b66; }
                @media (max-width: 980px) { .meta { grid-template-columns: repeat(2, minmax(120px, 1fr)); } }
              </style>
            </head>
            <body>
              <header>
                <h1>Android Debug MCP Timeline</h1>
                <p>Generic runtime debug session export. It contains MCP tool events, breakpoint hits, stack summaries, variable reads, screen snapshots, Android actions, resume and detach events.</p>
                <div class="meta">
                  <div class="box"><b>Session</b><span>${escapeHtml(meta["sessionId"].toString())}</span></div>
                  <div class="box"><b>Device</b><span>${escapeHtml(meta["deviceSerial"].toString())}</span></div>
                  <div class="box"><b>Package</b><span>${escapeHtml(meta["packageName"].toString())}</span></div>
                  <div class="box"><b>Process</b><span>${escapeHtml(meta["processName"].toString())}</span></div>
                  <div class="box"><b>PID</b><span>${escapeHtml(meta["pid"].toString())}</span></div>
                  <div class="box"><b>Events</b><span>${events.size}</span></div>
                </div>
              </header>
              <main>
                $breakpointEvidenceSection
                <table>
                  <thead>
                    <tr><th>#</th><th>Timestamp</th><th>Type</th><th>Summary</th><th>Payload</th></tr>
                  </thead>
                  <tbody>
                    $eventRows
                  </tbody>
                </table>
              </main>
            </body>
            </html>
        """.trimIndent()
    }

    private fun renderBreakpointEvidenceSection(evidence: Map<*, *>?): String {
        if (evidence == null) return ""
        val hitCount = evidence["hitCount"] ?: 0
        val groupCount = evidence["groupCount"] ?: 0
        val groups = evidence["breakpointResults"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val order = evidence["breakpointOrder"] ?: emptyList<Map<String, Any?>>()
        if (groups.isEmpty()) {
            return """
                <section>
                  <h2>Breakpoint Evidence</h2>
                  <p>No breakpoint hits recorded for this session.</p>
                </section>
            """.trimIndent()
        }
        val rows = groups.entries.joinToString("\n") { (key, value) ->
            val group = value as? Map<*, *> ?: emptyMap<String, Any?>()
            val hits = (group["hits"] as? Iterable<*>)?.mapNotNull { it as? Map<*, *> } ?: emptyList()
            val latest = hits.lastOrNull()
            val canonicalKeys = (group["canonicalKeys"] as? Iterable<*>)?.joinToString("\n") { it.toString() }.orEmpty()
            val latestVariables = latest?.get("variables") ?: emptyMap<String, Any?>()
            val latestStack = latest?.get("stack") ?: emptyList<Map<String, Any?>>()
            """
            <tr>
              <td><code>${escapeHtml(key.toString())}</code></td>
              <td>${escapeHtml(group["hitCount"].toString())}</td>
              <td>${escapeHtml(group["firstSeq"].toString())} - ${escapeHtml(group["lastSeq"].toString())}</td>
              <td><pre>${escapeHtml(canonicalKeys)}</pre></td>
              <td>
                <details open><summary>latest variables</summary><pre>${escapeHtml(Json.stringify(latestVariables))}</pre></details>
                <details><summary>latest stack</summary><pre>${escapeHtml(Json.stringify(latestStack))}</pre></details>
              </td>
            </tr>
            """.trimIndent()
        }
        return """
            <section>
              <h2>Breakpoint Evidence</h2>
              <p>${escapeHtml(hitCount.toString())} hit(s) across ${escapeHtml(groupCount.toString())} source line group(s). Use the global order to reason about runtime sequence.</p>
              <table>
                <thead>
                  <tr><th>Key</th><th>Hits</th><th>Seq</th><th>Canonical Keys</th><th>Latest Evidence</th></tr>
                </thead>
                <tbody>
                  $rows
                </tbody>
              </table>
              <details><summary>global breakpoint order</summary><pre>${escapeHtml(Json.stringify(order))}</pre></details>
            </section>
        """.trimIndent()
    }

    private fun safeFileName(value: String): String = value.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun escapeHtml(value: String): String = buildString {
        value.forEach {
            append(
                when (it) {
                    '&' -> "&amp;"
                    '<' -> "&lt;"
                    '>' -> "&gt;"
                    '"' -> "&quot;"
                    '\'' -> "&#39;"
                    else -> it
                }
            )
        }
    }
}

private object UiNodeParser {
    fun parse(xml: String): List<Map<String, Any?>> {
        if (xml.isBlank()) return emptyList()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        val nodes = doc.getElementsByTagName("node")
        return (0 until nodes.length).mapNotNull { idx ->
            val e = nodes.item(idx) as? Element ?: return@mapNotNull null
            val bounds = parseBounds(e.getAttribute("bounds"))
            mapOf(
                "id" to "node-$idx",
                "text" to e.getAttribute("text"),
                "resourceId" to e.getAttribute("resource-id"),
                "contentDescription" to e.getAttribute("content-desc"),
                "className" to e.getAttribute("class"),
                "bounds" to bounds,
                "center" to bounds?.let { mapOf("x" to ((it["left"]!! + it["right"]!!) / 2), "y" to ((it["top"]!! + it["bottom"]!!) / 2)) },
                "clickable" to e.getAttribute("clickable").toBoolean(),
                "enabled" to e.getAttribute("enabled").toBoolean(),
                "focused" to e.getAttribute("focused").toBoolean()
            )
        }
    }

    fun parseBounds(value: String): Map<String, Int>? {
        val m = Regex("\\[(\\d+),(\\d+)]\\[(\\d+),(\\d+)]").find(value) ?: return null
        return mapOf("left" to m.groupValues[1].toInt(), "top" to m.groupValues[2].toInt(), "right" to m.groupValues[3].toInt(), "bottom" to m.groupValues[4].toInt())
    }
}

private data class UiPoint(val x: Int, val y: Int) {
    fun toMap(): Map<String, Int> = mapOf("x" to x, "y" to y)
}

private data class UiBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun center(): UiPoint = UiPoint((left + right) / 2, (top + bottom) / 2)
    fun area(): Int = max(0, right - left) * max(0, bottom - top)
    fun toMap(): Map<String, Int> = mapOf("left" to left, "top" to top, "right" to right, "bottom" to bottom)

    companion object {
        fun fromAction(action: Map<*, *>): UiBounds {
            val rawBounds = action["bounds"] ?: action["boundsText"]
            return when (rawBounds) {
                is Map<*, *> -> fromMap(rawBounds)
                is String -> fromString(rawBounds)
                null -> fromMap(action)
                else -> error("bounds must be object or string")
            }
        }

        fun fromNode(node: Map<String, Any?>): UiBounds? {
            val bounds = node["bounds"] as? Map<*, *> ?: return null
            return fromMap(bounds)
        }

        private fun fromMap(map: Map<*, *>): UiBounds {
            return UiBounds(
                left = intValue(map, "left"),
                top = intValue(map, "top"),
                right = intValue(map, "right"),
                bottom = intValue(map, "bottom")
            )
        }

        private fun fromString(value: String): UiBounds {
            val parsed = UiNodeParser.parseBounds(value) ?: error("invalid bounds: $value")
            return fromMap(parsed)
        }

        private fun intValue(map: Map<*, *>, key: String): Int =
            (map[key] as? Number)?.toInt()
                ?: map[key]?.toString()?.toIntOrNull()
                ?: error("bounds.$key is required")
    }
}

private object UiNodeMatcher {
    fun find(nodes: List<Map<String, Any?>>, field: String, query: String, action: Map<*, *>): Map<String, Any?>? {
        val matchMode = when {
            bool(action, "contains", false) -> "contains"
            else -> action["match"]?.toString()?.lowercase() ?: "exact"
        }
        val ignoreCase = bool(action, "ignoreCase", false)
        val clickableOnly = bool(action, "clickableOnly", false)
        val enabledOnly = bool(action, "enabledOnly", true)
        val index = int(action, "index", 0).coerceAtLeast(0)
        val matches = nodes.asSequence()
            .filter { node -> center(node) != null }
            .filter { node -> !enabledOnly || node["enabled"] == true }
            .filter { node -> !clickableOnly || node["clickable"] == true }
            .filter { node -> textMatches(node[field]?.toString().orEmpty(), query, matchMode, ignoreCase) }
            .sortedWith(
                compareByDescending<Map<String, Any?>> { it["clickable"] == true }
                    .thenBy { UiBounds.fromNode(it)?.area() ?: Int.MAX_VALUE }
                    .thenBy { nodeIndex(it) }
            )
            .toList()
        return matches.getOrNull(index)
    }

    fun center(node: Map<String, Any?>): UiPoint? {
        val center = node["center"] as? Map<*, *>
        if (center != null) {
            val x = (center["x"] as? Number)?.toInt() ?: center["x"]?.toString()?.toIntOrNull()
            val y = (center["y"] as? Number)?.toInt() ?: center["y"]?.toString()?.toIntOrNull()
            if (x != null && y != null) return UiPoint(x, y)
        }
        return UiBounds.fromNode(node)?.center()
    }

    private fun textMatches(value: String, query: String, mode: String, ignoreCase: Boolean): Boolean = when (mode) {
        "exact" -> value.equals(query, ignoreCase)
        "contains" -> value.contains(query, ignoreCase)
        "regex" -> runCatching {
            Regex(query, if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()).containsMatchIn(value)
        }.getOrDefault(false)
        else -> error("unsupported match mode: $mode")
    }

    private fun nodeIndex(node: Map<String, Any?>): Int =
        node["id"]?.toString()?.removePrefix("node-")?.toIntOrNull() ?: Int.MAX_VALUE
}

private object JdiConnector {
    fun attach(port: Int): VirtualMachine {
        val connector = Bootstrap.virtualMachineManager().attachingConnectors()
            .first { it.name() == "com.sun.jdi.SocketAttach" }
        val args = connector.defaultArguments()
        args["hostname"]!!.setValue("127.0.0.1")
        args["port"]!!.setValue(port.toString())
        return connector.attach(args)
    }
}

private class DebugSession(
    val id: String,
    val deviceSerial: String?,
    val packageName: String,
    val processName: String?,
    val pid: Int,
    val port: Int,
    val vm: VirtualMachine,
    private val adb: AdbClient
) {
    private val breakpoints = ConcurrentHashMap<String, BreakpointState>()
    private val breakpointGroups = ConcurrentHashMap<String, BreakpointGroupState>()
    private val snapshots = ConcurrentHashMap<String, Map<String, Any?>>()
    private val snapshotSeq = AtomicLong(0)
    private val breakpointEvidence = BreakpointEvidenceRecorder(id)
    private val plans = ConcurrentHashMap<String, PlanRunState>()
    @Volatile private var activeEventSet: EventSet? = null
    @Volatile private var activeThread: ThreadReference? = null
    @Volatile private var activeEvidenceSeq: Long? = null
    @Volatile private var activePlanId: String? = null

    fun requireNoRunningPlan(toolName: String) {
        val plan = activePlanId?.let { plans[it] }
        if (plan?.isRunning() == true) {
            error("vm_in_plan: $toolName is blocked while debug plan ${plan.id} is running")
        }
    }

    fun setBreakpoint(className: String, line: Int, condition: String?): Map<String, Any?> {
        val id = "bp-" + UUID.randomUUID().toString()
        val state = BreakpointState(id, className, line, condition, "pending")
        breakpoints[id] = state
        installOrDefer(state)
        return state.toMap()
    }

    fun setBreakpointGroup(
        name: String?,
        candidates: List<Map<*, *>>,
        requiredPaths: List<String>,
        autoResumeUntilReadable: Boolean,
        frameSearchLimit: Int
    ): Map<String, Any?> {
        if (candidates.isEmpty()) error("candidates must not be empty")
        val groupId = "bpg-" + UUID.randomUUID().toString()
        val group = BreakpointGroupState(groupId, name, requiredPaths, autoResumeUntilReadable, frameSearchLimit)
        breakpointGroups[groupId] = group
        candidates.forEachIndexed { index, candidate ->
            val bpId = "bp-" + UUID.randomUUID().toString()
            val state = BreakpointState(
                id = bpId,
                className = str(candidate, "className"),
                line = int(candidate, "line"),
                condition = candidate["condition"] as? String,
                status = "pending",
                groupId = groupId,
                candidateIndex = index
            )
            breakpoints[bpId] = state
            group.breakpointIds.add(bpId)
            installOrDefer(state)
        }
        return group.toMap(breakpoints)
    }

    fun clearBreakpoint(id: String): Map<String, Any?> {
        val state = breakpoints.remove(id) ?: error("breakpoint not found: $id")
        state.requests.forEach { runCatching { vm.eventRequestManager().deleteEventRequest(it) } }
        state.prepareRequest?.let { runCatching { vm.eventRequestManager().deleteEventRequest(it) } }
        state.status = "cleared"
        return state.toMap()
    }

    fun listBreakpoints(): List<Map<String, Any?>> = breakpoints.values.map { it.toMap() }
    fun listBreakpointGroups(): List<Map<String, Any?>> = breakpointGroups.values.map { it.toMap(breakpoints) }

    fun clearBreakpointGroup(groupId: String): Map<String, Any?> {
        val group = breakpointGroups.remove(groupId) ?: error("breakpoint group not found: $groupId")
        val cleared = group.breakpointIds.mapNotNull { bpId ->
            runCatching { clearBreakpoint(bpId) }.getOrNull()
        }
        return mapOf("groupId" to groupId, "cleared" to true, "breakpoints" to cleared)
    }

    fun waitEvent(timeoutMs: Long, includeLocals: Boolean, includeScreen: Boolean, screenProvider: (DebugSession) -> Any?): Map<String, Any?> {
        val deadline = System.currentTimeMillis() + timeoutMs
        waitLoop@ while (System.currentTimeMillis() < deadline) {
            val eventSet = vm.eventQueue().remove(max(1, deadline - System.currentTimeMillis())) ?: continue
            for (event in eventSet) {
                when (event) {
                    is ClassPrepareEvent -> {
                        handleClassPrepare(event)
                        eventSet.resume()
                    }
                    is BreakpointEvent -> {
                        val bpId = event.request().getProperty("breakpointId") as? String
                        val bp = bpId?.let { breakpoints[it] }
                        if (bp != null && !ConditionEvaluator.matches(bp.condition, event.thread().frame(0))) {
                            eventSet.resume()
                            return mapOf("event" to "breakpoint_skipped", "breakpointId" to bp.id, "condition" to bp.condition)
                        }
                        val group = bp?.groupId?.let { breakpointGroups[it] }
                        val readiness = group?.let { breakpointGroupReadiness(event.thread(), it) }
                        if (group != null && group.autoResumeUntilReadable && readiness?.get("readable") != true) {
                            group.skippedHits += 1
                            eventSet.resume()
                            continue@waitLoop
                        }
                        activeEventSet = eventSet
                        activeThread = event.thread()
                        val hit = breakpointHit(event, bp, group, readiness, includeLocals, includeScreen, screenProvider)
                        recordBreakpointHit(hit, planId = null)
                        return hit
                    }
                }
            }
            eventSet.resume()
        }
        return mapOf("event" to "timeout", "timeoutMs" to timeoutMs)
    }

    fun readVariables(frameId: Int, paths: List<String>, options: RenderOptions, resolveOptions: VariableResolveOptions): Map<String, Any?> {
        val thread = activeThread ?: error("no suspended breakpoint event; call debug_wait_event before debug_read_variables")
        val frames = thread.frames()
        val frame = frames.getOrNull(frameId) ?: error("frameId out of range: $frameId")
        val result = mapOf(
            "sessionId" to id,
            "frameId" to frameId,
            "autoResolveFrame" to resolveOptions.autoResolveFrame,
            "thread" to thread.name(),
            "className" to frame.location().declaringType().name(),
            "method" to frame.location().method().name(),
            "line" to frame.location().lineNumber(),
            "values" to VariablePathReader.readMany(frames, frameId, paths, options, resolveOptions)
        ).let { VariableReadArtifactWriter.maybeSpill(id, frameId, it, options) }
        activeEvidenceSeq?.let { seq ->
            breakpointEvidence.attachVariables(seq, paths, result)
        }
        return result
    }

    fun resume(): Map<String, Any?> {
        return resumeSuspended()
    }

    fun frameSnapshot(depth: Int, includeLocals: Boolean, reason: String): Map<String, Any?> {
        val thread = activeThread ?: error("no suspended breakpoint event; call debug_wait_event or pause/yield a plan before debug_frame_snapshot")
        return captureFrameSnapshot(thread, depth, includeLocals, reason)
    }

    fun getSnapshot(snapshotId: String): Map<String, Any?> =
        snapshots[snapshotId] ?: error("snapshot not found: $snapshotId")

    fun breakpointResults(key: String? = null, maxHits: Int = 200): Map<String, Any?> =
        breakpointEvidence.snapshot(key, maxHits)

    fun clearBreakpointResults(): Map<String, Any?> {
        breakpointEvidence.clear()
        activeEvidenceSeq = null
        return mapOf("sessionId" to id, "cleared" to true)
    }

    fun runPlan(plan: Map<*, *>, adb: AdbClient, timeline: TimelineRecorder?): Map<String, Any?> {
        requireNoRunningPlan("debug_run_plan")
        val planId = "plan-" + UUID.randomUUID().toString()
        val name = plan["name"]?.toString()?.takeIf { it.isNotBlank() } ?: "one-off-debug-plan"
        val state = PlanRunState(planId, name)
        plans[planId] = state
        activePlanId = planId
        Thread(
            {
                runPlanWorker(state, plan, adb, timeline)
            },
            "android-debug-mcp-plan-${planId.takeLast(8)}"
        ).apply {
            isDaemon = true
            start()
        }
        return mapOf("sessionId" to id, "planId" to planId, "planName" to name, "status" to state.status)
    }

    fun planEvents(planId: String, afterSeq: Long, timeoutMs: Long): Map<String, Any?> {
        val plan = plans[planId] ?: error("plan not found: $planId")
        return plan.waitForEvents(afterSeq, timeoutMs)
    }

    fun planReport(planId: String): Map<String, Any?> =
        (plans[planId] ?: error("plan not found: $planId")).report()

    fun pausePlan(planId: String): Map<String, Any?> {
        val plan = plans[planId] ?: error("plan not found: $planId")
        if (plan.isRunning()) {
            plan.pauseRequested = true
            plan.addProgress("pause_requested", "Plan will pause at the next handled debug event", mapOf("planId" to planId))
        }
        return plan.report()
    }

    fun abortPlan(planId: String, reason: String): Map<String, Any?> {
        val plan = plans[planId] ?: error("plan not found: $planId")
        if (plan.isRunning()) {
            plan.abortRequested = true
            plan.addProgress("abort_requested", "Plan abort requested", mapOf("reason" to reason))
        } else if (plan.status == "paused") {
            val resumed = runCatching { resumeSuspended() }.getOrElse { mapOf("error" to (it.message ?: it.javaClass.name)) }
            plan.addProgress("resumed", "Resumed paused plan event during abort", resumed)
            plan.complete("aborted", reason, mapOf("resumed" to resumed))
        }
        return plan.report()
    }

    fun abortRunningPlan(reason: String) {
        activePlanId?.let { abortPlan(it, reason) }
    }

    private fun resumeSuspended(): Map<String, Any?> {
        val eventSet = activeEventSet
        if (eventSet != null) {
            eventSet.resume()
            activeEvidenceSeq?.let { seq ->
                breakpointEvidence.attachOutcome(seq, "resumed", mapOf("mode" to "eventSet"))
            }
            activeEventSet = null
            activeThread = null
            activeEvidenceSeq = null
            return mapOf("resumed" to true, "mode" to "eventSet")
        }
        activeEvidenceSeq?.let { seq ->
            breakpointEvidence.attachOutcome(seq, "resumed", mapOf("mode" to "vm"))
        }
        activeThread = null
        activeEvidenceSeq = null
        vm.resume()
        return mapOf("resumed" to true, "mode" to "vm")
    }

    private fun captureFrameSnapshot(thread: ThreadReference, depth: Int, includeLocals: Boolean, reason: String): Map<String, Any?> {
        val snapshotId = "snap-" + snapshotSeq.incrementAndGet()
        val frames = thread.frames().take(depth)
        val snapshot = mapOf(
            "snapshotId" to snapshotId,
            "sessionId" to id,
            "timestamp" to Instant.now().toString(),
            "reason" to reason,
            "thread" to mapOf("name" to thread.name(), "uniqueId" to thread.uniqueID()),
            "depth" to frames.size,
            "frames" to frames.mapIndexed { index, frame -> frameToMap(index, frame, includeLocals && index == 0) }
        )
        snapshots[snapshotId] = snapshot
        activeEvidenceSeq?.let { seq ->
            breakpointEvidence.attachSnapshot(seq, snapshot)
        }
        return snapshot
    }

    private fun runPlanWorker(
        state: PlanRunState,
        plan: Map<*, *>,
        adb: AdbClient,
        timeline: TimelineRecorder?
    ) {
        val ownedBreakpointIds = mutableListOf<String>()
        var handledEvents = 0
        val timeoutMs = planTimeoutMs(plan)
        val maxEvents = planMaxEvents(plan)
        val deadline = System.currentTimeMillis() + timeoutMs
        try {
            state.addProgress("plan_started", "Debug plan started", mapOf("timeoutMs" to timeoutMs, "maxEvents" to maxEvents))
            for (setup in planMapList(plan, "setup")) {
                val setupResult = installPlanSetup(setup)
                (setupResult["breakpointId"] as? String)?.let { ownedBreakpointIds += it }
                state.addProgress("setup_complete", "Installed plan setup ${setupResult["kind"]}", setupResult)
            }
            executePlanTriggers(plan, adb, state)

            while (state.isRunning() && System.currentTimeMillis() < deadline && handledEvents < maxEvents) {
                if (state.abortRequested) {
                    state.complete("aborted", "abort requested", mapOf("eventsHandled" to handledEvents))
                    break
                }
                val waitMs = min(250L, max(1L, deadline - System.currentTimeMillis()))
                val eventSet = vm.eventQueue().remove(waitMs) ?: continue
                var eventSetResumed = false
                var keepSuspended = false

                for (event in eventSet) {
                    when (event) {
                        is ClassPrepareEvent -> handleClassPrepare(event)
                        is BreakpointEvent -> {
                            val bpId = event.request().getProperty("breakpointId") as? String
                            val bp = bpId?.let { breakpoints[it] }
                            if (bp != null && !ConditionEvaluator.matches(bp.condition, event.thread().frame(0))) {
                                state.addProgress("breakpoint_skipped", "Breakpoint skipped by condition", mapOf("breakpointId" to bp.id, "condition" to bp.condition))
                                continue
                            }

                            activeEventSet = eventSet
                            activeThread = event.thread()
                            handledEvents += 1
                            val hit = breakpointHit(event, bp, null, null, includeLocals = false, includeScreen = false) { null }
                            recordBreakpointHit(hit, planId = state.id)
                            state.addProgress("breakpoint_hit", "Breakpoint hit ${hit["className"]}:${hit["line"]}", hit)

                            if (state.pauseRequested) {
                                state.complete("paused", "pause requested", mapOf("event" to hit))
                                keepSuspended = true
                                break
                            }

                            val handler = matchingPlanHandler(plan, hit)
                            if (handler == null) {
                                val resumed = resumeSuspended()
                                eventSetResumed = true
                                state.addProgress("resumed", "Auto-resumed breakpoint without matching plan handler", resumed)
                            } else {
                                when (executePlanActions(handler, state, hit)) {
                                    PlanActionOutcome.RESUMED -> eventSetResumed = true
                                    PlanActionOutcome.PAUSED -> {
                                        keepSuspended = true
                                        break
                                    }
                                    PlanActionOutcome.ABORTED -> {
                                        eventSetResumed = true
                                        break
                                    }
                                    PlanActionOutcome.NONE -> {
                                        state.complete("paused", "matching handler finished without resume action", mapOf("event" to hit))
                                        keepSuspended = true
                                        break
                                    }
                                }
                            }
                        }
                    }
                }

                if (keepSuspended || !state.isRunning()) break
                if (!eventSetResumed) {
                    runCatching { eventSet.resume() }
                }
            }

            if (state.isRunning()) {
                val status = if (handledEvents >= maxEvents) "completed" else "timeout"
                val reason = if (status == "completed") "maxEvents reached" else "timeoutMs reached"
                state.complete(status, reason, mapOf("eventsHandled" to handledEvents, "timeoutMs" to timeoutMs, "maxEvents" to maxEvents))
            }
        } catch (t: Throwable) {
            state.complete("error", t.message ?: t.javaClass.name, mapOf("errorType" to t.javaClass.name))
            runCatching { resumeSuspended() }
        } finally {
            ownedBreakpointIds.forEach { bpId -> runCatching { clearBreakpoint(bpId) } }
            if (activePlanId == state.id) activePlanId = null
            timeline?.record("debug_plan_${state.status}", "Debug plan ${state.name} ${state.status}", state.report())
        }
    }

    private fun installPlanSetup(setup: Map<*, *>): Map<String, Any?> {
        val kind = setup["kind"]?.toString() ?: "line_breakpoint"
        return when (kind) {
            "line_breakpoint", "line_bp", "breakpoint" -> {
                val className = str(setup, "className")
                val line = int(setup, "line")
                val result = setBreakpoint(className, line, setup["condition"] as? String)
                mapOf("kind" to kind, "className" to className, "line" to line) + result
            }
            else -> error("unsupported plan setup kind: $kind")
        }
    }

    private fun executePlanTriggers(plan: Map<*, *>, adb: AdbClient, state: PlanRunState) {
        val triggers = planMapList(plan, "trigger") + planMapList(plan, "triggers")
        for (trigger in triggers) {
            if (state.abortRequested) return
            val kind = trigger["kind"]?.toString() ?: if (trigger["type"] != null) "android_action" else "unknown"
            when (kind) {
                "android_action", "action_execute" -> {
                    val action = trigger["action"] as? Map<*, *> ?: trigger
                    val result = adb.executeAction(deviceSerial, action)
                    state.addProgress("trigger_executed", "Executed Android trigger ${action["type"]}", mapOf("action" to action, "result" to result))
                }
                else -> error("unsupported plan trigger kind: $kind")
            }
        }
    }

    private fun matchingPlanHandler(plan: Map<*, *>, event: Map<String, Any?>): List<Map<*, *>>? {
        val handlers = planMapList(plan, "onEvent") + planMapList(plan, "on_event")
        val handler = handlers.firstOrNull { handlerMatches(it["match"] as? Map<*, *>, event) } ?: return null
        return planMapList(handler, "actions")
    }

    private fun handlerMatches(match: Map<*, *>?, event: Map<String, Any?>): Boolean {
        if (match == null || match.isEmpty()) return true
        return match.all { (key, expected) ->
            val actual = event[key?.toString()]
            actual?.toString() == expected?.toString()
        }
    }

    private fun executePlanActions(actions: List<Map<*, *>>, state: PlanRunState, event: Map<String, Any?>): PlanActionOutcome {
        var outcome = PlanActionOutcome.NONE
        for (action in actions) {
            val kind = action["kind"]?.toString() ?: error("plan action kind is required")
            try {
                when (kind) {
                    "snapshot" -> {
                        val snapshot = frameSnapshot(
                            depth = int(action, "depth", 8).coerceIn(1, 100),
                            includeLocals = bool(action, "includeLocals", false),
                            reason = "plan:${state.id}"
                        )
                        state.addProgress("snapshot_captured", "Captured frame snapshot ${snapshot["snapshotId"]}", snapshot)
                    }
                    "read_variables", "read_vars" -> {
                        val frameId = int(action, "frameId", 0)
                        val paths = stringList(action, "paths")
                        val variables = readVariables(frameId, paths, renderOptions(action), variableResolveOptions(action))
                        state.addProgress("variables_read", "Read ${paths.size} variable path(s)", mapOf("paths" to paths, "result" to variables))
                    }
                    "log" -> {
                        state.addProgress("log", action["message"]?.toString() ?: action["log"]?.toString() ?: "plan log", mapOf("event" to event))
                    }
                    "resume" -> {
                        val resumed = resumeSuspended()
                        state.addProgress("resumed", "Resumed suspended debug event", resumed)
                        outcome = PlanActionOutcome.RESUMED
                        break
                    }
                    "yield", "pause" -> {
                        state.complete("paused", action["reason"]?.toString() ?: "plan yielded", mapOf("event" to event))
                        outcome = PlanActionOutcome.PAUSED
                        break
                    }
                    "abort" -> {
                        val resumed = runCatching { resumeSuspended() }.getOrElse { mapOf("error" to (it.message ?: it.javaClass.name)) }
                        state.complete("aborted", action["reason"]?.toString() ?: "plan action aborted", mapOf("event" to event, "resumed" to resumed))
                        outcome = PlanActionOutcome.ABORTED
                        break
                    }
                    else -> error("unsupported plan action kind: $kind")
                }
            } catch (t: Throwable) {
                state.addProgress("action_error", "Plan action $kind failed", mapOf("kind" to kind, "error" to (t.message ?: t.javaClass.name)))
            }
        }
        return outcome
    }

    private fun planMapList(source: Map<*, *>, key: String): List<Map<*, *>> {
        val value = source[key] ?: return emptyList()
        return when (value) {
            is Map<*, *> -> listOf(value)
            is Iterable<*> -> value.map { it as? Map<*, *> ?: error("$key contains non-object item") }
            else -> error("$key must be an object or array of objects")
        }
    }

    private fun planLimits(plan: Map<*, *>): Map<*, *> = plan["limits"] as? Map<*, *> ?: emptyMap<String, Any?>()

    private fun planTimeoutMs(plan: Map<*, *>): Long {
        val limits = planLimits(plan)
        return long(limits, "timeoutMs", long(plan, "timeoutMs", 60000L)).coerceIn(1L, 10L * 60L * 1000L)
    }

    private fun planMaxEvents(plan: Map<*, *>): Int {
        val limits = planLimits(plan)
        return int(limits, "maxEvents", int(plan, "maxEvents", 50)).coerceIn(1, 10000)
    }

    private fun installOrDefer(state: BreakpointState) {
        val refs = vm.classesByName(state.className)
        if (refs.isNotEmpty()) {
            install(state)
            return
        }
        val req = vm.eventRequestManager().createClassPrepareRequest()
        req.addClassFilter(state.className)
        req.setSuspendPolicy(EventRequest.SUSPEND_NONE)
        req.putProperty("breakpointId", state.id)
        req.enable()
        state.prepareRequest = req
        state.status = "pending_class_prepare"
    }

    private fun handleClassPrepare(event: ClassPrepareEvent) {
        val bpId = event.request().getProperty("breakpointId") as? String ?: return
        breakpoints[bpId]?.let { install(it) }
    }

    private fun install(state: BreakpointState) {
        val refs = vm.classesByName(state.className)
        val locations = refs.flatMap { runCatching { it.locationsOfLine(state.line) }.getOrDefault(emptyList()) }
        if (locations.isEmpty()) {
            state.status = "no_location"
            return
        }
        locations.forEach { loc ->
            val req = vm.eventRequestManager().createBreakpointRequest(loc)
            req.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD)
            req.putProperty("breakpointId", state.id)
            req.enable()
            state.requests.add(req)
        }
        state.status = "enabled"
    }

    private fun breakpointHit(
        event: BreakpointEvent,
        bp: BreakpointState?,
        group: BreakpointGroupState?,
        readiness: Map<String, Any?>?,
        includeLocals: Boolean,
        includeScreen: Boolean,
        screenProvider: (DebugSession) -> Any?
    ): Map<String, Any?> {
        val thread = event.thread()
        val frames = thread.frames().take(20)
        val loc = event.location()
        val className = loc.declaringType().name()
        val method = loc.method().name()
        val line = loc.lineNumber()
        val sourceFile = sourceName(loc)
        val displayKey = evidenceDisplayKey(sourceFile, className, line)
        val canonicalKey = evidenceCanonicalKey(sourceFile, className, method, line)
        return mapOf(
            "event" to "breakpoint_hit",
            "sessionId" to id,
            "breakpointId" to bp?.id,
            "breakpointGroup" to group?.toMap(breakpoints),
            "readability" to readiness,
            "thread" to thread.name(),
            "className" to className,
            "method" to method,
            "line" to line,
            "sourceFile" to sourceFile,
            "displayKey" to displayKey,
            "canonicalKey" to canonicalKey,
            "stack" to frames.mapIndexed { index, frame -> frameToMap(index, frame, includeLocals && index == 0) },
            "screen" to if (includeScreen) screenProvider(this) else null
        )
    }

    private fun recordBreakpointHit(hit: Map<String, Any?>, planId: String?) {
        activeEvidenceSeq = breakpointEvidence.recordHit(hit, planId)
    }

    private fun frameToMap(index: Int, frame: StackFrame, includeLocals: Boolean): Map<String, Any?> {
        val loc = frame.location()
        val className = loc.declaringType().name()
        val method = loc.method().name()
        val line = loc.lineNumber()
        val sourceFile = sourceName(loc)
        return mapOf(
            "frameId" to index.toString(),
            "className" to className,
            "method" to method,
            "line" to line,
            "sourceFile" to sourceFile,
            "displayKey" to evidenceDisplayKey(sourceFile, className, line),
            "canonicalKey" to evidenceCanonicalKey(sourceFile, className, method, line),
            "thisType" to frame.thisObject()?.referenceType()?.name(),
            "localNames" to localNames(frame),
            "locals" to if (includeLocals) locals(frame) else null
        )
    }

    private fun sourceName(location: com.sun.jdi.Location): String? =
        runCatching { location.sourceName() }.getOrNull()

    private fun evidenceDisplayKey(sourceFile: String?, className: String, line: Int): String {
        val file = sourceFile ?: className.substringAfterLast('.').substringBefore('$')
        return "$file:L$line"
    }

    private fun evidenceCanonicalKey(sourceFile: String?, className: String, method: String, line: Int): String {
        val file = sourceFile ?: className.substringAfterLast('.').substringBefore('$')
        return "$className#$method($file:L$line)"
    }

    private fun locals(frame: StackFrame): Map<String, Any?> {
        val vars = runCatching { frame.visibleVariables() }.getOrDefault(emptyList<LocalVariable>())
        val values = frame.getValues(vars)
        return vars.associate { it.name() to ObjectRenderer.render(values[it], RenderOptions(maxDepth = 1, maxFields = 10, maxArrayItems = 10, maxStringLength = 500)) }
    }

    private fun localNames(frame: StackFrame): List<String> =
        runCatching { frame.visibleVariables().map { it.name() }.take(100) }.getOrDefault(emptyList())

    private fun breakpointGroupReadiness(thread: ThreadReference, group: BreakpointGroupState): Map<String, Any?> {
        if (group.requiredPaths.isEmpty()) return mapOf("readable" to true, "requiredPaths" to emptyList<String>())
        val frames = thread.frames().take(group.frameSearchLimit)
        val options = VariableResolveOptions(autoResolveFrame = true, frameSearchLimit = group.frameSearchLimit)
        val results = group.requiredPaths.associateWith { path ->
            VariablePathReader.resolveReadable(frames, path, options)
        }
        return mapOf(
            "readable" to results.values.all { it["ok"] == true },
            "requiredPaths" to group.requiredPaths,
            "results" to results
        )
    }
}

private enum class PlanActionOutcome {
    NONE,
    RESUMED,
    PAUSED,
    ABORTED
}

private class BreakpointEvidenceRecorder(private val sessionId: String) {
    private val sequence = AtomicLong(0)
    private val hits = mutableListOf<MutableMap<String, Any?>>()
    private val hitsBySeq = mutableMapOf<Long, MutableMap<String, Any?>>()

    @Synchronized
    fun recordHit(hit: Map<String, Any?>, planId: String?): Long {
        val seq = sequence.incrementAndGet()
        val displayKey = hit["displayKey"]?.toString()
            ?: "${hit["sourceFile"] ?: hit["className"]}:L${hit["line"]}"
        val canonicalKey = hit["canonicalKey"]?.toString()
            ?: "${hit["className"]}#${hit["method"]}:L${hit["line"]}"
        val record = linkedMapOf<String, Any?>(
            "seq" to seq,
            "timestamp" to Instant.now().toString(),
            "sessionId" to sessionId,
            "displayKey" to displayKey,
            "canonicalKey" to canonicalKey,
            "planId" to planId,
            "breakpointId" to hit["breakpointId"],
            "thread" to hit["thread"],
            "className" to hit["className"],
            "method" to hit["method"],
            "line" to hit["line"],
            "sourceFile" to hit["sourceFile"],
            "readability" to hit["readability"],
            "stack" to hit["stack"],
            "screen" to hit["screen"],
            "variables" to linkedMapOf<String, Any?>(),
            "variableReads" to mutableListOf<Map<String, Any?>>(),
            "snapshotIds" to mutableListOf<String>(),
            "snapshots" to mutableListOf<Map<String, Any?>>(),
            "outcomes" to mutableListOf<Map<String, Any?>>()
        )
        hits += record
        hitsBySeq[seq] = record
        return seq
    }

    @Synchronized
    fun attachVariables(seq: Long, paths: List<String>, result: Map<String, Any?>) {
        val hit = hitsBySeq[seq] ?: return
        @Suppress("UNCHECKED_CAST")
        val variables = hit["variables"] as? MutableMap<String, Any?> ?: linkedMapOf<String, Any?>().also {
            hit["variables"] = it
        }
        val values = result["values"] as? Map<*, *> ?: emptyMap<String, Any?>()
        paths.forEach { path ->
            if (values.containsKey(path)) variables[path] = values[path]
        }
        @Suppress("UNCHECKED_CAST")
        val reads = hit["variableReads"] as? MutableList<Map<String, Any?>> ?: mutableListOf<Map<String, Any?>>().also {
            hit["variableReads"] = it
        }
        reads += mapOf(
            "timestamp" to Instant.now().toString(),
            "paths" to paths,
            "frameId" to result["frameId"],
            "autoResolveFrame" to result["autoResolveFrame"],
            "result" to result
        )
    }

    @Synchronized
    fun attachSnapshot(seq: Long, snapshot: Map<String, Any?>) {
        val hit = hitsBySeq[seq] ?: return
        val snapshotId = snapshot["snapshotId"]?.toString() ?: return
        @Suppress("UNCHECKED_CAST")
        val ids = hit["snapshotIds"] as? MutableList<String> ?: mutableListOf<String>().also {
            hit["snapshotIds"] = it
        }
        ids += snapshotId
        @Suppress("UNCHECKED_CAST")
        val snapshots = hit["snapshots"] as? MutableList<Map<String, Any?>> ?: mutableListOf<Map<String, Any?>>().also {
            hit["snapshots"] = it
        }
        snapshots += mapOf(
            "snapshotId" to snapshotId,
            "timestamp" to snapshot["timestamp"],
            "reason" to snapshot["reason"],
            "thread" to snapshot["thread"],
            "depth" to snapshot["depth"]
        )
    }

    @Synchronized
    fun attachOutcome(seq: Long, outcome: String, data: Map<String, Any?> = emptyMap()) {
        val hit = hitsBySeq[seq] ?: return
        hit["outcome"] = outcome
        @Suppress("UNCHECKED_CAST")
        val outcomes = hit["outcomes"] as? MutableList<Map<String, Any?>> ?: mutableListOf<Map<String, Any?>>().also {
            hit["outcomes"] = it
        }
        outcomes += mapOf(
            "timestamp" to Instant.now().toString(),
            "outcome" to outcome,
            "data" to data
        )
    }

    @Synchronized
    fun snapshot(key: String? = null, maxHits: Int = 200): Map<String, Any?> {
        val selected = hits.filter { hit ->
            key == null || hit["displayKey"] == key || hit["canonicalKey"] == key
        }
        val grouped = linkedMapOf<String, MutableList<Map<String, Any?>>>()
        selected.forEach { hit ->
            val displayKey = hit["displayKey"]?.toString() ?: "unknown"
            grouped.getOrPut(displayKey) { mutableListOf() }.add(deepCopyMap(hit))
        }
        val groups = grouped.mapValues { (displayKey, groupHits) ->
            val limited = groupHits.takeLast(maxHits)
            mapOf(
                "displayKey" to displayKey,
                "canonicalKeys" to groupHits.mapNotNull { it["canonicalKey"]?.toString() }.distinct(),
                "hitCount" to groupHits.size,
                "returnedHits" to limited.size,
                "firstSeq" to groupHits.firstOrNull()?.get("seq"),
                "lastSeq" to groupHits.lastOrNull()?.get("seq"),
                "hits" to limited
            )
        }
        return mapOf(
            "sessionId" to sessionId,
            "hitCount" to selected.size,
            "groupCount" to groups.size,
            "breakpointResults" to groups,
            "breakpointOrder" to selected.map {
                mapOf(
                    "seq" to it["seq"],
                    "timestamp" to it["timestamp"],
                    "displayKey" to it["displayKey"],
                    "canonicalKey" to it["canonicalKey"],
                    "planId" to it["planId"],
                    "outcome" to it["outcome"]
                )
            }
        )
    }

    @Synchronized
    fun clear() {
        hits.clear()
        hitsBySeq.clear()
    }

    private fun deepCopy(value: Any?): Any? = when (value) {
        is Map<*, *> -> value.entries.associate { it.key.toString() to deepCopy(it.value) }
        is Iterable<*> -> value.map { deepCopy(it) }
        else -> value
    }

    private fun deepCopyMap(value: Map<String, Any?>): Map<String, Any?> =
        value.entries.associate { (key, entryValue) -> key to deepCopy(entryValue) }
}

private class PlanRunState(
    val id: String,
    val name: String
) {
    private val lock = Object()
    private val startedAtMillis = System.currentTimeMillis()
    private val startedAt = Instant.now().toString()
    private val sequence = AtomicLong(0)
    private val events = mutableListOf<Map<String, Any?>>()

    @Volatile var status: String = "running"
    @Volatile var reason: String? = null
    @Volatile var abortRequested: Boolean = false
    @Volatile var pauseRequested: Boolean = false

    fun isRunning(): Boolean = status == "running"

    fun addProgress(type: String, summary: String, data: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val event = mapOf(
            "seq" to sequence.incrementAndGet(),
            "timestamp" to Instant.now().toString(),
            "type" to type,
            "summary" to summary,
            "data" to data
        )
        synchronized(lock) {
            events.add(event)
            lock.notifyAll()
        }
        return event
    }

    fun complete(status: String, reason: String, data: Map<String, Any?> = emptyMap()) {
        synchronized(lock) {
            if (this.status != "running" && this.status != "paused") return
            this.status = status
            this.reason = reason
        }
        addProgress("plan_$status", "Plan $status: $reason", data)
    }

    fun waitForEvents(afterSeq: Long, timeoutMs: Long): Map<String, Any?> {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (events.none { (it["seq"] as? Number)?.toLong()?.let { seq -> seq > afterSeq } == true } && isRunning() && timeoutMs > 0) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) break
                lock.wait(min(remaining, 1000L))
            }
            return mapOf(
                "planId" to id,
                "planName" to name,
                "status" to status,
                "reason" to reason,
                "events" to events.filter { ((it["seq"] as? Number)?.toLong() ?: 0L) > afterSeq },
                "nextSeq" to (events.lastOrNull()?.get("seq") ?: afterSeq)
            )
        }
    }

    fun report(): Map<String, Any?> = synchronized(lock) {
        mapOf(
            "planId" to id,
            "planName" to name,
            "status" to status,
            "reason" to reason,
            "startedAt" to startedAt,
            "durationMs" to (System.currentTimeMillis() - startedAtMillis),
            "eventCount" to events.size,
            "abortRequested" to abortRequested,
            "pauseRequested" to pauseRequested,
            "events" to events.toList()
        )
    }
}

private data class BreakpointState(
    val id: String,
    val className: String,
    val line: Int,
    val condition: String?,
    @Volatile var status: String,
    val groupId: String? = null,
    val candidateIndex: Int? = null,
    val requests: MutableList<BreakpointRequest> = mutableListOf(),
    @Volatile var prepareRequest: ClassPrepareRequest? = null
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "breakpointId" to id,
        "className" to className,
        "line" to line,
        "condition" to condition,
        "groupId" to groupId,
        "candidateIndex" to candidateIndex,
        "status" to status,
        "locations" to requests.size
    )
}

private data class BreakpointGroupState(
    val id: String,
    val name: String?,
    val requiredPaths: List<String>,
    val autoResumeUntilReadable: Boolean,
    val frameSearchLimit: Int,
    val breakpointIds: MutableList<String> = mutableListOf(),
    @Volatile var skippedHits: Int = 0
) {
    fun toMap(breakpoints: Map<String, BreakpointState>): Map<String, Any?> = mapOf(
        "groupId" to id,
        "name" to name,
        "requiredPaths" to requiredPaths,
        "autoResumeUntilReadable" to autoResumeUntilReadable,
        "frameSearchLimit" to frameSearchLimit,
        "skippedHits" to skippedHits,
        "breakpoints" to breakpointIds.mapNotNull { breakpoints[it]?.toMap() }
    )
}

private data class RenderOptions(
    val maxDepth: Int = 1,
    val maxFields: Int = 20,
    val maxArrayItems: Int = 20,
    val maxStringLength: Int = 1000,
    val includeFields: Set<String> = emptySet(),
    val excludeFields: Set<String> = emptySet(),
    val includeTypes: Set<String> = emptySet(),
    val excludeTypes: Set<String> = emptySet(),
    val artifactThresholdBytes: Int = 256 * 1024,
    val outputDir: String? = null,
    val forceArtifact: Boolean = false
)

private data class VariableResolveOptions(
    val autoResolveFrame: Boolean = false,
    val frameSearchLimit: Int = 20,
    val pathAliases: Map<String, List<String>> = emptyMap()
)

private object VariablePathReader {
    fun readMany(
        frames: List<StackFrame>,
        requestedFrameId: Int,
        paths: List<String>,
        renderOptions: RenderOptions,
        resolveOptions: VariableResolveOptions
    ): Map<String, Any?> {
        if (!resolveOptions.autoResolveFrame) {
            val frame = frames.getOrNull(requestedFrameId) ?: error("frameId out of range: $requestedFrameId")
            return paths.associateWith { path ->
                runCatching { read(frame, path, renderOptions) }
                    .getOrElse { mapOf("ok" to false, "error" to (it.message ?: it.javaClass.name)) }
            }
        }
        val searchFrames = orderedFrames(frames, requestedFrameId, resolveOptions.frameSearchLimit)
        return paths.associateWith { path ->
            readResolved(searchFrames, path, renderOptions, resolveOptions)
        }
    }

    fun resolveReadable(frames: List<StackFrame>, path: String, options: VariableResolveOptions): Map<String, Any?> {
        val searchFrames = orderedFrames(frames, 0, options.frameSearchLimit)
        for ((frameId, frame) in searchFrames) {
            for (candidate in aliasCandidates(path, options.pathAliases)) {
                val value = runCatching { resolve(frame, candidate) }.getOrNull()
                if (value != null || runCatching { resolve(frame, candidate); true }.getOrDefault(false)) {
                    return mapOf(
                        "ok" to true,
                        "frameId" to frameId,
                        "resolvedPath" to candidate,
                        "className" to frame.location().declaringType().name(),
                        "method" to frame.location().method().name(),
                        "line" to frame.location().lineNumber(),
                        "type" to value?.type()?.name()
                    )
                }
            }
        }
        return mapOf("ok" to false, "error" to "path not readable in searched frames", "candidatePaths" to aliasCandidates(path, options.pathAliases))
    }

    fun read(frame: StackFrame, path: String, options: RenderOptions): Map<String, Any?> {
        val value = resolve(frame, path.trim())
        return mapOf(
            "ok" to true,
            "type" to value?.type()?.name(),
            "value" to ObjectRenderer.render(value, options)
        )
    }

    private fun readResolved(
        frames: List<Pair<Int, StackFrame>>,
        path: String,
        renderOptions: RenderOptions,
        resolveOptions: VariableResolveOptions
    ): Map<String, Any?> {
        val errors = mutableListOf<String>()
        val candidates = aliasCandidates(path, resolveOptions.pathAliases)
        for ((frameId, frame) in frames) {
            for (candidate in candidates) {
                val result = runCatching {
                    val value = resolve(frame, candidate)
                    mapOf(
                        "ok" to true,
                        "type" to value?.type()?.name(),
                        "value" to ObjectRenderer.render(value, renderOptions),
                        "resolvedFrameId" to frameId,
                        "resolvedPath" to candidate,
                        "resolvedClassName" to frame.location().declaringType().name(),
                        "resolvedMethod" to frame.location().method().name(),
                        "resolvedLine" to frame.location().lineNumber()
                    )
                }
                if (result.isSuccess) return result.getOrThrow()
                errors.add("frame=$frameId path=$candidate error=${result.exceptionOrNull()?.message ?: result.exceptionOrNull()?.javaClass?.name}")
            }
        }
        return mapOf(
            "ok" to false,
            "error" to "path not found in searched frames",
            "candidatePaths" to candidates,
            "errors" to errors.takeLast(20)
        )
    }

    private fun resolve(frame: StackFrame, path: String): Value? {
        if (path.isBlank()) error("path is blank")
        val parts = path.split(".")
        val first = parsePart(parts.first())
        var current: Value? = resolveRoot(frame, first.name)
        current = applyIndex(current, first.index)
        for (part in parts.drop(1)) {
            val segment = parsePart(part)
            current = field(current, segment.name)
            current = applyIndex(current, segment.index)
        }
        return current
    }

    private fun resolveRoot(frame: StackFrame, name: String): Value? {
        if (name == "this") return frame.thisObject() ?: error("this is not available in frame")
        runCatching { frame.visibleVariableByName(name) }.getOrNull()?.let { return frame.getValue(it) }
        val thisObject = frame.thisObject()
        fieldOrNull(thisObject, name)?.let { return it }
        val visibleVars = runCatching { frame.visibleVariables() }.getOrDefault(emptyList())
        for (variable in visibleVars) {
            val value = runCatching { frame.getValue(variable) }.getOrNull() as? ObjectReference ?: continue
            fieldOrNull(value, name)?.let { return it }
        }
        val kotlinReceiver = visibleVars.firstOrNull {
            it.name().startsWith("\$this") || it.name().startsWith("this$")
        }?.let { runCatching { frame.getValue(it) }.getOrNull() as? ObjectReference }
        fieldOrNull(kotlinReceiver, name)?.let { return it }
        error("local variable or receiver field not found: $name")
    }

    private fun field(value: Value?, name: String): Value? {
        val obj = value as? ObjectReference ?: error("cannot read field '$name' from ${value?.type()?.name() ?: "null"}")
        val field = obj.referenceType().fieldByName(name)
            ?: obj.referenceType().allFields().firstOrNull { it.name() == name }
            ?: error("field not found: $name")
        return obj.getValue(field)
    }

    private fun fieldOrNull(value: Value?, name: String): Value? {
        val obj = value as? ObjectReference ?: return null
        val field = obj.referenceType().fieldByName(name)
            ?: obj.referenceType().allFields().firstOrNull { it.name() == name }
            ?: return null
        return runCatching { obj.getValue(field) }.getOrNull()
    }

    private fun applyIndex(value: Value?, index: Int?): Value? {
        if (index == null) return value
        val array = value as? ArrayReference ?: error("cannot index ${value?.type()?.name() ?: "null"}")
        if (index < 0 || index >= array.length()) error("array index out of range: $index")
        return array.getValue(index)
    }

    private fun parsePart(raw: String): PathPart {
        val match = Regex("""([^\[\]]+)(?:\[(\d+)])?""").matchEntire(raw)
            ?: error("invalid path segment: $raw")
        return PathPart(match.groupValues[1], match.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }?.toInt())
    }

    private fun orderedFrames(frames: List<StackFrame>, requestedFrameId: Int, limit: Int): List<Pair<Int, StackFrame>> {
        val bounded = frames.take(limit.coerceAtLeast(1))
        val ids = buildList {
            if (requestedFrameId in bounded.indices) add(requestedFrameId)
            addAll(bounded.indices.filter { it != requestedFrameId })
        }
        return ids.map { it to bounded[it] }
    }

    private fun aliasCandidates(path: String, aliases: Map<String, List<String>>): List<String> {
        val trimmed = path.trim()
        if (trimmed.isBlank()) return emptyList()
        val out = linkedSetOf<String>()
        out.add(trimmed)
        aliases[trimmed]?.forEach { out.add(it) }
        val root = trimmed.substringBefore(".")
        val suffix = trimmed.removePrefix(root).removePrefix(".")
        aliases[root]?.forEach { aliasRoot ->
            out.add(if (suffix.isBlank()) aliasRoot else "$aliasRoot.$suffix")
        }
        builtInAliases(trimmed).forEach { out.add(it) }
        return out.toList()
    }

    private fun builtInAliases(path: String): List<String> {
        if (path.startsWith("this.")) return emptyList()
        val root = path.substringBefore(".")
        val suffix = path.removePrefix(root).removePrefix(".")
        fun join(base: String) = if (suffix.isBlank()) base else "$base.$suffix"
        val roots = when (root) {
            "loadContext" -> listOf("loadContext", "this.loadContext", "loadTask.loadContext", "this.loadTask.loadContext", "taskInfo.task.loadContext", "action.loadTask.loadContext")
            "pageContext" -> listOf("pageContext", "this.pageContext", "loadTask.pageContext", "this.loadTask.pageContext", "taskInfo.task.pageContext", "action.loadTask.pageContext")
            "pageModel" -> listOf("pageModel", "this.pageModel", "loadContext.pageModel", "this.loadContext.pageModel", "loadTask.loadContext.pageModel", "this.loadTask.loadContext.pageModel", "taskInfo.task.loadContext.pageModel", "pageContext.pageModel", "this.pageContext.pageModel", "loadTask.pageContext.pageModel", "taskInfo.task.pageContext.pageModel")
            "rootComponent" -> listOf("rootComponent", "loadContext.rootComponent", "this.loadContext.rootComponent", "loadTask.loadContext.rootComponent", "this.loadTask.loadContext.rootComponent", "taskInfo.task.loadContext.rootComponent")
            "x2DataModel" -> listOf("x2DataModel", "loadContext.x2DataModel", "this.loadContext.x2DataModel", "loadTask.loadContext.x2DataModel", "this.loadTask.loadContext.x2DataModel", "taskInfo.task.loadContext.x2DataModel")
            "loadTask" -> listOf("loadTask", "this.loadTask")
            else -> listOf(root, "this.$root")
        }
        return roots.map { join(it) }
    }
}

private data class PathPart(val name: String, val index: Int?)

private object VariableReadArtifactWriter {
    fun maybeSpill(sessionId: String, frameId: Int, result: Map<String, Any?>, options: RenderOptions): Map<String, Any?> {
        val json = Json.stringify(result)
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        if (!options.forceArtifact && bytes.size <= options.artifactThresholdBytes) return result

        val root = if (options.outputDir.isNullOrBlank()) {
            File(System.getProperty("java.io.tmpdir"), "android-debug-mcp/artifacts/$sessionId")
        } else {
            File(options.outputDir, sessionId)
        }.also { it.mkdirs() }
        val file = File(root, "variables-frame${frameId}-${Instant.now().toEpochMilli()}.json")
        file.writeBytes(bytes)

        return LinkedHashMap<String, Any?>().apply {
            putAll(result.filterKeys { it != "values" })
            put("values", summarize(result["values"]))
            put(
                "artifact",
                mapOf(
                    "path" to file.absolutePath,
                    "mimeType" to "application/json",
                    "bytes" to bytes.size,
                    "reason" to if (options.forceArtifact) "forceArtifact" else "artifactThresholdBytes",
                    "artifactThresholdBytes" to options.artifactThresholdBytes
                )
            )
        }
    }

    private fun summarize(value: Any?): Any? = when (value) {
        is Map<*, *> -> {
            val keys = value.keys.map { it.toString() }
            when {
                value.containsKey("ok") && value.containsKey("value") -> linkedMapOf<String, Any?>(
                    "ok" to value["ok"],
                    "type" to value["type"],
                    "valueSummary" to summarizeValue(value["value"])
                )
                value.containsKey("kind") || value.containsKey("type") -> summarizeValue(value)
                else -> value.entries.associate { it.key.toString() to summarize(it.value) }
                    .let { if (keys.size > 40) it + ("_summary" to mapOf("entryCount" to keys.size)) else it }
            }
        }
        is Iterable<*> -> value.take(20).map { summarize(it) }.let {
            if (value.count() > 20) it + mapOf("_truncated" to true, "_size" to value.count()) else it
        }
        else -> value
    }

    private fun summarizeValue(value: Any?): Any? {
        if (value !is Map<*, *>) return summarize(value)
        val keep = listOf(
            "kind", "type", "objectId", "ref", "size", "length", "entries", "items", "truncated",
            "nodeId", "id", "nid", "name", "cardName", "componentName", "typeName", "version",
            "cardType", "childrenCount", "eventsCount", "oldListSize", "newListSize", "changesCount",
            "summary", "changeType", "position", "count", "fromPosition", "toPosition"
        )
        return keep.filter { value.containsKey(it) }.associateWith { key ->
            when (key) {
                "entries", "items" -> (value[key] as? Iterable<*>)?.take(5)?.map { summarizeValue(it) }
                else -> summarize(value[key])
            }
        } + mapOf("_keys" to value.keys.map { it.toString() }.take(30))
    }
}

private object ConditionEvaluator {
    fun matches(condition: String?, frame: StackFrame): Boolean {
        val c = condition?.trim().orEmpty()
        if (c.isBlank()) return true
        Regex("""local\("([^"]+)"\)\s*==\s*"([^"]*)"""").matchEntire(c)?.let { return local(frame, it.groupValues[1]) == it.groupValues[2] }
        Regex("""local\("([^"]+)"\)\s*contains\s*"([^"]*)"""").matchEntire(c)?.let { return local(frame, it.groupValues[1])?.contains(it.groupValues[2]) == true }
        Regex("""field\("([^"]+)"\)\s*==\s*"([^"]*)"""").matchEntire(c)?.let { return field(frame, it.groupValues[1]) == it.groupValues[2] }
        Regex("""field\("([^"]+)"\)\s*contains\s*"([^"]*)"""").matchEntire(c)?.let { return field(frame, it.groupValues[1])?.contains(it.groupValues[2]) == true }
        Regex("""notNull\("([^"]+)"\)""").matchEntire(c)?.let { return value(frame, it.groupValues[1]) != null }
        return false
    }

    private fun local(frame: StackFrame, name: String): String? {
        val variable = runCatching { frame.visibleVariableByName(name) }.getOrNull() ?: return null
        return ObjectRenderer.render(frame.getValue(variable), 1)?.toString()
    }

    private fun field(frame: StackFrame, path: String): String? {
        return value(frame, path)?.toString()
    }

    private fun value(frame: StackFrame, path: String): Any? {
        if (!path.startsWith("this.")) return local(frame, path)
        var current: Value? = frame.thisObject()
        for (part in path.removePrefix("this.").split(".")) {
            val obj = current as? ObjectReference ?: return null
            val field = obj.referenceType().fieldByName(part) ?: return null
            current = obj.getValue(field)
        }
        return ObjectRenderer.render(current, 1)
    }
}

private object ObjectRenderer {
    fun render(value: Value?, depth: Int): Any? = render(value, RenderOptions(maxDepth = depth))

    fun render(value: Value?, options: RenderOptions): Any? = renderValue(value, options, options.maxDepth, mutableSetOf())

    private fun renderValue(value: Value?, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Any? {
        if (value == null) return null
        return when (value) {
            is BooleanValue -> value.value()
            is ByteValue -> value.value()
            is CharValue -> value.value().toString()
            is DoubleValue -> value.value()
            is FloatValue -> value.value()
            is IntegerValue -> value.value()
            is LongValue -> value.value()
            is ShortValue -> value.value()
            is StringReference -> truncate(value.value(), options.maxStringLength)
            is ArrayReference -> if (depth <= 0) shallow(value) else renderArray(value, options, depth, seen)
            is ObjectReference -> if (depth <= 0) shallow(value) else renderObject(value, options, depth, seen)
            else -> value.toString()
        }
    }

    private fun shallow(value: Value?): Any? {
        if (value == null) return null
        return when (value) {
            is BooleanValue -> value.value()
            is ByteValue -> value.value()
            is CharValue -> value.value().toString()
            is DoubleValue -> value.value()
            is FloatValue -> value.value()
            is IntegerValue -> value.value()
            is LongValue -> value.value()
            is ShortValue -> value.value()
            is StringReference -> truncate(value.value(), 1000)
            is ArrayReference -> mapOf("type" to value.referenceType().name(), "length" to value.length())
            is ObjectReference -> mapOf("objectId" to value.uniqueID().toString(), "type" to value.referenceType().name())
            else -> value.toString()
        }
    }

    private fun renderArray(array: ArrayReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val count = min(array.length(), options.maxArrayItems)
        return mapOf(
            "kind" to "array",
            "type" to array.referenceType().name(),
            "length" to array.length(),
            "items" to if (count > 0) array.getValues(0, count).map { renderValue(it, options, depth - 1, seen) } else emptyList<Any?>(),
            "truncated" to (array.length() > options.maxArrayItems)
        )
    }

    private fun renderObject(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val objectId = obj.uniqueID()
        val typeName = obj.referenceType().name()
        if (isTypeExcluded(typeName, options)) {
            return mapOf("objectId" to objectId.toString(), "type" to typeName, "kind" to "filtered_type", "filtered" to true)
        }
        if (options.includeTypes.isNotEmpty() && !isTypeIncluded(typeName, options)) {
            return mapOf("objectId" to objectId.toString(), "type" to typeName, "kind" to "filtered_type", "filtered" to true)
        }
        if (!seen.add(objectId)) {
            return mapOf("objectId" to objectId.toString(), "type" to typeName, "ref" to true)
        }
        val rendered = try {
            when {
                renderBoxedPrimitive(obj) != null -> mapOf("kind" to "boxed", "type" to typeName, "value" to renderBoxedPrimitive(obj))
                typeName == "java.lang.Class" -> renderPlainObject(obj, options, depth, seen)
                isAndroidBundle(typeName) -> renderBundle(obj, options, depth, seen)
                typeName == "android.content.Intent" -> renderIntent(obj, options, depth, seen)
                typeName == "android.content.ComponentName" -> renderComponentName(obj)
                typeName.startsWith("android.net.Uri") -> renderUri(obj, options, depth, seen)
                hasType(obj, "android.view.View") -> renderView(obj, options, depth, seen)
                typeName == "android.util.ArrayMap" || typeName == "androidx.collection.ArrayMap" -> renderArrayMap(obj, options, depth, seen)
                typeName == "android.util.ArraySet" || typeName == "androidx.collection.ArraySet" -> renderArraySet(obj, options, depth, seen)
                typeName == "android.util.SparseArray" || typeName == "android.util.LongSparseArray" -> renderSparseArray(obj, options, depth, seen)
                isEmptyCollection(typeName) -> renderEmptyCollection(typeName)
                isSingletonList(typeName) -> renderSingletonList(obj, options, depth, seen)
                isSingletonMap(typeName) -> renderSingletonMap(obj, options, depth, seen)
                isListLike(obj) -> renderList(obj, options, depth, seen)
                isSetLike(obj) -> renderSet(obj, options, depth, seen)
                isMapLike(obj) -> renderMap(obj, options, depth, seen)
                isKotlinPair(typeName) -> renderSelectedFields(obj, "kotlin_tuple", options, depth, seen, "first", "second", "third")
                isKotlinDataClass(obj) -> renderKotlinDataClass(obj, options, depth, seen)
                else -> renderPlainObject(obj, options, depth, seen)
            }
        } finally {
            seen.remove(objectId)
        }
        return applyFieldProjection(rendered, options)
    }

    private fun renderBoxedPrimitive(obj: ObjectReference): Any? {
        val type = obj.referenceType().name()
        if (type !in setOf(
                "java.lang.Boolean", "java.lang.Byte", "java.lang.Character", "java.lang.Double",
                "java.lang.Float", "java.lang.Integer", "java.lang.Long", "java.lang.Short"
            )
        ) return null
        return shallow(fieldValue(obj, "value"))
    }

    private fun renderBundle(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val map = fieldValue(obj, "mMap") as? ObjectReference
        return base(obj, "android_bundle") + mapOf(
            "map" to map?.let { renderValue(it, options, depth - 1, seen) },
            "parcelledDataPresent" to (fieldValue(obj, "mParcelledData") != null)
        )
    }

    private fun renderIntent(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> =
        base(obj, "android_intent") + mapOf(
            "action" to fieldString(obj, "mAction"),
            "data" to renderValue(fieldValue(obj, "mData"), options, depth - 1, seen),
            "typeName" to fieldString(obj, "mType"),
            "packageName" to fieldString(obj, "mPackage"),
            "component" to (fieldValue(obj, "mComponent") as? ObjectReference)?.let { renderComponentName(it) },
            "flags" to (fieldInt(obj, "mFlags")?.let { "0x%08x".format(it) }),
            "categories" to renderValue(fieldValue(obj, "mCategories"), options, depth - 1, seen),
            "extras" to (fieldValue(obj, "mExtras") as? ObjectReference)?.let { renderBundle(it, options, depth - 1, seen) }
        )

    private fun renderComponentName(obj: ObjectReference): Map<String, Any?> =
        base(obj, "android_component_name") + mapOf("packageName" to fieldString(obj, "mPackage"), "className" to fieldString(obj, "mClass"))

    private fun renderUri(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> =
        base(obj, "android_uri") + mapOf(
            "uriString" to (fieldString(obj, "uriString") ?: fieldString(obj, "cachedString")),
            "scheme" to fieldString(obj, "scheme"),
            "authority" to renderValue(fieldValue(obj, "authority"), options, depth - 1, seen),
            "path" to renderValue(fieldValue(obj, "path"), options, depth - 1, seen),
            "query" to renderValue(fieldValue(obj, "query"), options, depth - 1, seen),
            "fragment" to renderValue(fieldValue(obj, "fragment"), options, depth - 1, seen)
        )

    private fun renderView(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val flags = fieldInt(obj, "mViewFlags")
        val id = fieldInt(obj, "mID")
        val children = fieldValue(obj, "mChildren") as? ArrayReference
        val childCount = fieldInt(obj, "mChildrenCount") ?: 0
        val childLimit = min(childCount, options.maxArrayItems)
        return base(obj, "android_view") + mapOf(
            "viewClass" to obj.referenceType().name(),
            "id" to id,
            "idHex" to id?.takeIf { it != -1 }?.let { "0x%08x".format(it) },
            "visibility" to flags?.let { visibilityName(it) },
            "bounds" to mapOf(
                "left" to fieldInt(obj, "mLeft"),
                "top" to fieldInt(obj, "mTop"),
                "right" to fieldInt(obj, "mRight"),
                "bottom" to fieldInt(obj, "mBottom")
            ),
            "size" to mapOf(
                "width" to ((fieldInt(obj, "mRight") ?: 0) - (fieldInt(obj, "mLeft") ?: 0)),
                "height" to ((fieldInt(obj, "mBottom") ?: 0) - (fieldInt(obj, "mTop") ?: 0))
            ),
            "contentDescription" to renderValue(fieldValue(obj, "mContentDescription"), options, depth - 1, seen),
            "text" to renderValue(fieldValue(obj, "mText"), options, depth - 1, seen),
            "tag" to renderValue(fieldValue(obj, "mTag"), options, depth - 1, seen),
            "childrenCount" to childCount.takeIf { it > 0 },
            "children" to if (children != null && childLimit > 0) children.getValues(0, childLimit).mapNotNull { it as? ObjectReference }.map { shallow(it) } else emptyList<Any?>()
        )
    }

    private fun renderArrayMap(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val size = fieldInt(obj, "mSize") ?: 0
        val array = fieldValue(obj, "mArray") as? ArrayReference
        val entries = mutableListOf<Map<String, Any?>>()
        if (array != null) {
            val count = min(size, options.maxArrayItems)
            for (i in 0 until count) {
                entries.add(mapOf(
                    "key" to renderValue(array.getValue(i * 2), options, depth - 1, seen),
                    "value" to renderValue(array.getValue(i * 2 + 1), options, depth - 1, seen)
                ))
            }
        }
        return base(obj, "array_map") + mapOf("size" to size, "entries" to entries, "truncated" to (size > options.maxArrayItems))
    }

    private fun renderArraySet(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val size = fieldInt(obj, "mSize") ?: 0
        val array = fieldValue(obj, "mArray") as? ArrayReference
        val count = min(size, options.maxArrayItems)
        return base(obj, "array_set") + mapOf(
            "size" to size,
            "items" to if (array != null && count > 0) array.getValues(0, count).map { renderValue(it, options, depth - 1, seen) } else emptyList<Any?>(),
            "truncated" to (size > options.maxArrayItems)
        )
    }

    private fun renderSparseArray(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val size = fieldInt(obj, "mSize") ?: 0
        val keys = fieldValue(obj, "mKeys") as? ArrayReference
        val values = fieldValue(obj, "mValues") as? ArrayReference
        val count = min(size, options.maxArrayItems)
        val entries = (0 until count).map {
            mapOf("key" to shallow(keys?.getValue(it)), "value" to renderValue(values?.getValue(it), options, depth - 1, seen))
        }
        return base(obj, "sparse_array") + mapOf("size" to size, "entries" to entries, "truncated" to (size > options.maxArrayItems))
    }

    private fun renderEmptyCollection(typeName: String): Map<String, Any?> = mapOf("kind" to "collection", "type" to typeName, "size" to 0, "items" to emptyList<Any?>())

    private fun renderSingletonList(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> =
        base(obj, "list") + mapOf("size" to 1, "items" to listOf(renderValue(fieldValue(obj, "element"), options, depth - 1, seen)))

    private fun renderSingletonMap(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> =
        base(obj, "map") + mapOf("size" to 1, "entries" to listOf(mapOf(
            "key" to renderValue(fieldValue(obj, "k"), options, depth - 1, seen),
            "value" to renderValue(fieldValue(obj, "v"), options, depth - 1, seen)
        )))

    private fun renderList(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val items = listItems(obj, options.maxArrayItems)
        return base(obj, "list") + mapOf(
            "size" to collectionSize(obj),
            "items" to items.map { renderValue(it, options, depth - 1, seen) },
            "truncated" to ((collectionSize(obj) ?: items.size) > options.maxArrayItems)
        )
    }

    private fun renderSet(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val map = fieldValue(obj, "map") as? ObjectReference
        val items = if (map != null) mapEntries(map, options.maxArrayItems).map { it.first } else listItems(obj, options.maxArrayItems)
        return base(obj, "set") + mapOf(
            "size" to collectionSize(obj),
            "items" to items.map { renderValue(it, options, depth - 1, seen) },
            "truncated" to ((collectionSize(obj) ?: items.size) > options.maxArrayItems)
        )
    }

    private fun renderMap(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val entries = mapEntries(obj, options.maxArrayItems)
        return base(obj, "map") + mapOf(
            "size" to collectionSize(obj),
            "entries" to entries.map { (key, value) ->
                mapOf("key" to renderValue(key, options, depth - 1, seen), "value" to renderValue(value, options, depth - 1, seen))
            },
            "truncated" to ((collectionSize(obj) ?: entries.size) > options.maxArrayItems)
        )
    }

    private fun renderKotlinDataClass(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> =
        base(obj, "kotlin_data_class") + mapOf("properties" to renderCleanFields(obj, options, depth, seen))

    private fun renderSelectedFields(obj: ObjectReference, kind: String, options: RenderOptions, depth: Int, seen: MutableSet<Long>, vararg names: String): Map<String, Any?> {
        return base(obj, kind) + mapOf(
            "fields" to names.associateWith { name -> renderValue(fieldValue(obj, name), options, depth - 1, seen) }
        )
    }

    private fun renderPlainObject(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> =
        base(obj, "object") + mapOf("fields" to renderCleanFields(obj, options, depth, seen))

    private fun renderCleanFields(obj: ObjectReference, options: RenderOptions, depth: Int, seen: MutableSet<Long>): Map<String, Any?> {
        val fields = cleanFields(obj, options).take(options.maxFields)
        val values = obj.getValues(fields)
        return fields.associate { field: Field -> field.name() to renderValue(values[field], options, depth - 1, seen) }
    }

    private fun listItems(obj: ObjectReference?, limit: Int): List<Value?> {
        if (obj == null || limit <= 0) return emptyList()
        val typeName = obj.referenceType().name()
        val size = collectionSize(obj) ?: limit
        val count = min(size, limit)
        val array = when {
            typeName.startsWith("java.util.ArrayList") || typeName.startsWith("java.util.Vector") -> fieldValue(obj, "elementData") as? ArrayReference
            typeName.startsWith("java.util.Arrays\$ArrayList") -> fieldValue(obj, "a") as? ArrayReference
            typeName == "android.util.ArraySet" || typeName == "androidx.collection.ArraySet" -> fieldValue(obj, "mArray") as? ArrayReference
            else -> null
        }
        if (array != null) return if (count > 0) array.getValues(0, min(count, array.length())) else emptyList()
        if (typeName.startsWith("java.util.LinkedList")) {
            val items = mutableListOf<Value?>()
            var node = fieldValue(obj, "first") as? ObjectReference
            while (node != null && items.size < limit) {
                items.add(fieldValue(node, "item"))
                node = fieldValue(node, "next") as? ObjectReference
            }
            return items
        }
        return emptyList()
    }

    private fun mapEntries(obj: ObjectReference, limit: Int): List<Pair<Value?, Value?>> {
        if (limit <= 0) return emptyList()
        if (obj.referenceType().name() == "android.util.ArrayMap" || obj.referenceType().name() == "androidx.collection.ArrayMap") {
            val size = fieldInt(obj, "mSize") ?: 0
            val array = fieldValue(obj, "mArray") as? ArrayReference ?: return emptyList()
            return (0 until min(size, limit)).map { array.getValue(it * 2) to array.getValue(it * 2 + 1) }
        }
        val table = fieldValue(obj, "table") as? ArrayReference
        if (table != null) {
            val entries = mutableListOf<Pair<Value?, Value?>>()
            for (bucketIndex in 0 until table.length()) {
                var node = table.getValue(bucketIndex) as? ObjectReference
                while (node != null && entries.size < limit) {
                    entries.add(fieldValue(node, "key") to fieldValue(node, "value"))
                    node = fieldValue(node, "next") as? ObjectReference
                }
                if (entries.size >= limit) break
            }
            return entries
        }
        val root = fieldValue(obj, "root") as? ObjectReference
        if (root != null) {
            val entries = mutableListOf<Pair<Value?, Value?>>()
            collectTreeMapEntries(root, entries, limit)
            return entries
        }
        return emptyList()
    }

    private fun collectTreeMapEntries(node: ObjectReference?, out: MutableList<Pair<Value?, Value?>>, limit: Int) {
        if (node == null || out.size >= limit) return
        collectTreeMapEntries(fieldValue(node, "left") as? ObjectReference, out, limit)
        if (out.size < limit) out.add(fieldValue(node, "key") to fieldValue(node, "value"))
        collectTreeMapEntries(fieldValue(node, "right") as? ObjectReference, out, limit)
    }

    private fun collectionSize(obj: ObjectReference?): Int? {
        if (obj == null) return null
        return fieldInt(obj, "size")
            ?: fieldInt(obj, "_size")
            ?: fieldInt(obj, "mSize")
            ?: fieldInt(obj, "mChildrenCount")
            ?: (fieldValue(obj, "elementData") as? ArrayReference)?.length()
            ?: (fieldValue(obj, "a") as? ArrayReference)?.length()
    }

    private fun fieldValue(obj: ObjectReference?, name: String): Value? {
        if (obj == null) return null
        val field = obj.referenceType().allFields().firstOrNull { it.name() == name } ?: return null
        return runCatching { obj.getValue(field) }.getOrNull()
    }

    private fun fieldString(obj: ObjectReference?, name: String): String? {
        val value = fieldValue(obj, name) ?: return null
        return when (value) {
            is StringReference -> truncate(value.value(), 2000)
            else -> null
        }
    }

    private fun fieldInt(obj: ObjectReference?, name: String): Int? {
        val value = fieldValue(obj, name) ?: return null
        return when (value) {
            is IntegerValue -> value.value()
            is ShortValue -> value.value().toInt()
            is ByteValue -> value.value().toInt()
            else -> value.toString().toIntOrNull()
        }
    }

    private fun enumName(obj: ObjectReference?): String? = obj?.let { fieldString(it, "name") ?: fieldString(it, "\$name") ?: it.toString() }

    private fun cleanFields(obj: ObjectReference, options: RenderOptions): List<Field> {
        return obj.referenceType().allFields().filter { field ->
            val name = field.name()
            !runCatching { field.isStatic }.getOrDefault(false) &&
                !runCatching { field.isSynthetic }.getOrDefault(false) &&
                !skipField(name) &&
                fieldIncluded(name, options) &&
                !fieldExcluded(name, options)
        }
    }

    private fun skipField(name: String): Boolean =
        name == "shadow\$_klass_" ||
            name == "shadow\$_monitor_" ||
            name == "serialVersionUID" ||
            name == "Companion" ||
            name == "CREATOR" ||
            name == "\$stable" ||
            name.startsWith("\$jacoco") ||
            name.startsWith("this$")

    private fun applyFieldProjection(value: Map<String, Any?>, options: RenderOptions): Map<String, Any?> {
        if (options.includeFields.isEmpty() && options.excludeFields.isEmpty()) return value
        val alwaysKeep = setOf(
            "objectId", "type", "kind", "ref", "filtered", "_keys",
            "size", "length", "items", "entries", "truncated",
            "id", "nodeId", "nid", "name", "typeName", "cardName", "componentName", "version", "cardType"
        )
        return value.filterKeys { key ->
            key in alwaysKeep ||
                ((options.includeFields.isEmpty() || fieldIncluded(key, options)) && !fieldExcluded(key, options))
        }
    }

    private fun fieldIncluded(name: String, options: RenderOptions): Boolean =
        options.includeFields.isEmpty() || options.includeFields.any { matchesPattern(name, it) }

    private fun fieldExcluded(name: String, options: RenderOptions): Boolean =
        options.excludeFields.any { matchesPattern(name, it) }

    private fun base(obj: ObjectReference, kind: String): Map<String, Any?> = mapOf(
        "objectId" to obj.uniqueID().toString(),
        "type" to obj.referenceType().name(),
        "kind" to kind
    )

    private fun hasType(obj: ObjectReference, name: String): Boolean = typeNames(obj).contains(name)

    private fun isTypeIncluded(typeName: String, options: RenderOptions): Boolean =
        options.includeTypes.any { matchesType(typeName, it) }

    private fun isTypeExcluded(typeName: String, options: RenderOptions): Boolean =
        options.excludeTypes.any { matchesType(typeName, it) }

    private fun matchesType(typeName: String, pattern: String): Boolean {
        val simple = typeName.substringAfterLast('.').substringAfterLast('$')
        return matchesPattern(typeName, pattern) || matchesPattern(simple, pattern)
    }

    private fun matchesPattern(value: String, rawPattern: String): Boolean {
        val pattern = rawPattern.trim()
        if (pattern.isEmpty()) return false
        if (pattern == value) return true
        if (!pattern.contains("*")) return value.endsWith(".$pattern") || value.endsWith("\$$pattern")
        val regex = pattern.split("*").joinToString(".*") { Regex.escape(it) }.toRegex()
        return regex.matches(value)
    }

    private fun typeNames(obj: ObjectReference): Set<String> {
        val type = obj.referenceType()
        val names = linkedSetOf<String>()
        names.add(type.name())
        when (type) {
            is ClassType -> {
                var current: ClassType? = type
                while (current != null) {
                    val cls = current
                    names.add(cls.name())
                    names.addAll(runCatching { cls.allInterfaces().map { it.name() } }.getOrDefault(emptyList()))
                    current = runCatching { cls.superclass() }.getOrNull()
                }
            }
            is InterfaceType -> names.addAll(runCatching { type.superinterfaces().map { it.name() } }.getOrDefault(emptyList()))
        }
        return names
    }

    private fun isListLike(obj: ObjectReference): Boolean = hasType(obj, "java.util.List")
    private fun isSetLike(obj: ObjectReference): Boolean = hasType(obj, "java.util.Set")
    private fun isMapLike(obj: ObjectReference): Boolean = hasType(obj, "java.util.Map")
    private fun isAndroidBundle(typeName: String): Boolean = typeName == "android.os.Bundle" || typeName == "android.os.BaseBundle" || typeName == "android.os.PersistableBundle"
    private fun isEmptyCollection(typeName: String): Boolean = typeName.contains("EmptyList") || typeName.contains("EmptySet") || typeName.contains("EmptyMap") || typeName == "kotlin.collections.EmptyList" || typeName == "kotlin.collections.EmptySet" || typeName == "kotlin.collections.EmptyMap"
    private fun isSingletonList(typeName: String): Boolean = typeName.contains("SingletonList")
    private fun isSingletonMap(typeName: String): Boolean = typeName.contains("SingletonMap")
    private fun isKotlinPair(typeName: String): Boolean = typeName == "kotlin.Pair" || typeName == "kotlin.Triple"

    private fun isKotlinDataClass(obj: ObjectReference): Boolean {
        val methods = runCatching { obj.referenceType().methods().map { it.name() } }.getOrDefault(emptyList())
        return methods.any { it.startsWith("component1") } && methods.contains("copy")
    }

    private fun visibilityName(flags: Int): String = when (flags and 0x0000000C) {
        0x00000000 -> "VISIBLE"
        0x00000004 -> "INVISIBLE"
        0x00000008 -> "GONE"
        else -> "UNKNOWN"
    }

    private fun truncate(s: String, maxLength: Int): String = if (s.length > maxLength) s.take(maxLength) + "...<truncated>" else s
}

private data class SourceResolveOptions(
    val className: String,
    val roots: List<String>,
    val sourceSets: Set<String>,
    val includeGenerated: Boolean,
    val maxResults: Int
)

private data class ClassNameInfo(
    val rawClassName: String,
    val normalizedClassName: String,
    val packageName: String,
    val rawSimpleName: String,
    val outerSimpleName: String,
    val sourceBaseNames: List<String>,
    val declarationNames: List<String>,
    val packagePath: String
)

private data class SourceRootInfo(
    val path: File,
    val inputRoot: File,
    val moduleRoot: File,
    val sourceSet: String,
    val language: String,
    val generated: Boolean
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "path" to path.absolutePath,
        "moduleRoot" to moduleRoot.absolutePath,
        "moduleName" to moduleRoot.name,
        "modulePath" to relativePath(inputRoot, moduleRoot),
        "sourceSet" to sourceSet,
        "sourceSetKind" to sourceSetKind(sourceSet),
        "language" to language,
        "generated" to generated
    )
}

private data class SourceCandidate(
    val file: File,
    val root: SourceRootInfo,
    val score: Int,
    val confidence: String,
    val packageName: String?,
    val packageMatch: Boolean,
    val declarationMatch: Boolean,
    val declarationName: String?,
    val declarationLine: Int?,
    val kotlinRole: String?,
    val reasons: List<String>
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "path" to file.absolutePath,
        "relativePath" to relativePath(root.path, file),
        "moduleRoot" to root.moduleRoot.absolutePath,
        "moduleName" to root.moduleRoot.name,
        "modulePath" to relativePath(root.inputRoot, root.moduleRoot),
        "sourceSet" to root.sourceSet,
        "sourceSetKind" to sourceSetKind(root.sourceSet),
        "language" to root.language,
        "generated" to root.generated,
        "packageName" to packageName,
        "packageMatch" to packageMatch,
        "declarationMatch" to declarationMatch,
        "declarationName" to declarationName,
        "declarationLine" to declarationLine,
        "kotlinRole" to kotlinRole,
        "score" to score,
        "confidence" to confidence,
        "reasons" to reasons
    )
}

private object SourceResolver {
    private val defaultSourceRoots = listOf(".")

    fun resolve(options: SourceResolveOptions): Map<String, Any?> {
        val classInfo = parseClassName(options.className)
        val explicitRoots = options.roots.map(::expandPath).filter { it.isDirectory }
        val rootInputs = if (explicitRoots.isNotEmpty()) {
            explicitRoots
        } else {
            defaultSourceRoots.map(::File).filter { it.isDirectory }.map { it.safeCanonical() }
        }
        val sourceRoots = rootInputs
            .flatMap { discoverSourceRoots(it, classInfo, options.includeGenerated, options.sourceSets) }
            .distinctBy { it.path.absolutePath }

        val candidates = linkedMapOf<String, SourceCandidate>()
        sourceRoots.forEach { sourceRoot ->
            candidatesFromRoot(sourceRoot, classInfo).forEach { candidate ->
                val key = candidate.file.safeCanonical().absolutePath
                val existing = candidates[key]
                if (existing == null || candidate.score > existing.score) candidates[key] = candidate
            }
        }

        val sorted = candidates.values.sortedWith(
            compareByDescending<SourceCandidate> { it.score }
                .thenBy { it.file.absolutePath }
        ).take(options.maxResults)

        return mapOf(
            "className" to options.className,
            "normalizedClassName" to classInfo.normalizedClassName,
            "packageName" to classInfo.packageName,
            "rawSimpleName" to classInfo.rawSimpleName,
            "outerSimpleName" to classInfo.outerSimpleName,
            "sourceBaseNames" to classInfo.sourceBaseNames,
            "declarationNames" to classInfo.declarationNames,
            "usedDefaultRoots" to explicitRoots.isEmpty(),
            "inputRoots" to rootInputs.map { it.absolutePath },
            "sourceSets" to options.sourceSets.toList().sorted(),
            "sourceRootCount" to sourceRoots.size,
            "sourceRoots" to sourceRoots.take(200).map { it.toMap() },
            "candidateCount" to candidates.size,
            "primary" to sorted.firstOrNull()?.toMap(),
            "candidates" to sorted.map { it.toMap() },
            "diagnostics" to mapOf(
                "searchedPackagePath" to classInfo.packagePath,
                "directFileNames" to classInfo.sourceBaseNames.flatMap { listOf("$it.kt", "$it.java") },
                "maxResults" to options.maxResults,
                "includeGenerated" to options.includeGenerated
            )
        )
    }

    private fun parseClassName(raw: String): ClassNameInfo {
        val trimmed = raw.trim()
        val descriptorName = if (trimmed.startsWith("L") && trimmed.endsWith(";")) {
            trimmed.drop(1).dropLast(1)
        } else {
            trimmed
        }
        val normalized = descriptorName.replace('/', '.').substringBefore("<")
        if (normalized.isBlank()) error("className is blank")
        val packageName = normalized.substringBeforeLast('.', "")
        val rawSimple = normalized.substringAfterLast('.')
        val outer = rawSimple.substringBefore('$')
        val baseNames = linkedSetOf<String>()
        baseNames.add(outer)
        if (outer.endsWith("Kt") && outer.length > 2) baseNames.add(outer.removeSuffix("Kt"))
        rawSimple.substringBefore('$').takeIf { it.isNotBlank() }?.let { baseNames.add(it) }
        val nestedNames = rawSimple.split('$').drop(1)
            .filter { it.isNotBlank() && it.toIntOrNull() == null && it !in syntheticNestedNames }
        val declarationNames = linkedSetOf<String>()
        declarationNames.addAll(baseNames.map { if (it.endsWith("Kt") && it.length > 2) it.removeSuffix("Kt") else it })
        declarationNames.addAll(nestedNames)
        return ClassNameInfo(
            rawClassName = raw,
            normalizedClassName = normalized,
            packageName = packageName,
            rawSimpleName = rawSimple,
            outerSimpleName = outer,
            sourceBaseNames = baseNames.filter { it.isNotBlank() },
            declarationNames = declarationNames.filter { it.isNotBlank() },
            packagePath = packageName.replace('.', File.separatorChar)
        )
    }

    private val syntheticNestedNames = setOf(
        "Companion", "DefaultImpls", "WhenMappings", "\$EnumSwitchMapping\$0"
    )

    private fun discoverSourceRoots(
        inputRoot: File,
        classInfo: ClassNameInfo,
        includeGenerated: Boolean,
        sourceSetFilter: Set<String>
    ): List<SourceRootInfo> {
        val root = inputRoot.safeCanonical()
        parseSourceRoot(root, root, includeGenerated)?.let {
            return listOf(it).filterBySourceSet(sourceSetFilter)
        }

        val out = mutableListOf<SourceRootInfo>()
        if (File(root, classInfo.packagePath).isDirectory) {
            out += SourceRootInfo(root, root, root, "direct", root.name, generated = isGeneratedPath(root))
        }
        root.walkTopDown()
            .onEnter { dir ->
                if (dir != root && shouldSkipDir(dir, includeGenerated)) {
                    false
                } else {
                    val parsed = parseSourceRoot(dir, root, includeGenerated)
                    if (parsed != null) {
                        out += parsed
                        false
                    } else {
                        true
                    }
                }
            }
            .forEach { }
        return out.filterBySourceSet(sourceSetFilter).distinctBy { it.path.absolutePath }
    }

    private fun parseSourceRoot(dir: File, inputRoot: File, includeGenerated: Boolean): SourceRootInfo? {
        val language = dir.name.takeIf { it == "java" || it == "kotlin" } ?: return null
        if (!includeGenerated && isGeneratedPath(dir)) return null
        val sourceSetDir = dir.parentFile ?: return null
        val srcDir = sourceSetDir.parentFile ?: return null
        if (srcDir.name != "src") return null
        val moduleRoot = srcDir.parentFile ?: return null
        return SourceRootInfo(
            path = dir.safeCanonical(),
            inputRoot = inputRoot.safeCanonical(),
            moduleRoot = moduleRoot.safeCanonical(),
            sourceSet = sourceSetDir.name,
            language = language,
            generated = isGeneratedPath(dir)
        )
    }

    private fun List<SourceRootInfo>.filterBySourceSet(sourceSets: Set<String>): List<SourceRootInfo> =
        if (sourceSets.isEmpty()) this else filter { it.sourceSet in sourceSets }

    private fun shouldSkipDir(dir: File, includeGenerated: Boolean): Boolean {
        val name = dir.name
        if (name in setOf(".git", ".gradle", ".idea", ".kotlin", "node_modules", "out", ".cxx")) return true
        if (name == "build" && !includeGenerated) return true
        return false
    }

    private fun candidatesFromRoot(root: SourceRootInfo, classInfo: ClassNameInfo): List<SourceCandidate> {
        val packageDir = if (classInfo.packagePath.isBlank()) root.path else File(root.path, classInfo.packagePath)
        if (!packageDir.isDirectory) return emptyList()
        val files = linkedSetOf<File>()
        classInfo.sourceBaseNames.forEach { base ->
            files += File(packageDir, "$base.kt")
            files += File(packageDir, "$base.java")
        }
        packageDir.listFiles { file -> file.isFile && file.extension in setOf("kt", "java") }
            ?.take(500)
            ?.forEach { file ->
                if (looksRelevant(file, classInfo)) files += file
            }
        return files.filter { it.isFile }.map { analyzeCandidate(it.safeCanonical(), root, classInfo) }
    }

    private fun looksRelevant(file: File, classInfo: ClassNameInfo): Boolean {
        if (file.nameWithoutExtension in classInfo.sourceBaseNames) return true
        val text = runCatching { file.readText() }.getOrDefault("")
        return declarationMatch(text, classInfo).matched
    }

    private fun analyzeCandidate(file: File, root: SourceRootInfo, classInfo: ClassNameInfo): SourceCandidate {
        val text = runCatching { file.readText() }.getOrDefault("")
        val packageName = Regex("""(?m)^\s*package\s+([A-Za-z_][A-Za-z0-9_.]*)""").find(text)?.groupValues?.getOrNull(1)
        val packageMatch = classInfo.packageName.isBlank() || packageName == classInfo.packageName
        val declaration = declarationMatch(text, classInfo)
        val role = kotlinRole(text, root.sourceSet, classInfo)
        val reasons = mutableListOf<String>()
        var score = 0
        if (packageMatch) {
            score += 40
            reasons += "package-match"
        } else if (packageName == null && classInfo.packageName.isBlank()) {
            score += 20
            reasons += "default-package"
        } else {
            score -= 20
            reasons += "package-mismatch"
        }
        if (file.nameWithoutExtension in classInfo.sourceBaseNames) {
            score += 30
            reasons += "file-name-match"
        }
        if (declaration.matched) {
            score += if (declaration.name == classInfo.declarationNames.firstOrNull()) 30 else 22
            reasons += "declaration-match"
        }
        val sourceSetScore = sourceSetScore(root.sourceSet)
        score += sourceSetScore
        reasons += "sourceSet:${root.sourceSet}"
        if (role != null) {
            score += 5
            reasons += "kotlinRole:$role"
        }
        if (root.generated) {
            score -= 10
            reasons += "generated"
        }
        if (root.language == "kotlin") score += 2
        return SourceCandidate(
            file = file,
            root = root,
            score = score,
            confidence = confidence(score),
            packageName = packageName,
            packageMatch = packageMatch,
            declarationMatch = declaration.matched,
            declarationName = declaration.name,
            declarationLine = declaration.line,
            kotlinRole = role,
            reasons = reasons
        )
    }

    private data class DeclarationMatch(val matched: Boolean, val name: String?, val line: Int?)

    private fun declarationMatch(text: String, classInfo: ClassNameInfo): DeclarationMatch {
        for (name in classInfo.declarationNames) {
            val escaped = Regex.escape(name)
            val regex = Regex(
                """(?m)\b(?:actual\s+|expect\s+)?(?:(?:data|sealed|value|enum|annotation)\s+)?(?:class|object|interface)\s+$escaped\b|\b(?:actual\s+|expect\s+)?fun\s+interface\s+$escaped\b|\b(?:actual\s+|expect\s+)?typealias\s+$escaped\b"""
            )
            val match = regex.find(text) ?: continue
            return DeclarationMatch(true, name, lineNumber(text, match.range.first))
        }
        return DeclarationMatch(false, null, null)
    }

    private fun kotlinRole(text: String, sourceSet: String, classInfo: ClassNameInfo): String? {
        classInfo.declarationNames.forEach { name ->
            val escaped = Regex.escape(name)
            if (Regex("""(?m)\bactual\s+(?:(?:data|sealed|value|enum|annotation)\s+)?(?:class|object|interface)\s+$escaped\b|\bactual\s+fun\s+interface\s+$escaped\b|\bactual\s+typealias\s+$escaped\b""").containsMatchIn(text)) return "actual"
            if (Regex("""(?m)\bexpect\s+(?:(?:data|sealed|value|enum|annotation)\s+)?(?:class|object|interface)\s+$escaped\b|\bexpect\s+fun\s+interface\s+$escaped\b|\bexpect\s+typealias\s+$escaped\b""").containsMatchIn(text)) return "expect"
        }
        val kind = sourceSetKind(sourceSet)
        return when (kind) {
            "common" -> "commonCandidate"
            "android", "jvm", "ios" -> "platformCandidate"
            else -> null
        }
    }

    private fun lineNumber(text: String, index: Int): Int = text.take(index).count { it == '\n' } + 1

    private fun sourceSetScore(sourceSet: String): Int = when {
        sourceSet.equals("main", true) -> 20
        sourceSet.equals("androidMain", true) -> 19
        sourceSet.equals("commonMain", true) -> 17
        sourceSet.contains("debug", true) -> 14
        sourceSet.contains("release", true) -> 13
        sourceSet.contains("main", true) -> 12
        sourceSet.contains("test", true) -> -20
        sourceSet == "direct" -> 8
        else -> 5
    }

    private fun confidence(score: Int): String = when {
        score >= 90 -> "high"
        score >= 65 -> "medium"
        else -> "low"
    }
}

private fun str(args: Map<*, *>, key: String): String = args[key] as? String ?: error("$key is required")
private fun int(args: Map<*, *>, key: String): Int = (args[key] as? Number)?.toInt() ?: args[key]?.toString()?.toIntOrNull() ?: error("$key is required")
private fun int(args: Map<*, *>, key: String, default: Int): Int = (args[key] as? Number)?.toInt() ?: args[key]?.toString()?.toIntOrNull() ?: default
private fun long(args: Map<*, *>, key: String, default: Long): Long = (args[key] as? Number)?.toLong() ?: args[key]?.toString()?.toLongOrNull() ?: default
private fun bool(args: Map<*, *>, key: String, default: Boolean): Boolean = args[key] as? Boolean ?: args[key]?.toString()?.toBooleanStrictOrNull() ?: default
private fun optionalStringList(args: Map<*, *>, key: String): List<String> {
    val value = args[key] as? Iterable<*> ?: return emptyList()
    return value.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }
}
private fun stringList(args: Map<*, *>, key: String): List<String> {
    val value = args[key] as? Iterable<*> ?: error("$key is required")
    return value.map { it?.toString() ?: error("$key contains null") }
}
private fun objectList(args: Map<*, *>, key: String): List<Map<*, *>> {
    val value = args[key] as? Iterable<*> ?: error("$key is required")
    return value.map { it as? Map<*, *> ?: error("$key contains non-object item") }
}
private fun optionalStringSet(args: Map<*, *>, key: String): Set<String> {
    val value = args[key] as? Iterable<*> ?: return emptySet()
    return value.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }.toSet()
}
private fun stringListMap(args: Map<*, *>, key: String): Map<String, List<String>> {
    val value = args[key] as? Map<*, *> ?: return emptyMap()
    return value.mapNotNull { (rawKey, rawValue) ->
        val k = rawKey?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val list = when (rawValue) {
            is Iterable<*> -> rawValue.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }
            is String -> listOf(rawValue).filter { it.isNotBlank() }
            else -> emptyList()
        }
        k to list
    }.toMap()
}

private fun sourceResolveOptions(args: Map<*, *>): SourceResolveOptions {
    val roots = buildList {
        (args["projectRoot"] as? String)?.takeIf { it.isNotBlank() }?.let { add(it) }
        addAll(optionalStringList(args, "projectRoots"))
        addAll(optionalStringList(args, "sourceRoots"))
    }.distinct()
    return SourceResolveOptions(
        className = str(args, "className"),
        roots = roots,
        sourceSets = optionalStringSet(args, "sourceSets"),
        includeGenerated = bool(args, "includeGenerated", false),
        maxResults = int(args, "maxResults", 50).coerceIn(1, 200)
    )
}

private fun expandPath(path: String): File {
    val expanded = if (path == "~" || path.startsWith("~/")) {
        System.getProperty("user.home") + path.removePrefix("~")
    } else {
        path
    }
    return File(expanded).safeCanonical()
}

private fun String.quoteForError(): String = "\"" + replace("\"", "\\\"") + "\""

private fun File.safeCanonical(): File = runCatching { canonicalFile }.getOrDefault(absoluteFile)

private fun relativePath(base: File, file: File): String =
    runCatching { file.safeCanonical().relativeTo(base.safeCanonical()).path }
        .getOrDefault(file.absolutePath)
        .replace(File.separatorChar, '/')

private fun isGeneratedPath(file: File): Boolean =
    file.absolutePath.replace(File.separatorChar, '/').contains("/build/generated/")

private fun sourceSetKind(sourceSet: String): String = when {
    sourceSet.equals("main", true) -> "main"
    sourceSet.contains("common", true) -> "common"
    sourceSet.contains("android", true) -> "android"
    sourceSet.contains("jvm", true) -> "jvm"
    sourceSet.contains("ios", true) -> "ios"
    sourceSet.contains("test", true) -> "test"
    sourceSet.contains("debug", true) -> "debug"
    sourceSet.contains("release", true) -> "release"
    else -> "custom"
}

private fun renderOptions(args: Map<*, *>): RenderOptions {
    val projection = args["projection"] as? Map<*, *> ?: emptyMap<String, Any?>()
    fun intOption(key: String, default: Int): Int =
        (args[key] as? Number)?.toInt()
            ?: args[key]?.toString()?.toIntOrNull()
            ?: (projection[key] as? Number)?.toInt()
            ?: projection[key]?.toString()?.toIntOrNull()
            ?: default
    fun boolOption(key: String, default: Boolean): Boolean =
        args[key] as? Boolean
            ?: args[key]?.toString()?.toBooleanStrictOrNull()
            ?: projection[key] as? Boolean
            ?: projection[key]?.toString()?.toBooleanStrictOrNull()
            ?: default
    fun strOption(key: String): String? =
        (args[key] as? String)?.takeIf { it.isNotBlank() }
            ?: (projection[key] as? String)?.takeIf { it.isNotBlank() }
    fun setOption(vararg keys: String): Set<String> =
        keys.flatMap { key -> optionalStringSet(args, key) + optionalStringSet(projection, key) }.toSet()

    return RenderOptions(
        maxDepth = intOption("maxDepth", 1).coerceIn(0, 8),
        maxFields = intOption("maxFields", 20).coerceIn(0, 500),
        maxArrayItems = (args["maxArrayItems"] as? Number)?.toInt()
            ?: args["maxArrayItems"]?.toString()?.toIntOrNull()
            ?: (projection["maxArrayItems"] as? Number)?.toInt()
            ?: projection["maxArrayItems"]?.toString()?.toIntOrNull()
            ?: (projection["maxItems"] as? Number)?.toInt()
            ?: projection["maxItems"]?.toString()?.toIntOrNull()
            ?: 20,
        maxStringLength = intOption("maxStringLength", 1000).coerceIn(32, 100000),
        includeFields = setOption("includeFields", "fields"),
        excludeFields = setOption("excludeFields"),
        includeTypes = setOption("includeTypes", "types"),
        excludeTypes = setOption("excludeTypes"),
        artifactThresholdBytes = intOption("artifactThresholdBytes", 256 * 1024).coerceIn(4096, 20 * 1024 * 1024),
        outputDir = strOption("outputDir"),
        forceArtifact = boolOption("forceArtifact", false)
    ).let { it.copy(maxArrayItems = it.maxArrayItems.coerceIn(0, 1000)) }
}

private fun variableResolveOptions(args: Map<*, *>): VariableResolveOptions {
    val projection = args["projection"] as? Map<*, *> ?: emptyMap<String, Any?>()
    fun boolOption(key: String, default: Boolean): Boolean =
        args[key] as? Boolean
            ?: args[key]?.toString()?.toBooleanStrictOrNull()
            ?: projection[key] as? Boolean
            ?: projection[key]?.toString()?.toBooleanStrictOrNull()
            ?: default
    fun intOption(key: String, default: Int): Int =
        (args[key] as? Number)?.toInt()
            ?: args[key]?.toString()?.toIntOrNull()
            ?: (projection[key] as? Number)?.toInt()
            ?: projection[key]?.toString()?.toIntOrNull()
            ?: default

    return VariableResolveOptions(
        autoResolveFrame = boolOption("autoResolveFrame", false),
        frameSearchLimit = intOption("frameSearchLimit", 20).coerceIn(1, 100),
        pathAliases = stringListMap(args, "pathAliases") + stringListMap(projection, "pathAliases")
    )
}

private object Json {
    fun parse(text: String): Any? = Parser(text).parseValue()

    fun stringify(value: Any?): String = when (value) {
        null -> "null"
        is String -> "\"" + value.flatMap { escape(it).asIterable() }.joinToString("") + "\""
        is Number, is Boolean -> value.toString()
        is Map<*, *> -> value.entries.joinToString(prefix = "{", postfix = "}") { stringify(it.key.toString()) + ":" + stringify(it.value) }
        is Iterable<*> -> value.joinToString(prefix = "[", postfix = "]") { stringify(it) }
        is Array<*> -> value.asIterable().joinToString(prefix = "[", postfix = "]") { stringify(it) }
        else -> stringify(value.toString())
    }

    private fun escape(c: Char): String = when (c) {
        '\\' -> "\\\\"
        '"' -> "\\\""
        '\n' -> "\\n"
        '\r' -> "\\r"
        '\t' -> "\\t"
        else -> if (c.code < 32) "\\u%04x".format(c.code) else c.toString()
    }

    private class Parser(private val s: String) {
        private var i = 0
        fun parseValue(): Any? {
            ws()
            return when (peek()) {
                '"' -> parseString()
                '{' -> parseObject()
                '[' -> parseArray()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            eat('{')
            val map = linkedMapOf<String, Any?>()
            ws()
            if (peek() == '}') { i++; return map }
            while (true) {
                val key = parseString()
                ws(); eat(':')
                map[key] = parseValue()
                ws()
                if (peek() == '}') { i++; return map }
                eat(',')
            }
        }

        private fun parseArray(): List<Any?> {
            eat('[')
            val list = mutableListOf<Any?>()
            ws()
            if (peek() == ']') { i++; return list }
            while (true) {
                list.add(parseValue())
                ws()
                if (peek() == ']') { i++; return list }
                eat(',')
            }
        }

        private fun parseString(): String {
            eat('"')
            val out = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                if (c == '"') break
                if (c == '\\') {
                    val e = s[i++]
                    out.append(when (e) {
                        '"', '\\', '/' -> e
                        'b' -> '\b'
                        'f' -> '\u000C'
                        'n' -> '\n'
                        'r' -> '\r'
                        't' -> '\t'
                        'u' -> s.substring(i, i + 4).toInt(16).toChar().also { i += 4 }
                        else -> e
                    })
                } else out.append(c)
            }
            return out.toString()
        }

        private fun parseNumber(): Number {
            val start = i
            while (i < s.length && s[i] !in listOf(',', '}', ']', ' ', '\n', '\r', '\t')) i++
            val raw = s.substring(start, i)
            return if (raw.contains(".") || raw.contains("e", true)) raw.toDouble() else raw.toLong()
        }

        private fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        private fun peek(): Char = s.getOrElse(i) { 0.toChar() }
        private fun eat(c: Char) { ws(); if (peek() != c) error("expected '$c' at $i"); i++ }
        private fun expect(token: String) { if (!s.startsWith(token, i)) error("expected $token at $i"); i += token.length }
    }
}
