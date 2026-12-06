package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.model.SharedAccess
import com.example.myapplication.ui.viewmodel.MainViewModel
import kotlinx.serialization.json.*

private data class MobileBomLine(val partId: String = "", val quantity: String = "1", val unit: String = "pcs", val requirementId: String = "", val requirementLabel: String = "", val requirementValue: String = "")
private data class MobileBomRequirement(val id: String, val label: String, val value: String)

/** Authenticated mobile BOM editor backed by the shared workspace and server release gates. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedProjectBomMobileScreen(viewModel: MainViewModel, sharedSnapshot: JsonObject?, selectedProjectFilter: String, onOpenApprovals: () -> Unit) {
    val context = LocalContext.current
    val inventory by viewModel.sharedInventorySnapshot.collectAsState()
    val inventoryBusy by viewModel.sharedInventoryBusy.collectAsState()
    val inventoryError by viewModel.sharedInventoryError.collectAsState()
    val sharedBusy by viewModel.sharedBusy.collectAsState()
    val sharedError by viewModel.sharedError.collectAsState()
    val inputSnapshot by viewModel.projectInputs.collectAsState()
    val membership = sharedSnapshot?.get("membership") as? JsonObject
    val role = membership?.let { SharedAccess.text(it, "role") }.orEmpty()
    val deptCode = membership?.let { SharedAccess.text(it, "department_code") }.orEmpty().uppercase()
    val departments = SharedAccess.departments(sharedSnapshot)
    val departmentId = departments.firstOrNull { SharedAccess.text(it, "code").equals(deptCode, true) }?.let { SharedAccess.text(it, "id") }
        ?: departments.firstOrNull { SharedAccess.text(it, "code").equals("EHW", true) }?.let { SharedAccess.text(it, "id") }.orEmpty()
    val purDepartmentId = departments.firstOrNull { SharedAccess.text(it, "code").equals("PUR", true) }?.let { SharedAccess.text(it, "id") }.orEmpty()
    val canBuild = role == "admin" || (role == "department_lead" && deptCode in setOf("EHW", "MECH", "EMF"))
    val canCost = role == "admin" || deptCode == "PUR"
    val records = SharedAccess.rows(sharedSnapshot, "records")
    val projects = records.filter { SharedAccess.text(it, "record_type") == "Project" }
    var projectId by remember(selectedProjectFilter, projects) {
        mutableStateOf(projects.firstOrNull { SharedAccess.text(it, "id") == selectedProjectFilter || SharedAccess.text(it, "reference") == selectedProjectFilter }?.let { SharedAccess.text(it, "id") }.orEmpty())
    }
    val project = projects.firstOrNull { SharedAccess.text(it, "id") == projectId }
    val approvedSheet = (inputSnapshot?.get("sheets") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        .filter { SharedAccess.text(it, "status") == "Approved" && SharedAccess.text(it, "project_record_id") == projectId }
        .maxByOrNull { it["version"]?.jsonPrimitive?.intOrNull ?: 0 }
    val requirementTemplates = remember(context, approvedSheet) {
        val bundled = runCatching { context.assets.open("project-input-template.json").bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonArray } }.getOrDefault(JsonArray(emptyList()))
        (bundled + ((approvedSheet?.get("custom_parameters") as? JsonArray) ?: JsonArray(emptyList())))
            .mapNotNull { it as? JsonObject }.associateBy { SharedAccess.text(it, "id") }
    }
    val keyPartRequirements = remember(approvedSheet, requirementTemplates) {
        val values = approvedSheet?.get("parameter_values") as? JsonObject ?: JsonObject(emptyMap())
        values.entries.mapNotNull { (id, raw) ->
            val response = raw as? JsonObject ?: return@mapNotNull null
            val finalValue = SharedAccess.text(response, "finalValue").trim()
            val definition = requirementTemplates[id] ?: return@mapNotNull null
            val consumers = (definition["consumers"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
            val applicable = SharedAccess.text(definition, "lead") == "EHW" || "EHW" in consumers || "PUR" in consumers
            if (finalValue.isBlank() || response["required"]?.jsonPrimitive?.booleanOrNull == false || !applicable) null
            else MobileBomRequirement(id, SharedAccess.text(definition, "label").ifBlank { id }, finalValue)
        }
    }
    val projectRefs = setOf(projectId, project?.let { SharedAccess.text(it, "reference") }.orEmpty())
    val boms = records.filter { row ->
        if (!SharedAccess.text(row, "record_type").equals("BOM", true)) false else {
            val fields = row["fields"] as? JsonObject ?: JsonObject(emptyMap())
            SharedAccess.text(row, "project_id") in projectRefs || listOf("projectId", "project_id", "project").any { fields[it]?.jsonPrimitive?.contentOrNull in projectRefs }
        }
    }
    var selectedBomId by remember(projectId) { mutableStateOf("") }
    val activeBom = boms.firstOrNull { SharedAccess.text(it, "id") == selectedBomId }
    var title by remember(selectedBomId, projectId) { mutableStateOf(activeBom?.let { SharedAccess.text(it, "title") }.orEmpty().ifBlank { project?.let { SharedAccess.text(it, "title") + " · Tentative BOM" }.orEmpty() }) }
    var lines by remember(selectedBomId, projectId) {
        val saved = (activeBom?.get("fields") as? JsonObject)?.get("inventoryLines") as? JsonArray
        mutableStateOf(saved?.mapNotNull { raw -> (raw as? JsonObject)?.let { MobileBomLine(it["partId"]?.jsonPrimitive?.contentOrNull.orEmpty(), it["quantityPerUnit"]?.jsonPrimitive?.contentOrNull ?: "1", it["unit"]?.jsonPrimitive?.contentOrNull ?: "pcs", it["requirementId"]?.jsonPrimitive?.contentOrNull.orEmpty(), it["requirementLabel"]?.jsonPrimitive?.contentOrNull.orEmpty(), it["requirementValue"]?.jsonPrimitive?.contentOrNull.orEmpty()) } }?.ifEmpty { null } ?: listOf(MobileBomLine()))
    }
    var projectExpanded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var partTitle by remember { mutableStateOf("") }
    var partMpn by remember { mutableStateOf("") }
    var partCategory by remember { mutableStateOf("") }
    val parts = records.filter { row ->
        val fields = row["fields"] as? JsonObject ?: JsonObject(emptyMap())
        SharedAccess.text(row, "record_type") == "Part" && (SharedAccess.text(row, "status").lowercase() in setOf("approved", "released") || SharedAccess.text(fields, "release_status").equals("Released", true))
    }
    val stock = (inventory?.get("items") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.associateBy { SharedAccess.text(it, "id") }
    LaunchedEffect(Unit) { viewModel.refreshSharedInventory(); viewModel.refreshProjectInputs() }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Text("Project Bill of Materials", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("Shared records · Inventory parts · Purchasing review · gated release", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        ExposedDropdownMenuBox(expanded = projectExpanded, onExpandedChange = { projectExpanded = it }) {
            OutlinedTextField(value = project?.let { SharedAccess.text(it, "reference") + " · " + SharedAccess.text(it, "title") }.orEmpty(), onValueChange = {}, readOnly = true,
                label = { Text("Project") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(projectExpanded) }, modifier = Modifier.menuAnchor().fillMaxWidth())
            ExposedDropdownMenu(expanded = projectExpanded, onDismissRequest = { projectExpanded = false }) {
                projects.forEach { row -> DropdownMenuItem(text = { Text(SharedAccess.text(row, "reference") + " · " + SharedAccess.text(row, "title")) }, onClick = { projectId = SharedAccess.text(row, "id"); selectedBomId = ""; projectExpanded = false }) }
            }
        }
        if (project == null) { Text("Choose a project to load its shared BOM.", modifier = Modifier.padding(top = 12.dp)); return@Column }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { selectedBomId = ""; title = SharedAccess.text(project, "title") + " · Tentative BOM"; lines = listOf(MobileBomLine()); error = ""; notice = "" }) { Text("New BOM") }
            TextButton(onClick = { viewModel.refreshSharedInventory(); viewModel.refreshProjectInputs() }) { Text("Refresh shared data") }
            if (inventoryBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        Text(if (approvedSheet == null) "No approved requirement baseline linked; tentative BOM can still be entered manually." else "Approved requirements baseline linked · Rev " + SharedAccess.text(approvedSheet, "revision") + " · version " + SharedAccess.text(approvedSheet, "version"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 18.dp)) {
            item { Text("Saved BOM revisions · " + boms.size, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
            if (approvedSheet != null) item {
                Card { Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Key-part selection from locked requirements · ${keyPartRequirements.size}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("Choose an approved Inventory part for each applicable EHW/PUR requirement. Compatibility is not inferred; confirm the part and quantity before saving.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (keyPartRequirements.isEmpty()) Text("No applicable final EHW/PUR values in this approved baseline.", style = MaterialTheme.typography.bodySmall)
                    keyPartRequirements.forEach { requirement ->
                        var chosen by remember(approvedSheet["id"], requirement.id) { mutableStateOf("") }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(requirement.label + " · " + requirement.value, style = MaterialTheme.typography.bodySmall)
                            SearchableInventoryPartPicker(parts = parts, stock = stock, selectedId = chosen, placeholder = "Search key part in Inventory", onSelect = { chosen = it })
                            OutlinedButton(enabled = chosen.isNotBlank() && lines.none { it.partId == chosen }, onClick = {
                                val partUnit = stock[chosen]?.let { SharedAccess.text(it, "unit") }.orEmpty().ifBlank { "pcs" }
                                lines = lines.filter { it.partId.isNotBlank() } + MobileBomLine(chosen, unit = partUnit, requirementId = requirement.id, requirementLabel = requirement.label, requirementValue = requirement.value)
                                notice = "Selected part linked to ${requirement.label}; confirm quantity and fit before saving."
                            }) { Text("Add linked part") }
                        }
                    }
                } }
            }
            items(boms, key = { SharedAccess.text(it, "id") }) { bom ->
                OutlinedButton(onClick = {
                    selectedBomId = SharedAccess.text(bom, "id"); title = SharedAccess.text(bom, "title")
                    val saved = ((bom["fields"] as? JsonObject)?.get("inventoryLines") as? JsonArray).orEmpty()
                    lines = saved.mapNotNull { raw -> (raw as? JsonObject)?.let { MobileBomLine(it["partId"]?.jsonPrimitive?.contentOrNull.orEmpty(), it["quantityPerUnit"]?.jsonPrimitive?.contentOrNull ?: "1", it["unit"]?.jsonPrimitive?.contentOrNull ?: "pcs", it["requirementId"]?.jsonPrimitive?.contentOrNull.orEmpty(), it["requirementLabel"]?.jsonPrimitive?.contentOrNull.orEmpty(), it["requirementValue"]?.jsonPrimitive?.contentOrNull.orEmpty()) } }.ifEmpty { listOf(MobileBomLine()) }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(SharedAccess.text(bom, "reference") + " · " + SharedAccess.text(bom, "status") + " · Rev " + SharedAccess.text(bom["fields"] as? JsonObject ?: JsonObject(emptyMap()), "revision").ifBlank { "01" })
                }
            }
            item {
                OutlinedTextField(title, { title = it }, label = { Text("BOM title") }, modifier = Modifier.fillMaxWidth())
                Text(if (activeBom == null) "Tentative BOM from shared Inventory. New parts stay non-selectable until Purchasing approval." else "Editing shared revision · " + SharedAccess.text(activeBom, "status"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(lines.indices.toList(), key = { "line-" + it }) { index ->
                val line = lines[index]
                Card { Column(Modifier.fillMaxWidth().padding(9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SearchableInventoryPartPicker(parts = parts, stock = stock, selectedId = line.partId, placeholder = "Search approved Inventory part", onSelect = { partId ->
                        lines = lines.toMutableList().also { it[index] = line.copy(partId = partId, unit = stock[partId]?.let { SharedAccess.text(it, "unit") }.orEmpty().ifBlank { line.unit }) }
                    })
                    if (line.requirementLabel.isNotBlank()) Text("Requirement link: ${line.requirementLabel} · ${line.requirementValue}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(line.quantity, { v -> lines = lines.toMutableList().also { it[index] = line.copy(quantity = v) } }, label = { Text("Qty / unit") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(line.unit, { v -> lines = lines.toMutableList().also { it[index] = line.copy(unit = v) } }, label = { Text("Unit") }, modifier = Modifier.weight(1f), singleLine = true)
                        TextButton(enabled = lines.size > 1, onClick = { lines = lines.toMutableList().also { it.removeAt(index) } }) { Text("Remove") }
                    }
                } }
            }
            item { OutlinedButton(onClick = { lines = lines + MobileBomLine() }, modifier = Modifier.fillMaxWidth()) { Text("Add Inventory part") } }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = canBuild && !sharedBusy && title.isNotBlank() && lines.isNotEmpty() && lines.all { it.partId.isNotBlank() && (it.quantity.toDoubleOrNull() ?: 0.0) > 0 }, onClick = {
                        val fields = buildJsonObject {
                            put("revision", activeBom?.let { SharedAccess.text(it["fields"] as? JsonObject ?: JsonObject(emptyMap()), "revision") }.orEmpty().ifBlank { "01" })
                            put("projectId", projectId); put("project_id", projectId); put("bomLifecycleState", "tentative"); put("stage", "tentative")
                            if (approvedSheet != null) {
                                put("customerRequirementSheetId", SharedAccess.text(approvedSheet, "id"))
                                put("customerRequirementSourceRecordId", SharedAccess.text(approvedSheet, "source_record_id"))
                                put("customerRequirementRevision", approvedSheet["revision"]?.jsonPrimitive?.intOrNull ?: 1)
                                put("customerRequirementVersion", approvedSheet["version"]?.jsonPrimitive?.intOrNull ?: 1)
                                put("customerRequirementApprovedAt", SharedAccess.text(approvedSheet, "updated_at"))
                            }
                            put("inventoryLines", JsonArray(lines.map { line -> buildJsonObject {
                                put("partId", line.partId); put("quantityPerUnit", line.quantity.toDouble()); put("unit", line.unit.ifBlank { "pcs" })
                                if (line.requirementId.isNotBlank()) { put("requirementId", line.requirementId); put("requirementLabel", line.requirementLabel); put("requirementValue", line.requirementValue) }
                            } }))
                        }
                        val payload = buildJsonObject {
                            put("title", title.trim()); put("record_type", "BOM")
                            if (activeBom == null) {
                                val base = SharedAccess.text(project, "reference").uppercase().removePrefix("HLPL-")
                                put("reference", "HLPL-" + base + "-EHW-BOM-" + System.currentTimeMillis().toString().takeLast(6))
                                put("department_id", departmentId); put("project_id", projectId); put("notes", "Tentative BOM; shared Inventory lines only; not released."); put("fields", fields)
                            } else {
                                put("record_id", SharedAccess.text(activeBom, "id")); put("expected_updated_at", SharedAccess.text(activeBom, "updated_at")); put("fields", fields); put("notes", "Tentative project BOM updated from Android.")
                            }
                        }
                        viewModel.mutateSharedWorkspaceWithReceipt(if (activeBom == null) "create_record" else "update_record", payload) { result ->
                            result.onSuccess { receipt -> selectedBomId = receipt["id"]?.jsonPrimitive?.contentOrNull.orEmpty(); notice = "Tentative BOM saved to the shared project."; error = "" }
                                .onFailure { error = it.message ?: "Shared BOM save failed." }
                        }
                    }) { Text(if (activeBom == null) "Save tentative BOM" else "Save tentative revision") }
                    if (activeBom != null && SharedAccess.text(activeBom, "status").equals("approved", true) && SharedAccess.text(activeBom["fields"] as? JsonObject ?: JsonObject(emptyMap()), "bomLifecycleState") != "released") {
                        OutlinedButton(enabled = !inventoryBusy, onClick = { viewModel.releaseSharedProjectBom(SharedAccess.text(activeBom, "id"), SharedAccess.text(activeBom, "updated_at")) { result ->
                            result.onSuccess { notice = "Server accepted the BOM release."; error = "" }.onFailure { error = it.message ?: "Purchasing/project release gate blocked this BOM." }
                        } }) { Text("Release BOM") }
                    }
                    if (activeBom != null && canBuild && purDepartmentId.isNotBlank() && SharedAccess.text(activeBom, "status").equals("draft", true)) {
                        OutlinedButton(enabled = !sharedBusy, onClick = {
                            val approvalPayload = buildJsonObject {
                                put("record_id", SharedAccess.text(activeBom, "id"))
                                put("reviewer_department_id", purDepartmentId)
                            }
                            viewModel.mutateSharedWorkspaceWithReceipt("request_approval", approvalPayload) { result ->
                                result.onSuccess { notice = "BOM submitted to Purchasing approval."; error = "" }
                                    .onFailure { error = it.message ?: "Purchasing review request failed." }
                            }
                        }) { Text("Submit to Purchasing") }
                    }
                }
                if (activeBom != null && SharedAccess.text(activeBom, "status").equals("in_review", true)) OutlinedButton(onClick = onOpenApprovals) { Text("Open Purchasing approval") }
            }
            if (canBuild && purDepartmentId.isNotBlank()) item {
                HorizontalDivider()
                Text("Request a new part", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("New parts are sent for Purchasing review and stay out of BOM selection until approved.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(partTitle, { partTitle = it }, label = { Text("Part name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(partMpn, { partMpn = it }, label = { Text("MPN") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(partCategory, { partCategory = it }, label = { Text("Category") }, modifier = Modifier.fillMaxWidth())
                Button(enabled = !sharedBusy && partTitle.isNotBlank() && partMpn.isNotBlank() && partCategory.isNotBlank(), onClick = {
                    val fields = buildJsonObject { put("revision", "01"); put("mpn", partMpn.trim()); put("category", partCategory.trim()); put("unit", "pcs"); put("release_status", "Engineering_Only"); put("procurementReviewStatus", "pending"); put("costingStatus", "pending"); put("projectId", projectId) }
                    val base = SharedAccess.text(project, "reference").uppercase().removePrefix("HLPL-")
                    val payload = buildJsonObject { put("title", partTitle.trim()); put("reference", "HLPL-" + base + "-PART-" + System.currentTimeMillis().toString().takeLast(6)); put("record_type", "Part"); put("department_id", departmentId); put("project_id", projectId); put("notes", "New project part request for Purchasing review and costing."); put("fields", fields) }
                    viewModel.mutateSharedWorkspaceWithReceipt("create_record", payload) { created ->
                        created.onSuccess { receipt ->
                            val request = buildJsonObject { put("record_id", receipt["id"]?.jsonPrimitive?.contentOrNull.orEmpty()); put("reviewer_department_id", purDepartmentId) }
                            viewModel.mutateSharedWorkspaceWithReceipt("request_approval", request) { approval ->
                                approval.onSuccess { notice = "Part request sent to Purchasing approval."; partTitle = ""; partMpn = ""; partCategory = "" }
                                    .onFailure { error = "Part request saved, but approval could not be opened: " + (it.message ?: "request failed") }
                            }
                        }.onFailure { error = it.message ?: "Part request failed." }
                    }
                }) { Text("Send part to Purchasing") }
            }
            if (canCost) {
                val queue = records.filter { row -> SharedAccess.text(row, "record_type") == "Part" && SharedAccess.text(row, "status").equals("in_review", true) && SharedAccess.text(row["fields"] as? JsonObject ?: JsonObject(emptyMap()), "procurementReviewStatus") == "pending" }
                item { Text("Purchasing costing queue · " + queue.size, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                items(queue, key = { "cost-" + SharedAccess.text(it, "id") }) { part ->
                    var cost by remember(part) { mutableStateOf(SharedAccess.text(part["fields"] as? JsonObject ?: JsonObject(emptyMap()), "unitCost")) }
                    var weeks by remember(part) { mutableStateOf(SharedAccess.text(part["fields"] as? JsonObject ?: JsonObject(emptyMap()), "leadTimeWeeks")) }
                    Card { Column(Modifier.fillMaxWidth().padding(9.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(SharedAccess.text(part, "reference") + " · " + SharedAccess.text(part, "title"), fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(cost, { cost = it }, label = { Text("Unit cost") }, modifier = Modifier.weight(1f), singleLine = true)
                            OutlinedTextField(weeks, { weeks = it }, label = { Text("Lead time weeks") }, modifier = Modifier.weight(1f), singleLine = true)
                        }
                        Button(enabled = !inventoryBusy && (cost.toDoubleOrNull() ?: 0.0) > 0 && (weeks.toDoubleOrNull() ?: -1.0) >= 0, onClick = {
                            viewModel.updateSharedPartCosting(SharedAccess.text(part, "id"), SharedAccess.text(part, "updated_at"), cost.toDoubleOrNull() ?: 0.0, "INR", weeks.toDoubleOrNull() ?: 0.0, null) { result ->
                                result.onSuccess { notice = "Costing saved. Open Approvals for the Purchasing decision."; error = "" }.onFailure { error = it.message ?: "Costing save failed." }
                            }
                        }) { Text("Save costing") }
                    } }
                }
                item { OutlinedButton(onClick = onOpenApprovals) { Text("Open Purchasing approvals") } }
            }
            val visibleError = error.ifBlank { sharedError.orEmpty() }.ifBlank { inventoryError.orEmpty() }
            if (visibleError.isNotBlank()) item { Text(visibleError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (notice.isNotBlank()) item { Text(notice, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
            if (inventoryBusy || sharedBusy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchableInventoryPartPicker(
    parts: List<JsonObject>,
    stock: Map<String, JsonObject>,
    selectedId: String,
    placeholder: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val selected = parts.firstOrNull { SharedAccess.text(it, "id") == selectedId }
    val selectedLabel = selected?.let {
        listOf(SharedAccess.text(it, "reference"), SharedAccess.text(it, "title"), SharedAccess.text(it["fields"] as? JsonObject ?: JsonObject(emptyMap()), "mpn"))
            .filter(String::isNotBlank).joinToString(" · ") + (stock[selectedId]?.let { item -> " · Available ${SharedAccess.text(item, "available")} ${SharedAccess.text(item, "unit")}" } ?: "")
    }.orEmpty()
    val filtered = parts.filter { part ->
        val fields = part["fields"] as? JsonObject ?: JsonObject(emptyMap())
        listOf(SharedAccess.text(part, "reference"), SharedAccess.text(part, "title"), SharedAccess.text(fields, "mpn"), SharedAccess.text(fields, "manufacturer"))
            .any { it.contains(query.trim(), ignoreCase = true) }
    }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = if (expanded) query else selectedLabel,
            onValueChange = { query = it; expanded = true },
            label = { Text(placeholder) },
            placeholder = { Text(placeholder) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth(),
            singleLine = true,
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false; query = "" }) {
            filtered.forEach { part ->
                val id = SharedAccess.text(part, "id")
                val fields = part["fields"] as? JsonObject ?: JsonObject(emptyMap())
                val label = listOf(SharedAccess.text(part, "reference"), SharedAccess.text(part, "title"), SharedAccess.text(fields, "mpn"))
                    .filter(String::isNotBlank).joinToString(" · ")
                DropdownMenuItem(text = { Text(label) }, onClick = { onSelect(id); query = ""; expanded = false })
            }
            if (filtered.isEmpty()) DropdownMenuItem(text = { Text("No matching approved parts") }, enabled = false, onClick = {})
        }
    }
}
