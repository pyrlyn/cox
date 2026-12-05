package cox.pluginapi

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The archive generated `plugin.schema.json` and `plugin-abi.schema.json` from its Rust types and failed a test when
 * either file went stale. There is no schema generator here, so the same drift is caught from the other side: every
 * type, field, requiredness, wire name and number width the vendored schemas describe must be what the Kotlin
 * serializers' descriptors say, and the other way round. The opt-in is for `PolymorphicKind`, which is how a tagged
 * union's variants are found.
 */
@OptIn(ExperimentalSerializationApi::class)
class SchemaDriftTest {
    private fun schema(name: String): JsonObject =
        Json.parseToJsonElement(PluginSchemaData.files.getValue(name)).jsonObject

    private val manifest = schema("plugin.schema.json")
    private val abi = schema("plugin-abi.schema.json")

    // The ABI schema has one `$defs` entry per payload; these three are not a struct or a plain tagged union, and
    // are held to the schema one by one below.
    private val custom = setOf("ModelCall", "DecideOut", "Widget")

    private val manifestTypes: Map<String, KSerializer<*>> =
        mapOf(
            "Surface" to Surface.serializer(),
            "Limits" to Limits.serializer(),
            "Capabilities" to Capabilities.serializer(),
            "ModelTier" to ModelTier.serializer(),
            "FsCaps" to FsCaps.serializer(),
            "UiCaps" to UiCaps.serializer(),
            "TerminalCaps" to TerminalCaps.serializer(),
            "DesktopCaps" to DesktopCaps.serializer(),
            "IdeCaps" to IdeCaps.serializer(),
            "BufferAccess" to BufferAccess.serializer(),
            "GitAccess" to GitAccess.serializer(),
            "ProviderDecl" to ProviderDecl.serializer(),
            "ProviderApi" to ProviderApi.serializer(),
            "ProviderAuth" to ProviderAuth.serializer(),
            "ModelDecl" to ModelDecl.serializer(),
            "PriceDecl" to PriceDecl.serializer(),
            "McpDecl" to McpDecl.serializer(),
            "LanguageServerDecl" to LanguageServerDecl.serializer(),
            "DebugAdapterDecl" to DebugAdapterDecl.serializer(),
            "ExternalAgentDecl" to ExternalAgentDecl.serializer(),
            "AgentMode" to AgentMode.serializer(),
            "CloudAgentDecl" to CloudAgentDecl.serializer(),
            "CloudBackend" to CloudBackend.serializer(),
            "AgentDecl" to AgentDecl.serializer(),
            "SkillDecl" to SkillDecl.serializer(),
        )

    private val abiTypes: Map<String, KSerializer<*>> =
        mapOf(
            "InitIn" to InitIn.serializer(),
            "SessionInfo" to SessionInfo.serializer(),
            "Surface" to Surface.serializer(),
            "InitOut" to InitOut.serializer(),
            "CommandDecl" to CommandDecl.serializer(),
            "KeyDecl" to KeyDecl.serializer(),
            "Slot" to Slot.serializer(),
            "DesktopOut" to DesktopOut.serializer(),
            "TabDecl" to TabDecl.serializer(),
            "ActionDecl" to ActionDecl.serializer(),
            "CanvasDecl" to CanvasDecl.serializer(),
            "EventBatch" to EventBatch.serializer(),
            "Effects" to Effects.serializer(),
            "PluginNotice" to PluginNotice.serializer(),
            "NoticeLevel" to NoticeLevel.serializer(),
            "HookCall" to HookCall.serializer(),
            "ToolCallIn" to ToolCallIn.serializer(),
            "CommandIn" to CommandIn.serializer(),
            "CommandOut" to CommandOut.serializer(),
            "RenderIn" to RenderIn.serializer(),
            "RenderItemIn" to RenderItemIn.serializer(),
            "ProviderCall" to ProviderCall.serializer(),
            "ModelTier" to ModelTier.serializer(),
            "OwnProvider" to OwnProvider.serializer(),
            "HttpReq" to HttpReq.serializer(),
            "HttpResp" to HttpResp.serializer(),
            "Question" to Question.serializer(),
            "DecidePoint" to DecidePoint.serializer(),
            "QuestionItem" to QuestionItem.serializer(),
            "Advice" to Advice.serializer(),
            "Answer" to Answer.serializer(),
            "DecideResume" to DecideResume.serializer(),
            "AbiError" to AbiError.serializer(),
            "Span" to Span.serializer(),
            "StyleToken" to StyleToken.serializer(),
            "DesktopNotice" to DesktopNotice.serializer(),
            "NoticeAction" to NoticeAction.serializer(),
            "CanvasIn" to CanvasIn.serializer(),
            "CanvasOut" to CanvasOut.serializer(),
            "Frame" to Frame.serializer(),
            "CanvasSelect" to CanvasSelect.serializer(),
            "CanvasAttach" to CanvasAttach.serializer(),
        )

