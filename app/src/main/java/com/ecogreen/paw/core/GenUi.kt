package com.ecogreen.paw.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * PAW Adaptive Generative Interface Engine (AGIE, v1.7.0).
 *
 * Primary protocol: OpenUI Lang (thesysdev/openui, MIT) — line-based
 * assignments, `root` entry point, forward references, positional args:
 *   root = Stack([title, chart])
 *   title = Heading("Packages by city")
 *   chart = BarChart("Packages", ["A","B"], [10, 20])
 * PAW implements its own parser/validator/renderer in Kotlin/Compose; no
 * browser or React runtime. The model may only compose registered
 * components (allowlist = trust boundary, same principle as A2UI catalogs).
 * Generated definitions are data, never code: actions are typed strings
 * dispatched through a permission-controlled allowlist in the ViewModel.
 *
 * A2UI (Google, Apache-2.0, v1.0 Nov 2026) is supported as a secondary
 * export/import adapter: flat component list with IDs + createSurface /
 * updateComponents messages, mapped onto the same native renderer.
 */

sealed interface UiValue {
    data class Str(val v: String) : UiValue
    data class Num(val v: Double) : UiValue
    data class Bool(val v: Boolean) : UiValue
    data class Arr(val v: List<UiValue>) : UiValue
    data class Ref(val name: String) : UiValue
    data class Call(val component: String, val args: List<UiValue>) : UiValue
}

data class ComponentSpec(
    val name: String, val signature: String, val description: String,
    val minArgs: Int, val maxArgs: Int
)

object ComponentRegistry {
    val specs = listOf(
        ComponentSpec("Stack", "Stack(children[])", "Vertical layout", 1, 1),
        ComponentSpec("Row", "Row(children[])", "Horizontal layout", 1, 1),
        ComponentSpec("Card", "Card(title, children[])", "Titled panel", 2, 2),
        ComponentSpec("Section", "Section(title, children[])", "Expandable titled section", 2, 2),
        ComponentSpec("Heading", "Heading(text)", "Large heading", 1, 1),
        ComponentSpec("Text", "Text(text)", "Body text", 1, 1),
        ComponentSpec("Metric", "Metric(label, value, unit?)", "Big number stat", 2, 3),
        ComponentSpec("Tag", "Tag(label)", "Small pill label", 1, 1),
        ComponentSpec("Status", "Status(label, state)", "state: ok|warn|error|info", 2, 2),
        ComponentSpec("Button", "Button(label, action)", "action: toast:msg | ask_agent:prompt | teach_skill:directive | open_tab:chat|models|agents|forge|hardware|knowledge|developer|studio", 2, 2),
        ComponentSpec("Toggle", "Toggle(label, on)", "Switch with local state", 2, 2),
        ComponentSpec("Slider", "Slider(label, value, min, max)", "Slider with local state", 4, 4),
        ComponentSpec("Input", "Input(label, placeholder)", "Text field with local state", 2, 2),
        ComponentSpec("Progress", "Progress(label, fraction)", "fraction 0..1", 2, 2),
        ComponentSpec("Table", "Table(headers[], rows[][])", "Data table", 2, 2),
        ComponentSpec("BarChart", "BarChart(title, labels[], values[])", "Bar chart", 3, 3),
        ComponentSpec("ListItem", "ListItem(title, subtitle)", "List row", 2, 2),
        ComponentSpec("Divider", "Divider()", "Horizontal rule", 0, 0),
        ComponentSpec("Spacer", "Spacer(heightDp)", "Vertical space", 1, 1),
        ComponentSpec("HardwareCard", "HardwareCard()", "Live device hardware summary", 0, 0),
        ComponentSpec("KnowledgeCard", "KnowledgeCard()", "Live KB + skills summary", 0, 0),
        ComponentSpec("ModelCard", "ModelCard()", "Live loaded-model summary", 0, 0)
    )
    val byName = specs.associateBy { it.name }

    fun promptCatalog(): String = specs.joinToString("\n") { "${it.signature} — ${it.description}" }
}

data class UiProgram(
    val assignments: Map<String, UiValue>,
    val errors: List<String>
) {
    val root: UiValue? get() = assignments["root"]
    fun resolve(v: UiValue, depth: Int = 0): UiValue? {
        if (depth > 16) return null
        return when (v) {
            is UiValue.Ref -> assignments[v.name]?.let { resolve(it, depth + 1) }
            else -> v
        }
    }
}

