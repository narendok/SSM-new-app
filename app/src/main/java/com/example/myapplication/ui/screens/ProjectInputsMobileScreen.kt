package com.example.myapplication.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.myapplication.BuildConfig
import com.example.myapplication.data.model.SharedAccess
import com.example.myapplication.ui.viewmodel.MainViewModel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import java.io.File

private data class PendingSorFile(val name: String, val mimeType: String, val bytes: ByteArray)

/** Mobile editor for the authenticated shared project-input sheets used by Web. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectInputsMobileScreen(
    viewModel: MainViewModel,
    sharedSnapshot: JsonObject?,
    onBack: () -> Unit,
    initialProjectId: String? = null,
    initialProjectReference: String? = null
) {
    val context = LocalContext.current
    val sheetSnapshot by viewModel.projectInputs.collectAsState()
    val busy by viewModel.projectInputsBusy.collectAsState()
    val error by viewModel.projectInputsError.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val sources = remember(sharedSnapshot) {
        SharedAccess.rows(sharedSnapshot, "records").filter {
            SharedAccess.text(it, "record_type") in setOf("Enquiry", "Opportunity", "Project")
        }.sortedBy { SharedAccess.text(it, "reference").ifBlank { SharedAccess.text(it, "title") } }
    }
    val template = remember(context) {
        runCatching {
            Json.parseToJsonElement(context.assets.open("project-input-template.json").bufferedReader().use { it.readText() })
                .jsonArray.mapNotNull { it as? JsonObject }
        }.getOrDefault(emptyList())
    }
    val sheets = (sheetSnapshot?.get("sheets") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    var selectedSourceId by remember { mutableStateOf("") }
    var sourceMenuExpanded by remember { mutableStateOf(false) }
    var drafts by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var ocrSuggestions by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var message by remember { mutableStateOf("") }
    var isScanning by remember { mutableStateOf(false) }
    var pendingSorFile by remember { mutableStateOf<PendingSorFile?>(null) }
    var sourceAttached by remember { mutableStateOf(false) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }
    val selectedSource = sources.firstOrNull { SharedAccess.text(it, "id") == selectedSourceId }
    val sheet = sheets.firstOrNull {
        SharedAccess.text(it, "source_record_id") == selectedSourceId || SharedAccess.text(it, "project_record_id") == selectedSourceId
    }
    val values = sheet?.get("parameter_values") as? JsonObject

    LaunchedEffect(sources, initialProjectId, initialProjectReference) {
        if (selectedSourceId.isBlank()) {
            val projectKeys = setOfNotNull(initialProjectId, initialProjectReference).filter(String::isNotBlank).toSet()
            if (projectKeys.isNotEmpty()) {
                val linkedSalesRecord = sources.firstOrNull { source ->
                    SharedAccess.text(source, "record_type") in setOf("Enquiry", "Opportunity") &&
                        requirementSourceProjectKeys(source).any { it in projectKeys }
                }
                val projectRecord = sources.firstOrNull { source ->
                    SharedAccess.text(source, "record_type") == "Project" &&
                        (SharedAccess.text(source, "id") == initialProjectId ||
                            SharedAccess.text(source, "reference") == initialProjectReference)
                }
                selectedSourceId = SharedAccess.text(linkedSalesRecord ?: projectRecord ?: JsonObject(emptyMap()), "id")
            }
        }
    }

    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) coroutineScope.launch {
            isScanning = true
            sourceAttached = false
            pendingSorFile = runCatching {
                val resolver = context.contentResolver
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: "customer-sor"
                val mime = resolver.getType(uri) ?: "application/octet-stream"
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: error("File could not be opened")
                require(bytes.isNotEmpty() && bytes.size <= 25 * 1024 * 1024) { "SOR file must be between 1 byte and 25 MB." }
                PendingSorFile(name, mime, bytes)
            }.getOrNull()
            message = "Scanning on this device. The selected file is not sent to an OCR service."
            runCatching {
                val file = pendingSorFile
                val extension = file?.name?.substringAfterLast('.', "")?.lowercase().orEmpty()
                val visual = file?.mimeType == "application/pdf" || file?.mimeType?.startsWith("image/") == true || extension in setOf("pdf", "png", "jpg", "jpeg", "webp", "bmp", "tif", "tiff", "heic")
                if (visual) recognizeRecordSource(context, uri)
                else file?.let { extractStructuredRecordSource(it.name, it.mimeType, it.bytes) }.orEmpty()
            }
                .onSuccess { text ->
                    val suggestions = mapRequirementSuggestions(text, template)
                    ocrSuggestions = suggestions
                    message = if (suggestions.isEmpty()) {
                        "Text was read, but no requirement labels matched confidently. Add values manually."
                    } else "${suggestions.size} suggestions found. Review and save them individually."
                }
                .onFailure { message = "Could not read the selected file: ${it.message ?: "unsupported or unreadable format"}" }
            isScanning = false
        }
    }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    val cameraPicker = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val uri = pendingCameraUri
        val file = pendingCameraFile
        pendingCameraUri = null
        pendingCameraFile = null
        if (captured && uri != null && file != null) coroutineScope.launch {
            isScanning = true
            sourceAttached = false
            runCatching {
                require(file.length() in 1..(25L * 1024L * 1024L)) { "Captured SOR image must be under 25 MB." }
                pendingSorFile = PendingSorFile(file.name, "image/jpeg", file.readBytes())
                val text = recognizeRecordSource(context, uri)
                val suggestions = mapRequirementSuggestions(text, template)
                ocrSuggestions = suggestions
                message = if (suggestions.isEmpty()) "Photo captured. No requirement labels matched confidently; enter values manually."
                    else suggestions.size.toString() + " suggestions found. Review each before saving."
            }.onFailure { message = "Camera image could not be read: " + (it.message ?: "unknown error") }
            file.delete()
            isScanning = false
        } else file?.delete()
    }

    LaunchedEffect(Unit) { viewModel.refreshProjectInputs() }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Project Requirements") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { IconButton(onClick = { viewModel.refreshProjectInputs() }) { Icon(Icons.Default.Refresh, "Refresh") } },
        )
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 14.dp)) {
            Text("Shared with Web · Enquiry, Opportunity and Project", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            ExposedDropdownMenuBox(expanded = sourceMenuExpanded, onExpandedChange = { sourceMenuExpanded = it }) {
                val selectedLabel = selectedSource?.let {
                    val reference = SharedAccess.text(it, "reference").ifBlank { SharedAccess.text(it, "title") }
                    "${SharedAccess.text(it, "record_type")} · $reference"
                }.orEmpty()
                OutlinedTextField(
                    value = selectedLabel,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Linked sales / project record") },
                    placeholder = { Text("Choose an existing record") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(sourceMenuExpanded) },
                    modifier = Modifier.menuAnchor().fillMaxWidth(),
                )
                ExposedDropdownMenu(expanded = sourceMenuExpanded, onDismissRequest = { sourceMenuExpanded = false }) {
                    sources.forEach { source ->
                        val sourceId = SharedAccess.text(source, "id")
                        val label = SharedAccess.text(source, "reference").ifBlank { SharedAccess.text(source, "title") }
                        DropdownMenuItem(
                            text = { Text("${SharedAccess.text(source, "record_type")} · $label") },
                            onClick = { selectedSourceId = sourceId; drafts = emptyMap(); ocrSuggestions = emptyMap(); sourceMenuExpanded = false },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (selectedSource != null && sheet == null) {
                Button(enabled = !busy, onClick = {
                    viewModel.mutateProjectInput("create", buildJsonObject {
                        put("sourceId", selectedSourceId)
                        put("scope", "Client")
                    }) { result -> result.onSuccess { message = "Shared draft created for this record." } }
                }, modifier = Modifier.fillMaxWidth()) { Text("Create Requirement Draft") }
                Text("Creates an unapproved draft attached to this record. It does not lock the baseline.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (sheet != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        runCatching {
                            val directory = File(context.cacheDir, "sor-captures").apply { mkdirs() }
                            val file = File(directory, "SOR-" + System.currentTimeMillis() + ".jpg")
                            file.createNewFile()
                            pendingCameraFile = file
                            pendingCameraUri = FileProvider.getUriForFile(context, BuildConfig.APPLICATION_ID + ".provider", file)
                            cameraPicker.launch(pendingCameraUri!!)
                        }.onFailure { message = "Camera could not be opened: " + (it.message ?: "unavailable") }
                    }, enabled = !busy && !isScanning, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.DocumentScanner, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Camera")
                    }
                    OutlinedButton(onClick = { sourcePicker.launch(arrayOf("application/pdf", "image/*", "text/plain", "text/csv", "application/json", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) }, enabled = !busy && !isScanning, modifier = Modifier.weight(1f)) {
                        Text(if (isScanning) "Reading…" else "Choose SOR")
                    }
                }
                Text("OCR and text extraction run on-device. Suggestions require your review before saving.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
                pendingSorFile?.let { file ->
                    val sourceFields = selectedSource?.get("fields") as? JsonObject ?: JsonObject(emptyMap())
                    val rawProject = (sourceFields["projectId"] ?: sourceFields["project_id"] ?: selectedSource?.get("project_id"))?.jsonPrimitive?.contentOrNull.orEmpty()
                    val linkedProjectId = if (SharedAccess.text(selectedSource ?: JsonObject(emptyMap()), "record_type") == "Project") selectedSourceId
                        else sources.firstOrNull { SharedAccess.text(it, "record_type") == "Project" &&
                            (SharedAccess.text(it, "id") == rawProject || SharedAccess.text(it, "reference") == rawProject) }
                            ?.let { SharedAccess.text(it, "id") }
                    val membership = sharedSnapshot?.get("membership") as? JsonObject
                    val departmentId = SharedAccess.text(selectedSource ?: JsonObject(emptyMap()), "department_id")
                        .ifBlank { SharedAccess.text(membership ?: JsonObject(emptyMap()), "department_id") }
                    Text("Source file: " + file.name, style = MaterialTheme.typography.labelMedium)
                    Button(enabled = !busy && !isScanning && !sourceAttached && selectedSource != null && departmentId.isNotBlank(), onClick = {
                        coroutineScope.launch {
                            isScanning = true
                            runCatching {
                                viewModel.attachSorOriginalToRecord(
                                    recordId = selectedSourceId,
                                    projectId = linkedProjectId,
                                    departmentId = departmentId,
                                    sourceTitle = SharedAccess.text(selectedSource ?: JsonObject(emptyMap()), "title"),
                                    originalName = file.name,
                                    contentType = file.mimeType,
                                    bytes = file.bytes
                                )
                            }.onSuccess { sourceAttached = true; message = "Original uploaded privately and linked to the selected record." }
                                .onFailure { message = "Private original upload failed: " + (it.message ?: "unknown error") }
                            isScanning = false
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(if (sourceAttached) "Original attached" else "Attach original to selected record") }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(template, key = { it["id"]?.jsonPrimitive?.contentOrNull.orEmpty() }) { field ->
                        val id = field["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val label = field["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val hint = field["hint"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val saved = values?.get(id) as? JsonObject
                        val savedInput = saved?.get("input")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val value = drafts[id] ?: ocrSuggestions[id] ?: savedInput
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                if (hint.isNotBlank()) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                OutlinedTextField(
                                    value = value,
                                    onValueChange = { drafts = drafts + (id to it) },
                                    label = { Text("Customer requirement") },
                                    modifier = Modifier.fillMaxWidth(),
                                    maxLines = 3,
                                )
                                if (id in ocrSuggestions && id !in drafts) Text("OCR suggestion · review before saving", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(enabled = !busy && value.isNotBlank() && value != savedInput, onClick = {
                                        val currentSheet = sheet
                                        val row = saved
                                        viewModel.mutateProjectInput("input", buildJsonObject {
                                            put("sheetId", SharedAccess.text(currentSheet, "id"))
                                            put("expectedVersion", currentSheet["version"]?.jsonPrimitive?.intOrNull ?: 1)
                                            put("parameterId", id)
                                            put("input", value.trim())
                                            put("source", if (id in ocrSuggestions) "On-device SOR OCR · reviewed by user" else "User entered")
                                            put("finalValue", row?.get("finalValue")?.jsonPrimitive?.contentOrNull.orEmpty())
                                            put("required", row?.get("required")?.jsonPrimitive?.booleanOrNull ?: true)
                                            put("exclusionReason", row?.get("exclusionReason")?.jsonPrimitive?.contentOrNull.orEmpty())
                                        }) { result -> result.onSuccess {
                                            drafts = drafts - id
                                            ocrSuggestions = ocrSuggestions - id
                                            message = "$label saved to the shared draft."
                                        } }
                                    }) { Text("Save") }
                                }
                            }
                        }
                    }
                }
            } else if (selectedSource == null) {
                Spacer(Modifier.height(14.dp))
                Text("Select an existing Enquiry, Opportunity or Project to open its shared requirement sheet.")
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!error.isNullOrBlank()) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
            if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
        }
    }
}

private fun requirementSourceProjectKeys(record: JsonObject): Set<String> {
    val fields = record["fields"] as? JsonObject
    val keys = listOf("project_id", "projectId", "project_code", "projectCode", "project_reference", "projectReference", "project_ref")
    return keys.mapNotNull { key ->
        (record[key] ?: fields?.get(key))?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
    }.toSet()
}

private fun mapRequirementSuggestions(text: String, template: List<JsonObject>): Map<String, String> {
    val suggestions = linkedMapOf<String, String>()
    parseRecordSourcePairs(text).forEach { pair ->
        val match = template.firstOrNull { field ->
            val id = field["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val label = field["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
            (requirementAliases[id].orEmpty() + listOf(id, label)).any { normalizeLabel(it) == pair.id }
        }
        match?.get("id")?.jsonPrimitive?.contentOrNull?.let { suggestions[it] = pair.value }
    }
    return suggestions
}

private fun normalizeLabel(value: String): String = value.lowercase().filter(Char::isLetterOrDigit)

private val requirementAliases = mapOf(
    "system_voltage" to listOf("voltage", "supply voltage", "nominal voltage", "voltage system"),
    "operating_range" to listOf("operating voltage range", "input voltage range", "voltage range"),
    "cellular" to listOf("cellular network", "network", "4g", "lte", "2g"),
    "region" to listOf("country", "market", "usage region", "deployment region"),
    "sim" to listOf("sim", "sim type", "esim"),
    "gnss" to listOf("gps", "gnss", "navigation", "satellite"),
    "can" to listOf("can", "can lines", "can bus", "can ports"),
    "ip" to listOf("ip rating", "ingress protection", "ip protection"),
    "dimensions" to listOf("dimensions", "size", "length width height"),
    "temperature" to listOf("temperature", "operating temperature", "temperature range"),
    "quantity" to listOf("quantity", "volume", "annual volume", "production quantity"),
)