    private fun defs(root: JsonObject) = root.getValue("\$defs").jsonObject

    private fun strings(element: JsonElement?): List<String> =
        element?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()

    private fun describe(problems: List<String>) = problems.joinToString("\n")

    @Test
    fun everyTypeTheSchemasDescribeExistsHereAndNoneIsMissingFromThem() {
        assertEquals(defs(manifest).keys, manifestTypes.keys, "plugin.schema.json")
        assertEquals(defs(abi).keys, abiTypes.keys + custom, "plugin-abi.schema.json")
    }

    @Test
    fun theManifestTypesMatchTheManifestSchema() {
        val problems = mutableListOf<String>()
        val defs = defs(manifest)
        problems += checkDef("PluginManifest", manifest, PluginManifest.serializer().descriptor, defs)
        for ((name, serializer) in manifestTypes) {
            problems += checkDef(name, defs.getValue(name).jsonObject, serializer.descriptor, defs)
        }
        assertTrue(problems.isEmpty(), describe(problems))
    }

    @Test
    fun theAbiTypesMatchTheAbiSchema() {
        val problems = mutableListOf<String>()
        val defs = defs(abi)
        for ((name, serializer) in abiTypes) {
            problems += checkDef(name, defs.getValue(name).jsonObject, serializer.descriptor, defs)
        }
        assertTrue(problems.isEmpty(), describe(problems))
    }

    @Test
    fun theManifestSchemaDeniesUnknownKeysAtEveryLevelAsTheDecoderDoes() {
        val loose =
            listOf("PluginManifest" to manifest) +
                defs(manifest).filter { it.value.jsonObject.containsKey("properties") }.map {
                    it.key to
                        it.value.jsonObject
                }
        for ((name, def) in loose) {
            assertEquals(JsonPrimitive(false), def["additionalProperties"], name)
        }
        // And the other way round: no ABI payload may deny them, since an older peer must ignore a newer field.
        for ((name, def) in defs(abi)) {
            if (name != "Widget") assertEquals(null, def.jsonObject["additionalProperties"], name)
        }
    }

    @Test
    fun theSchemaDefaultsAreTheDefaultsOfTheKotlinTypes() {
        val encode = Json { encodeDefaults = true }
        val manifestProps = manifest.getValue("properties").jsonObject
        assertEquals(
            manifestProps.getValue("limits").jsonObject["default"],
            encode.encodeToJsonElement(Limits.serializer(), Limits()),
        )
        assertEquals(
            manifestProps.getValue("capabilities").jsonObject["default"],
            encode.encodeToJsonElement(Capabilities.serializer(), Capabilities()),
        )
        val desktop =
            defs(abi)
                .getValue("InitOut")
                .jsonObject
                .getValue("properties")
                .jsonObject
                .getValue("desktop")
        assertEquals(desktop.jsonObject["default"], encode.encodeToJsonElement(DesktopOut.serializer(), DesktopOut()))
        val gauge =
            widgetPayloads()
                .getValue("gauge")
                .jsonObject
                .getValue("properties")
                .jsonObject
                .getValue("label")
        assertEquals(
            gauge.jsonObject["default"],
            encode.encodeToJsonElement(Span.serializer(), Widget.Gauge(0.0).label),
        )
    }