object OpenUiParser {
    const val MAX_NODES = 200
    const val MAX_STRING = 2000

    /** Tolerant streaming parse: incomplete trailing lines are ignored,
     *  prose/code fences stripped, valid prefix renders progressively. */
    fun parse(source: String): UiProgram {
        val assignments = LinkedHashMap<String, UiValue>()
        val errors = mutableListOf<String>()
        var nodes = 0
        source.lineSequence().forEach { raw ->
            val line = raw.trim().trim('`').trim()
            if (line.isEmpty() || line.startsWith("//") || line.startsWith("#")) return@forEach
            val eq = findTopLevelEquals(line)
            if (eq < 0) return@forEach // prose / partial line: skip, streaming-safe
            val name = line.substring(0, eq).trim().removePrefix("$")
            if (!name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) return@forEach
            val exprText = line.substring(eq + 1).trim()
            val parser = ExprParser(exprText)
            val value = runCatching { parser.parseValue() }.getOrNull()
            if (value == null || !parser.atEnd()) {
                if (exprText.count { it == '(' } <= exprText.count { it == ')' })
                    errors += "Unparseable: ${line.take(80)}"
                return@forEach // likely incomplete streamed line
            }
            nodes += countNodes(value)
            if (nodes > MAX_NODES) { errors += "Node limit $MAX_NODES exceeded"; return@forEach }
            assignments[name] = value
        }
        // Validation against registry allowlist
        assignments.values.forEach { validate(it, errors) }
        if ("root" !in assignments && assignments.isNotEmpty())
            errors += "Missing root assignment"
        return UiProgram(assignments, errors.distinct().take(12))
    }

    private fun countNodes(v: UiValue): Int = when (v) {
        is UiValue.Call -> 1 + v.args.sumOf { countNodes(it) }
        is UiValue.Arr -> v.v.sumOf { countNodes(it) }
        else -> 0
    }

    private fun validate(v: UiValue, errors: MutableList<String>) {
        when (v) {
            is UiValue.Call -> {
                val spec = ComponentRegistry.byName[v.component]
                if (spec == null) errors += "Unregistered component: ${v.component}"
                else if (v.args.size !in spec.minArgs..spec.maxArgs)
                    errors += "${v.component} takes ${spec.minArgs}..${spec.maxArgs} args, got ${v.args.size}"
                v.args.forEach { validate(it, errors) }
            }
            is UiValue.Arr -> v.v.forEach { validate(it, errors) }
            is UiValue.Str -> if (v.v.length > MAX_STRING) errors += "String too long"
            else -> {}
        }
    }

    private fun findTopLevelEquals(line: String): Int {
        var depth = 0; var inStr = false; var esc = false
        for (i in line.indices) {
            val c = line[i]
            if (esc) { esc = false; continue }
            if (c == '\\') { esc = true; continue }
            if (c == '"') inStr = !inStr
            if (inStr) continue
            when (c) {
                '(', '[' -> depth++
                ')', ']' -> depth--
                '=' -> if (depth == 0) return i
            }
        }
        return -1
    }

    private class ExprParser(private val s: String) {
        private var pos = 0
        fun atEnd(): Boolean { skip(); return pos >= s.length }
        private fun skip() { while (pos < s.length && s[pos] == ' ') pos++ }
        private fun peek(): Char? { skip(); return s.getOrNull(pos) }

        fun parseValue(): UiValue {
            val c = peek() ?: throw IllegalArgumentException("empty")
            return when {
                c == '"' -> UiValue.Str(parseString())
                c == '[' -> parseArray()
                c == '-' || c.isDigit() -> parseNumber()
                c.isLetter() || c == '_' -> {
                    val ident = parseIdent()
                    when {
                        ident == "true" -> UiValue.Bool(true)
                        ident == "false" -> UiValue.Bool(false)
                        peek() == '(' -> {
                            pos++ // (
                            val args = mutableListOf<UiValue>()
                            if (peek() != ')') {
                                while (true) {
                                    args += parseValue()
                                    if (peek() == ',') { pos++; continue }
                                    break
                                }
                            }
                            require(peek() == ')') { "missing )" }; pos++
                            UiValue.Call(ident, args)
                        }
                        else -> UiValue.Ref(ident)
                    }
                }
                else -> throw IllegalArgumentException("unexpected $c")
            }
        }
        private fun parseString(): String {
            require(s[pos] == '"'); pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> if (pos < s.length) {
                        when (val e = s[pos++]) {
                            'n' -> sb.append('\n'); 't' -> sb.append('\t')
                            '"' -> sb.append('"'); '\\' -> sb.append('\\')
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("unterminated string")
        }
        private fun parseArray(): UiValue {
            require(s[pos] == '['); pos++
            val items = mutableListOf<UiValue>()
            if (peek() != ']') {
                while (true) {
                    items += parseValue()
                    if (peek() == ',') { pos++; continue }
                    break
                }
            }
            require(peek() == ']') { "missing ]" }; pos++
            return UiValue.Arr(items)
        }
        private fun parseNumber(): UiValue {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            return UiValue.Num(s.substring(start, pos).toDouble())
        }
        private fun parseIdent(): String {
            val start = pos
            while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '_')) pos++
            require(pos > start) { "expected identifier" }
            return s.substring(start, pos)
        }
    }

