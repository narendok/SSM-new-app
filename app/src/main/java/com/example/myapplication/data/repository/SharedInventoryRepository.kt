package com.example.myapplication.data.repository

import com.example.myapplication.data.remote.SupabaseClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Authenticated shared TEST inventory contract mirrored from Web. */
class SharedInventoryRepository(private val client: SupabaseClient) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun load(accessToken: String): JsonObject = json.parseToJsonElement(
        client.invokeRpc("get_shared_inventory_part_catalog", "{}", accessToken).getOrThrow()
    ).jsonObject

    suspend fun recordEvent(action: String, payload: JsonObject, accessToken: String): JsonObject = json.parseToJsonElement(
        client.invokeRpc(
            "record_shared_inventory_event",
            kotlinx.serialization.json.buildJsonObject {
                put("p_action", JsonPrimitive(action))
                put("p_payload", payload)
            }.toString(),
            accessToken
        ).getOrThrow()
    ).jsonObject

    suspend fun issueBomKit(payload: JsonObject, accessToken: String): JsonObject = json.parseToJsonElement(
        client.invokeRpc(
            "issue_shared_inventory_bom_kit",
            kotlinx.serialization.json.buildJsonObject { put("p_payload", payload) }.toString(),
            accessToken
        ).getOrThrow()
    ).jsonObject

    suspend fun updatePartCosting(recordId: String, expectedUpdatedAt: String, unitCost: Double,
        currency: String, leadTimeWeeks: Double, supplierId: String?, accessToken: String): JsonObject =
        json.parseToJsonElement(client.invokeRpc(
            "update_shared_part_costing",
            kotlinx.serialization.json.buildJsonObject {
                put("p_record_id", JsonPrimitive(recordId))
                put("p_expected_updated_at", JsonPrimitive(expectedUpdatedAt))
                put("p_unit_cost", JsonPrimitive(unitCost))
                put("p_currency", JsonPrimitive(currency))
                put("p_lead_time_weeks", JsonPrimitive(leadTimeWeeks))
                put("p_supplier_id", supplierId?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
            }.toString(), accessToken
        ).getOrThrow()).jsonObject

    suspend fun releaseProjectBom(recordId: String, expectedUpdatedAt: String, accessToken: String): JsonObject =
        json.parseToJsonElement(client.invokeRpc(
            "release_shared_project_bom",
            kotlinx.serialization.json.buildJsonObject {
                put("p_record_id", JsonPrimitive(recordId))
                put("p_expected_updated_at", JsonPrimitive(expectedUpdatedAt))
            }.toString(), accessToken
        ).getOrThrow()).jsonObject
}
