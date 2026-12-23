// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import kotlin.math.roundToLong

/** SmartSDR RF drive, in percent of full scale. Separate from measured watts. */
data class FlexPower(
    val level: Int?,
    val limit: Int?,
    val adjustable: Boolean,
    val pending: Int? = null,
    val error: String = ""
)

internal data class FlexSlice(
    val owner: Int? = null,
    val hz: Long = 0,
    val mode: String = "",
    val dax: Int = 0,
    val tx: Boolean = false,
    val active: Boolean = false,
    val xit: Boolean = false
) {
    fun update(values: Map<String, String>) = copy(
        owner = values["client_handle"]?.flexId() ?: owner,
        hz = values["rf_frequency"]?.toDoubleOrNull()?.takeIf { it.isFinite() }
            ?.let { (it * 1_000_000).roundToLong() } ?: hz,
        mode = values["mode"]?.uppercase() ?: mode,
        dax = values["dax"]?.toIntOrNull() ?: dax,
        tx = values["tx"]?.let { it == "1" } ?: tx,
        active = values["active"]?.let { it == "1" } ?: active,
        xit = values["xit_on"]?.let { it == "1" } ?: xit
    )
}

internal data class FlexStreamStatus(
    val owner: Int?,
    val type: String?,
    val channel: Int?,
    val tx: Boolean?
)

/** Status messages often include only changed fields. Ignore the S-prefix
 * handle — it identifies the originator of the change, not the resource owner. */
internal data class FlexStatus(
    val slices: Map<Int, FlexSlice> = emptyMap(),
    val clients: Map<Int, String> = emptyMap(),
    val streams: Map<Int, FlexStreamStatus> = emptyMap(),
    val interlock: String = "",
    val txOwner: Int? = null,
    val txAllowed: Boolean? = null,
    val daxSource: Boolean? = null,
    val rfPower: Int? = null,
    val powerLimit: Int? = null,
    val powerAllowed: Boolean = false,
    val tune: Boolean = false,
    val powerRevision: Long = 0L
) {
    fun update(message: String): FlexStatus {
        val kind = message.substringBefore(' ')
        val details = message.substringAfter(' ', "")
        val id = details.substringBefore(' ')
        val values = details.flexFields()
        return when (kind) {
            "client" -> {
                val handle = id.flexId() ?: return this
                val uuid = values["client_id"]
                when {
                    details.substringAfter(' ').startsWith("disconnected") -> copy(clients = clients - handle)
                    uuid?.matches(Regex("[a-zA-Z0-9-]{1,64}")) == true ->
                        copy(clients = clients + (handle to uuid))
                    else -> this
                }
            }
            "slice" -> {
                val index = id.toIntOrNull() ?: return this
                if (values["in_use"] == "0" || details.endsWith(" removed")) copy(slices = slices - index)
                else copy(slices = slices + (index to (slices[index] ?: FlexSlice()).update(values)))
            }
            "stream" -> {
                val stream = id.flexId() ?: return this
                val old = streams[stream]
                if (details.endsWith(" removed") || values["in_use"] == "0") copy(streams = streams - stream)
                else copy(streams = streams + (stream to FlexStreamStatus(
                    values["client_handle"]?.flexId() ?: old?.owner,
                    values["type"] ?: old?.type,
                    values["dax_channel"]?.toIntOrNull() ?: old?.channel,
                    values["tx"]?.let { it == "1" } ?: old?.tx
                )))
            }
            "interlock" -> copy(
                interlock = values["state"] ?: interlock,
                txOwner = values["tx_client_handle"]?.flexId() ?: txOwner,
                txAllowed = values["tx_allowed"]?.let { it == "1" } ?: txAllowed
            )
            "transmit" -> {
                // "transmit band N" describes saved levels for potentially inactive bands.
                if (id == "band") return this
                fun percent(key: String, old: Int?) = if (key !in values) old
                    else values[key]?.toIntOrNull()?.takeIf { it in 0..100 }
                copy(
                    daxSource = values["dax"]?.let { it == "1" } ?: daxSource,
                    rfPower = percent("rfpower", rfPower),
                    powerLimit = percent("max_power_level", powerLimit),
                    powerAllowed = values["tx_rf_power_changes_allowed"]?.let { it == "1" } ?: powerAllowed,
                    tune = values["tune"]?.let { it != "0" } ?: tune,
                    powerRevision = if ("rfpower" in values) powerRevision + 1 else powerRevision
                )
            }
            else -> this
        }
    }
}