    /** `{"widget": <payload schema>}` for each of the tree's variants. */
    private fun widgetPayloads(): Map<String, JsonElement> =
        defs(abi).getValue("Widget").jsonObject.getValue("oneOf").jsonArray.associate { variant ->
            val properties = variant.jsonObject.getValue("properties").jsonObject
            assertEquals(1, properties.size, "a widget is an object with one key")
            assertEquals(strings(variant.jsonObject["required"]), properties.keys.toList())
            properties.entries.single().toPair()
        }

    @Test
    fun theWidgetTreeMatchesTheSchema() {
        val payloads = widgetPayloads()
        val defs = defs(abi)
        val structs =
            mapOf(
                "list" to Widget.SelectList.serializer().descriptor,
                "table" to Widget.Table.serializer().descriptor,
                "gauge" to Widget.Gauge.serializer().descriptor,
                "stack" to Widget.Stack.serializer().descriptor,
                "image" to Widget.Image.serializer().descriptor,
                "block" to Widget.Block.serializer().descriptor,
            )
        // `text` and `key_value` are an array and an array of pairs, not structs; their shape is the round-trip tests'.
        assertEquals(structs.keys + setOf("text", "key_value"), payloads.keys)
        val problems =
            structs.flatMap { (tag, descriptor) ->
                checkDef("Widget.$tag", payloads.getValue(tag).jsonObject, descriptor, defs)
            }
        assertTrue(problems.isEmpty(), describe(problems))
        assertEquals(
            "array",
            payloads
                .getValue("text")
                .jsonObject["type"]
                ?.jsonPrimitive
                ?.content,
        )
        assertEquals(
            2,
            payloads
                .getValue(
                    "key_value",
                ).jsonObject
                .getValue("items")
                .jsonObject
                .getValue("minItems")
                .jsonPrimitive.content
                .toInt(),
        )
    }

    @Test
    fun theModelCallAndTheDecideOutMatchTheSchema() {
        val defs = defs(abi)
        val call = defs.getValue("ModelCall").jsonObject
        assertEquals(listOf("request"), strings(call["required"]))
        assertEquals(setOf("request"), call.getValue("properties").jsonObject.keys)
        val targets = call.getValue("anyOf").jsonArray.map { it.jsonObject }
        val problems =
            checkDef("CallTarget.Tier", targets[0], CallTarget.Tier.serializer().descriptor, defs) +
                checkDef("CallTarget.Own", targets[1], CallTarget.Own.serializer().descriptor, defs)
        assertEquals(2, targets.size)
        val out =
            defs
                .getValue("DecideOut")
                .jsonObject
                .getValue("anyOf")
                .jsonArray
                .map { it.jsonObject }
        val more =
            checkDef("DecideOut.Call", out[0], DecideOut.Call.serializer().descriptor, defs) +
                checkValue("DecideOut.Reply", out[1], Advice.serializer().nullable.descriptor, defs)
        assertEquals(2, out.size)
        assertTrue((problems + more).isEmpty(), describe(problems + more))
    }

    // What follows reads a schema node and a descriptor side by side and returns what differs.

