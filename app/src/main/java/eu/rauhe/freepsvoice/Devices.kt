package eu.rauhe.freepsvoice

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** One device of the device listing: its freeps id, its actions and the requested property values. */
data class DeviceHit(val id: String, val actions: List<String>,
                     val props: Map<String, Any?> = emptyMap())

/** The value parameter of one action, as the server describes it. */
data class ParamSchema(val name: String, val type: String, val doc: String,
                       val values: Map<String, String>) {
    val isNumber: Boolean get() = type == "int" || type == "float"
}

/** One action: its optional value parameter. */
data class ActionSchema(val param: ParamSchema?)

/** freeps device-actions client: listing, schemas, execution. Plain HTTP on the LAN. */
class DevicesClient(private val baseUrl: String) {
    private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

    /** Every action known to the server, with the number of devices that have it. */
    fun universe(): Map<String, Int> =
        Devices.parseUniverse(get("/device/GetDevicesPerAction", "GetDevicesPerAction"))

    /** The devices having any of [actions], keyed by alias. One request for the whole screen. */
    fun devices(actions: List<String>): Map<String, DeviceHit> = byArgs("ActionName", actions)

    /** The devices having any of [props], with their values. Keyed by alias, like [devices]. */
    fun byProperty(props: List<String>): Map<String, DeviceHit> = byArgs("PropertyName", props)

    private fun byArgs(key: String, values: List<String>): Map<String, DeviceHit> {
        if (values.isEmpty()) return emptyMap()
        val q = values.joinToString("&") { "$key=${enc(it)}" }
        return Devices.parseDevices(get("/device/GetDevicesByAlias?$q", "GetDevicesByAlias"))
    }

    /** Schema of every action of one device. Empty when the server knows no actions for it. */
    fun schema(category: String, name: String): Map<String, ActionSchema> {
        val url = "/device/getActions?deviceCategory=${enc(category)}&deviceName=${enc(name)}"
        val req = Request.Builder().url(baseUrl + url).get().build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string() ?: ""
            if (res.code == 404) return emptyMap()
            if (!res.isSuccessful) error("getActions HTTP ${res.code}")
            return Devices.parseSchemas(body)
        }
    }

    /** null on success, the server's message otherwise. freeps answers an empty body when it worked. */
    fun execute(id: String, action: String, value: String?): String? {
        val (category, name) = Devices.splitId(id)
        val q = buildList {
            add("deviceCategory=${enc(category)}")
            add("deviceName=${enc(name)}")
            add("actionName=${enc(action)}")
            if (value != null) add("value=${enc(value)}")
        }.joinToString("&")
        val req = Request.Builder().url("$baseUrl/device/executeAction?$q")
            .post(ByteArray(0).toRequestBody(null)).build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string()?.trim() ?: ""
            if (res.isSuccessful) return null
            return body.ifEmpty { "HTTP ${res.code}" }
        }
    }

    private fun get(path: String, label: String): String {
        val req = Request.Builder().url(baseUrl + path).get().build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string() ?: ""
            if (res.code == 404) error("Dieser Server kennt keine Aktionen (HTTP 404).")
            if (!res.isSuccessful) error("$label HTTP ${res.code}")
            return body
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** Pure logic for the devices screen, kept Android-free so it can be tested. */
object Devices {
    /** One tile: a device with the selected actions it offers. */
    data class Item(val alias: String, val id: String, val actions: List<String>)

    /** One entry per device, holding only the selected actions. Devices without one are left out. */
    fun tiles(actions: List<String>, devices: Map<String, DeviceHit>,
              hidden: List<String> = emptyList()): List<Item> =
        matching(actions, devices)
            .filter { it.id !in hidden }
            .sortedBy { it.alias.lowercase() }

    /** The hidden devices the user could show again. */
    fun hiddenTiles(actions: List<String>, devices: Map<String, DeviceHit>,
                    hidden: List<String>): List<Item> =
        matching(actions, devices)
            .filter { it.id in hidden }
            .sortedBy { it.alias.lowercase() }

    private fun matching(actions: List<String>, devices: Map<String, DeviceHit>): List<Item> =
        devices.entries
            .map { (alias, hit) ->
                Item(alias, hit.id,
                    actions.filter { a -> hit.actions.any { it.equals(a, ignoreCase = true) } })
            }
            .filter { it.actions.isNotEmpty() }

    /** A freeps sensor id is "category.name"; neither part may contain a dot. */
    fun splitId(id: String): Pair<String, String> {
        val at = id.indexOf('.')
        return if (at < 0) "" to id else id.substring(0, at) to id.substring(at + 1)
    }

    /** Key of the last value sent per device and action. */
    fun key(id: String, action: String) = "$id/$action"

    /**
     * The action that writes a property, by the connector naming convention: targetTemperature is
     * written by setTargetTemperature. Null when the device has no such action.
     */
    fun actionFor(property: String, actions: List<String>): String? {
        val wanted = "set" + property.replaceFirstChar { it.uppercase() }
        return actions.firstOrNull { it.equals(wanted, ignoreCase = true) }
    }

    /** freeps answers with the Go field names, so the JSON keys here are capitalised. */
    fun parseUniverse(body: String): Map<String, Int> {
        val obj = JSONObject(body)
        return obj.keys().asSequence().associateWith { obj.getJSONArray(it).length() }
    }

    fun parseDevices(body: String): Map<String, DeviceHit> {
        val obj = JSONObject(body)
        return obj.keys().asSequence().associateWith { alias ->
            val o = obj.getJSONObject(alias)
            val props = o.optJSONObject("Properties")
            DeviceHit(
                o.getString("ID"),
                o.optJSONArray("Actions").orList().map { it.toString() },
                props?.keys()?.asSequence()?.associateWith { props.opt(it) } ?: emptyMap(),
            )
        }.toMap()
    }

    fun parseSchemas(body: String): Map<String, ActionSchema> {
        val obj = JSONObject(body)
        return obj.keys().asSequence().associateWith { action ->
            ActionSchema(obj.getJSONObject(action).optJSONObject("Param")?.let { o ->
                val values = o.optJSONObject("Values")
                ParamSchema(
                    name = o.optString("Name"),
                    type = o.optString("Type"),
                    doc = o.optString("Doc"),
                    values = values?.keys()?.asSequence()?.associateWith { values.getString(it) }
                        ?: emptyMap(),
                )
            })
        }
    }

    private fun JSONArray?.orList(): List<Any> =
        if (this == null) emptyList() else (0 until length()).map { get(it) }
}