    fun systemPrompt(): String = """
        You generate native Android interfaces in OpenUI Lang for PAW.
        Output ONLY OpenUI Lang: one assignment per line, root first, no markdown, no prose.
        root = Stack([child1, child2])
        child1 = Heading("Title")
        Forward references are allowed. Positional arguments only.
        Use ONLY these registered components:
        ${ComponentRegistry.promptCatalog()}
        Rules: max 40 components, short strings, realistic data, no invented live values
        (use HardwareCard/KnowledgeCard/ModelCard for live data). Buttons use allowlisted
        actions only. Example:
        root = Stack([h, m, chart, btn])
        h = Heading("Hempcrete curing")
        m = Metric("Moisture", 12, "%")
        chart = BarChart("Strength by day", ["7","14","28"], [2.1, 3.4, 5.0])
        btn = Button("Teach PAW more", "teach_skill:Master hempcrete curing chemistry")
    """.trimIndent()
}

data class Workspace(
    val id: String = newId(),
    var title: String,
    var source: String,               // OpenUI Lang definition (data, not code)
    val createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("title", title); put("source", source)
        put("createdAt", createdAt); put("updatedAt", updatedAt); put("version", 1)
    }
    companion object {
        fun fromJson(o: JSONObject) = Workspace(
            o.optString("id", newId()), o.optString("title", "Workspace"),
            o.optString("source"), o.optLong("createdAt"), o.optLong("updatedAt"))
    }
}

/** A2UI adapter: export a workspace as A2UI-style messages (flat list,
 *  IDs, root) and import the basic subset back to OpenUI Lang. */
object A2UiAdapter {
    fun export(workspace: Workspace): String {
        val program = OpenUiParser.parse(workspace.source)
        val components = JSONArray()
        var counter = 0
        fun emit(v: UiValue, forcedId: String? = null): String {
            val resolved = program.resolve(v) ?: return "missing"
            val id = forcedId ?: "c${counter++}"
            when (resolved) {
                is UiValue.Call -> {
                    val obj = JSONObject().put("id", id).put("component", resolved.component)
                    val props = JSONObject()
                    resolved.args.forEachIndexed { i, arg ->
                        val r = program.resolve(arg)
                        when (r) {
                            is UiValue.Arr -> {
                                val ids = JSONArray()
                                r.v.forEach { child ->
                                    val cr = program.resolve(child)
                                    if (cr is UiValue.Call) ids.put(emit(child))
                                    else ids.put(valueJson(cr))
                                }
                                props.put("arg$i", ids)
                            }
                            is UiValue.Call -> props.put("arg$i", emit(arg))
                            else -> props.put("arg$i", valueJson(r))
                        }
                    }
                    obj.put("props", props)
                    components.put(obj)
                }
                else -> components.put(JSONObject().put("id", id)
                    .put("component", "Text").put("props", JSONObject().put("arg0", valueJson(resolved))))
            }
            return id
        }
        program.root?.let { emit(it, "root") }
        return JSONArray()
            .put(JSONObject().put("createSurface", JSONObject()
                .put("surfaceId", workspace.id)
                .put("catalogId", "https://paw.local/catalogs/agie/v1")))
            .put(JSONObject().put("updateComponents", JSONObject()
                .put("surfaceId", workspace.id).put("components", components)))
            .toString(2)
    }

    private fun valueJson(v: UiValue?): Any = when (v) {
        is UiValue.Str -> v.v
        is UiValue.Num -> v.v
        is UiValue.Bool -> v.v
        else -> v?.toString() ?: ""
    }
}