    private fun checkDef(
        path: String,
        def: JsonObject,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> =
        when {
            def.containsKey("anyOf") -> {
                emptyList()
            }

            def["oneOf"]?.jsonArray?.all { it.jsonObject["const"] != null } == true -> {
                checkEnum(
                    path,
                    strings(JsonArray(def.getValue("oneOf").jsonArray.map { it.jsonObject.getValue("const") })),
                    descriptor,
                )
            }

            def.containsKey("enum") -> {
                checkEnum(path, strings(def["enum"]), descriptor)
            }

            // The externally tagged widget tree is the one union without a `kind`; it has its own test.
            def.containsKey("oneOf") && !isKindUnion(def) -> {
                emptyList()
            }

            def.containsKey("oneOf") -> {
                checkTagged(path, def.getValue("oneOf").jsonArray, descriptor, defs)
            }

            def.containsKey("properties") -> {
                checkStruct(path, def, descriptor, defs)
            }

            else -> {
                listOf("$path: a schema form this test does not know: ${def.keys}")
            }
        }

    private fun isKindUnion(def: JsonObject) =
        def.getValue("oneOf").jsonArray.all { it.jsonObject["properties"]?.jsonObject?.containsKey("kind") == true }

    // Types that contain themselves (an answer holds answers) are checked once, where they are first met.
    private val inProgress = mutableSetOf<String>()

    private fun checkRef(
        path: String,
        name: String,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> =
        if (inProgress.add(name)) {
            try {
                checkDef(path, defs.getValue(name).jsonObject, descriptor, defs)
            } finally {
                inProgress.remove(name)
            }
        } else {
            emptyList()
        }

    private fun checkEnum(
        path: String,
        wanted: List<String>,
        descriptor: SerialDescriptor,
    ): List<String> {
        val names = (0 until descriptor.elementsCount).map(descriptor::getElementName)
        return when {
            descriptor.kind != SerialKind.ENUM -> listOf("$path: the schema has an enum, Kotlin has ${descriptor.kind}")
            names != wanted -> listOf("$path: values $wanted in the schema, $names in Kotlin")
            else -> emptyList()
        }
    }

    private fun checkStruct(
        path: String,
        def: JsonObject,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> {
        val properties = def.getValue("properties").jsonObject
        val required = strings(def["required"]).toSet()
        return checkFields(path, properties, required, descriptor, defs)
    }

    private fun checkFields(
        path: String,
        properties: JsonObject,
        required: Set<String>,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> {
        if (descriptor.kind != StructureKind.CLASS && descriptor.kind != StructureKind.OBJECT) {
            return listOf("$path: the schema has an object, Kotlin has ${descriptor.kind}")
        }
        val names = (0 until descriptor.elementsCount).map(descriptor::getElementName)
        val kotlinRequired = names.filterIndexed { index, _ -> !descriptor.isElementOptional(index) }.toSet()
        val problems = mutableListOf<String>()
        if (names.toSet() !=
            properties.keys
        ) {
            problems += "$path: fields ${properties.keys} in the schema, $names in Kotlin"
        }
        if (kotlinRequired != required) problems += "$path: required $required in the schema, $kotlinRequired in Kotlin"
        for ((index, name) in names.withIndex()) {
            properties[name]?.let {
                problems +=
                    checkValue("$path.$name", it.jsonObject, descriptor.getElementDescriptor(index), defs)
            }
        }
        return problems
    }

    private fun kindOf(variant: JsonElement): String =
        variant.jsonObject
            .getValue("properties")
            .jsonObject
            .getValue("kind")
            .jsonObject
            .getValue("const")
            .jsonPrimitive.content

    private fun checkTagged(
        path: String,
        variants: JsonArray,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> {
        val subs = descriptor.getElementDescriptor(1)
        val names = (0 until subs.elementsCount).map(subs::getElementName)
        val tags = variants.map(::kindOf)
        return when {
            descriptor.kind != PolymorphicKind.SEALED -> {
                listOf("$path: the schema has a tagged union, Kotlin has ${descriptor.kind}")
            }

            tags.toSet() != names.toSet() -> {
                listOf("$path: kinds $tags in the schema, $names in Kotlin")
            }

            else -> {
                variants.flatMap { variant ->
                    val tag = kindOf(variant)
                    checkVariant("$path/$tag", variant.jsonObject, subs.getElementDescriptor(names.indexOf(tag)), defs)
                }
            }
        }
    }

    private fun checkVariant(
        path: String,
        body: JsonObject,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> {
        // A newtype variant carries its struct's fields beside the tag, so the schema names them by reference.
        val referenced =
            body["\$ref"]
                ?.jsonPrimitive
                ?.content
                ?.removePrefix("#/\$defs/")
                ?.let { defs.getValue(it).jsonObject }
        val properties =
            (referenced?.get("properties")?.jsonObject ?: JsonObject(emptyMap())) +
                (body["properties"]?.jsonObject ?: JsonObject(emptyMap()))
        val required = strings(referenced?.get("required")).toSet() + strings(body["required"])
        return checkFields(path, JsonObject(properties - "kind"), required - "kind", descriptor, defs)
    }

    /** One field's schema against its descriptor: the type, the number width and whether null is allowed. */
    private fun checkValue(
        path: String,
        schema: JsonObject,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> {
        val (inner, nullable) = withoutNull(schema)
        val typed = listOf("type", "\$ref", "anyOf", "oneOf").any { inner.containsKey(it) }
        val problems = mutableListOf<String>()
        if (!typed) {
            // A cox_protocol value carried unchanged: an arbitrary JSON tree here.
            if (descriptor.serialName.removeSuffix("?") != JsonElement.serializer().descriptor.serialName) {
                problems += "$path: an untyped value in the schema, ${descriptor.serialName} in Kotlin"
            }
            return problems
        }
        if (nullable !=
            descriptor.isNullable
        ) {
            problems +=
                "$path: nullable is $nullable in the schema, ${descriptor.isNullable} in Kotlin"
        }
        return problems + checkShape(path, inner, descriptor, defs)
    }

    private fun checkShape(
        path: String,
        schema: JsonObject,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> {
        val name = descriptor.serialName.removeSuffix("?")
        val type = schema["type"]?.jsonPrimitive?.content
        return when {
            schema.containsKey("\$ref") -> {
                checkRef(
                    path,
                    schema
                        .getValue("\$ref")
                        .jsonPrimitive.content
                        .removePrefix("#/\$defs/"),
                    descriptor,
                    defs,
                )
            }

            type == "string" -> {
                expectName(path, "kotlin.String", name)
            }

            type == "boolean" -> {
                expectName(path, "kotlin.Boolean", name)
            }

            type == "number" -> {
                expectName(path, NUMBERS.getValue(schema["format"]?.jsonPrimitive?.content ?: "double"), name)
            }

            type == "integer" -> {
                expectName(
                    path,
                    NUMBERS[schema["format"]?.jsonPrimitive?.content] ?: "an integer width this test knows",
                    name,
                )
            }

            type == "array" -> {
                checkArray(path, schema, descriptor, defs)
            }

            type == "object" -> {
                checkMap(path, schema, descriptor, defs)
            }

            else -> {
                listOf("$path: a schema type this test does not know: ${schema.keys}")
            }
        }
    }

    private fun checkArray(
        path: String,
        schema: JsonObject,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> {
        val items = schema["items"]?.jsonObject
        return when {
            descriptor.kind != StructureKind.LIST -> {
                listOf(
                    "$path: an array in the schema, ${descriptor.kind} in Kotlin",
                )
            }

            items == null -> {
                emptyList()
            }

            else -> {
                checkValue("$path[]", items, descriptor.getElementDescriptor(0), defs)
            }
        }
    }

    private fun checkMap(
        path: String,
        schema: JsonObject,
        descriptor: SerialDescriptor,
        defs: JsonObject,
    ): List<String> {
        val values = schema["additionalProperties"]?.jsonObject
        return when {
            values == null -> listOf("$path: an object with no value type")
            descriptor.kind != StructureKind.MAP -> listOf("$path: a map in the schema, ${descriptor.kind} in Kotlin")
            else -> checkValue("$path{}", values, descriptor.getElementDescriptor(1), defs)
        }
    }

    private fun expectName(
        path: String,
        wanted: String,
        found: String,
    ) = if (wanted == found) emptyList() else listOf("$path: $wanted in the schema, $found in Kotlin")

    /** The schema node with null taken out of it, and whether null was allowed. */
    private fun withoutNull(schema: JsonObject): Pair<JsonObject, Boolean> {
        val type = schema["type"]
        if (type is JsonArray) {
            val rest = type.map { it.jsonPrimitive.content }.filter { it != "null" }
            return JsonObject(schema + ("type" to JsonPrimitive(rest.single()))) to (rest.size != type.size)
        }
        val alternatives = schema["anyOf"]?.jsonArray?.map { it.jsonObject }
        val nulls = alternatives?.count { it["type"]?.jsonPrimitive?.contentOrNull == "null" } ?: 0
        return if (alternatives != null && nulls > 0) {
            alternatives.single { it["type"]?.jsonPrimitive?.contentOrNull != "null" } to true
        } else {
            schema to false
        }
    }

    private companion object {
        val NUMBERS =
            mapOf(
                "uint16" to "kotlin.UShort",
                "uint32" to "kotlin.UInt",
                "uint64" to "kotlin.ULong",
                // `usize`, which a 64-bit host makes the same as `u64`.
                "uint" to "kotlin.ULong",
                "double" to "kotlin.Double",
            )
    }
}
