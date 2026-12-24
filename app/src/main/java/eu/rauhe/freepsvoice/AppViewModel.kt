package eu.rauhe.freepsvoice

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppViewModel(app: android.app.Application) : AndroidViewModel(app) {
    val settings = Settings(app)
    val recorder = Recorder()

    var status by mutableStateOf("")
        private set
    var transcript by mutableStateOf("")
        private set
    var reply by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var recording by mutableStateOf(false)
        private set

    /** Shared across screens so opening settings twice does not re-fetch. */
    var models by mutableStateOf<List<ModelInfo>?>(null)
        private set
    var modelsLoading by mutableStateOf(false)
        private set
    var modelsError by mutableStateOf("")
        private set
    var freepsStatus by mutableStateOf("")
    var mistralStatus by mutableStateOf("")
        private set

    init {
        // Fetch early: the picker is then ready when the settings screen opens.
        loadModels()
    }

    fun reportStatus(message: String) {
        status = message
    }

    fun loadModels() {
        if (modelsLoading) return
        if (settings.dryRun) {
            models = Settings.DRY_MODELS
            modelsError = ""
            return
        }
        if (settings.mistralKey.isBlank()) {
            modelsError = "Erst den API-Key setzen."
            return
        }
        if (models != null) return
        modelsLoading = true
        modelsError = ""
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { Mistral(settings.mistralKey, settings.mistralBase).listModels() }
                .onSuccess { models = it }
                .onFailure { modelsError = it.message ?: "Modelle nicht abrufbar." }
            modelsLoading = false
        }
    }

    fun refreshModels() {
        models = null
        loadModels()
    }

    /** Called after the settings screen saved: the key or base URL may have changed. */
    fun settingsSaved() {
        refreshModels()
    }

    var alertGroups by mutableStateOf<Alerts.Groups?>(null)
        private set
    var alertError by mutableStateOf("")
        private set
    var alertsBusy by mutableStateOf(false)
        private set
    /** Silenced alerts are hidden unless the user asks for them. */
    var showSilenced by mutableStateOf(false)

    /** Fetch alerts for the badge and the alerts screen. */
    fun refreshAlerts() {
        viewModelScope.launch(Dispatchers.IO) {
            val alerts = runCatching { AlertsClient(settings.freepsUrl).get(showSilenced) }
            alerts.fold(
                onSuccess = {
                    alertGroups = Alerts.group(it)
                    alertError = ""
                },
                onFailure = { alertError = it.message ?: "keine Verbindung" },
            )
        }
    }

    fun silence(a: Alert, duration: String) = alertAction { it.silence(a, duration) }
    fun resetAlert(a: Alert) = alertAction { it.reset(a) }
    fun resetSilence(a: Alert) = alertAction { it.resetSilence(a) }

    /** Optimistic: the row updates at once, the refresh corrects any failure. */
    private fun alertAction(block: (AlertsClient) -> Boolean) {
        if (alertsBusy) return
        alertsBusy = true
        viewModelScope.launch(Dispatchers.IO) {
            val client = AlertsClient(settings.freepsUrl)
            if (!runCatching { block(client) }.getOrDefault(false)) alertError = "Das hat nicht geklappt."
            runCatching { client.get(showSilenced) }.getOrNull()?.let { alertGroups = Alerts.group(it) }
            alertsBusy = false
        }
    }

    var sensorGroups by mutableStateOf<List<Sensors.Group>>(emptyList())
        private set
    var sensorError by mutableStateOf("")
        private set
    /** Transient note under the values, used by the dry run. */
    var sensorNote by mutableStateOf("")
        private set
    var sensorLoading by mutableStateOf(false)
        private set
    /** Property names with sensor counts, for the picker. */
    var sensorUniverse by mutableStateOf<Map<String, Int>?>(null)
        private set
    var sensorUniverseError by mutableStateOf("")
        private set

    /** Selected properties, so the top bar can hide the icon until one is picked. */
    var sensorProps by mutableStateOf(settings.sensorProps)
        private set
    /** The listed devices, keyed by alias — the id and actions behind a writable value. */
    var sensorDevices by mutableStateOf<Map<String, DeviceHit>>(emptyMap())
        private set

    fun refreshSensors() {
        val props = sensorProps
        sensorGroups = Sensors.groups(props, emptyMap())
        if (props.isEmpty()) return
        sensorLoading = true
        viewModelScope.launch(Dispatchers.IO) {
            // The device endpoint also carries the id and actions, which is what makes a value
            // editable. Keyed by alias, so the keys stay consistent with the action lookup.
            val byId = runCatching { DevicesClient(settings.freepsUrl).byProperty(props) }
            val values = byId.fold(
                onSuccess = {
                    sensorDevices = it
                    loadSchemas(it.values
                        .filter { d -> props.any { p -> Devices.actionFor(p, d.actions) != null } }
                        .map { d -> d.id })
                    it.mapValues { d -> d.value.props }
                },
                // Older freeps has no device operator: the screen stays read-only instead of failing.
                onFailure = {
                    sensorDevices = emptyMap()
                    runCatching { SensorsClient(settings.freepsUrl).values(props) }
                        .onFailure { e -> sensorError = e.message ?: "keine Verbindung" }
                        .getOrDefault(emptyMap())
                },
            )
            if (byId.isSuccess || values.isNotEmpty()) sensorError = ""
            sensorGroups = Sensors.groups(props, values)
            sensorLoading = false
        }
    }

    /** What it takes to edit one property of one device: the action and the value it expects. */
    data class SensorEditor(val id: String, val action: String, val param: ParamSchema?)

    /** The editor for this property of this device, or null when it is read-only. */
    fun sensorEditor(alias: String, property: String): SensorEditor? {
        val hit = sensorDevices[alias] ?: return null
        val action = Devices.actionFor(property, hit.actions) ?: return null
        val schemas = deviceSchemas[hit.id] ?: return null
        if (schemas.isEmpty()) return null
        val schema = schemas[action]
            ?: schemas.entries.firstOrNull { it.key.equals(action, ignoreCase = true) }?.value
            ?: return null
        return SensorEditor(hit.id, action, schema.param)
    }

    /** Sets a property through its action, then reloads so the shown value catches up. */
    fun setSensorValue(id: String, action: String, value: String?) {
        if (settings.dryRun) {
            sensorNote = "◌ $action $value — Trockentest"
            return
        }
        sensorNote = ""
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                DevicesClient(settings.freepsUrl).execute(id, action, value)
            }.fold(onSuccess = { it }, onFailure = { it.message ?: "Fehler" })
            withContext(Dispatchers.Main) {
                if (res == null) refreshSensors() else sensorError = res
            }
        }
    }

    /** Only needed while the picker is open; 226 properties, 73 KB, ~30 ms. */
    fun loadSensorUniverse() {
        if (sensorUniverse != null) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SensorsClient(settings.freepsUrl).universe() }
                .fold(
                    onSuccess = { sensorUniverse = it; sensorUniverseError = "" },
                    onFailure = { sensorUniverseError = it.message ?: "keine Verbindung" },
                )
        }
    }

    fun saveSensorProps(props: List<String>) {
        settings.sensorProps = props
        sensorProps = props
        refreshSensors()
    }

    /** Selected action names, so the top bar can hide the icon until one is picked. */
    var deviceActions by mutableStateOf(settings.deviceActions)
        private set
    /** Action names with device counts, for the picker. */
    var deviceUniverse by mutableStateOf<Map<String, Int>?>(null)
        private set
    var deviceUniverseError by mutableStateOf("")
        private set
    var deviceTiles by mutableStateOf<List<Devices.Item>>(emptyList())
        private set
    /** The devices hidden via the tile menu, so the edit screen can offer them again. */
    var hiddenTiles by mutableStateOf<List<Devices.Item>>(emptyList())
        private set
    var hiddenDevices by mutableStateOf(settings.hiddenDevices)
        private set
    /** Action schemas per device id, fetched once per device and reused. */
    var deviceSchemas by mutableStateOf<Map<String, Map<String, ActionSchema>>>(emptyMap())
        private set
    var deviceError by mutableStateOf("")
        private set
    var deviceLoading by mutableStateOf(false)
        private set
    /** Last execution outcome per "id/action", shown inline until the next action. */
    var deviceResults by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    private val schemaCache = mutableMapOf<String, Map<String, ActionSchema>>()
    private var lastDevices: Map<String, DeviceHit> = emptyMap()

    fun refreshDevices() {
        val actions = deviceActions
        deviceTiles = emptyList()
        if (actions.isEmpty()) return
        deviceLoading = true
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { DevicesClient(settings.freepsUrl).devices(actions) }
                .fold(
                    onSuccess = {
                        lastDevices = it
                        splitTiles()
                        deviceError = ""
                        loadSchemas(deviceTiles.map { t -> t.id })
                    },
                    onFailure = { deviceError = it.message ?: "keine Verbindung" },
                )
            deviceLoading = false
        }
    }

    private fun splitTiles() {
        deviceTiles = Devices.tiles(deviceActions, lastDevices, hiddenDevices)
        hiddenTiles = Devices.hiddenTiles(deviceActions, lastDevices, hiddenDevices)
    }

    /** Hide a device completely, or show it again. Persisted, so it survives restarts. */
    fun setDeviceHidden(id: String, hidden: Boolean) {
        hiddenDevices = if (hidden) (hiddenDevices + id).distinct() else hiddenDevices - id
        settings.hiddenDevices = hiddenDevices
        splitTiles()
        // Hidden devices are not fetched, so the schema arrives late when it is shown again.
        if (!hidden) viewModelScope.launch(Dispatchers.IO) { loadSchemas(listOf(id)) }
    }

    /** Schemas are only needed to render controls; a device without one stays a plain button. */
    private fun loadSchemas(ids: List<String>) {
        val missing = ids.filter { !schemaCache.containsKey(it) }
        if (missing.isEmpty()) return
        val client = DevicesClient(settings.freepsUrl)
        val fetched = missing.mapNotNull { id ->
            val (category, name) = Devices.splitId(id)
            if (category.isEmpty()) return@mapNotNull null
            runCatching { client.schema(category, name) }.getOrNull()?.let { id to it }
        }.toMap()
        if (fetched.isEmpty()) return
        schemaCache.putAll(fetched)
        deviceSchemas = schemaCache.toMap()
    }

    /** Only needed while the picker is open. */
    fun loadDeviceUniverse() {
        if (deviceUniverse != null) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { DevicesClient(settings.freepsUrl).universe() }
                .fold(
                    onSuccess = { deviceUniverse = it; deviceUniverseError = "" },
                    onFailure = { deviceUniverseError = it.message ?: "keine Verbindung" },
                )
        }
    }

    fun saveDeviceActions(actions: List<String>) {
        settings.deviceActions = actions
        deviceActions = actions
        refreshDevices()
    }

    /** Fires one action; the server answers empty on success, a message on failure. */
    fun executeOnDevice(id: String, action: String, value: String?) {
        val key = Devices.key(id, action)
        if (settings.dryRun) {
            deviceResults = deviceResults + (key to "◌ $action")
            deviceError = ""
            return
        }
        deviceResults = deviceResults + (key to "…")
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                DevicesClient(settings.freepsUrl).execute(id, action, value)
            }
            val note = res.fold(
                onSuccess = { it?.let { e -> "✗ $e" } ?: "✓ $action" },
                onFailure = { "✗ ${it.message ?: "Fehler"}" },
            )
            deviceResults = deviceResults + (key to note)
        }
    }

    /** Checks the values currently in the settings fields, not the saved ones. */
    fun testConnection(key: String, freepsUrl: String, mistralBase: String, dry: Boolean) {
        freepsStatus = "Prüfe…"
        mistralStatus = if (dry) "übersprungen (Trockentest)" else "Prüfe…"
        viewModelScope.launch(Dispatchers.IO) {
            val flows = runCatching { Freeps(freepsUrl.trim().trimEnd('/')).listFlows().size }
                .fold({ "OK: ${it} Flows" }, { it.message ?: "Fehler" })
            val mistral = when {
                dry -> "übersprungen (Trockentest)"
                key.isBlank() -> "kein Key"
                else -> runCatching {
                    Mistral(key.trim(), mistralBase.trim().trimEnd('/')).listModels().size
                }.fold({ "OK: ${it} Modelle" }, { it.message ?: "Fehler" })
            }
            withContext(Dispatchers.Main) {
                freepsStatus = flows
                mistralStatus = mistral
            }
        }
    }

    /** Pulls the Mistral key from the freeps server, fills the field and tests both connections. */
    fun fetchKey(freepsUrl: String, mistralBase: String, dry: Boolean, onKey: (String) -> Unit) {
        freepsStatus = "Hole Key…"
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching { Freeps(freepsUrl.trim().trimEnd('/')).getMistralKey() }
                .mapCatching { it.ifBlank { error("freeps hat keinen Mistral-Key") } }
            withContext(Dispatchers.Main) {
                res.fold(
                    onSuccess = {
                        onKey(it)
                        testConnection(it, freepsUrl, mistralBase, dry)
                    },
                    onFailure = { freepsStatus = "freeps: ${it.message ?: "Fehler"}" },
                )
            }
        }
    }

    /**
     * Pushes the key from the settings field to the freeps config, so the other
     * devices can fetch it. The key is checked against Mistral first, unless the
     * dry run skips it — a broken key should not overwrite a working server key.
     */
    fun pushKey(key: String, freepsUrl: String, mistralBase: String, dry: Boolean) {
        if (key.isBlank()) {
            mistralStatus = "kein Key"
            return
        }
        if (dry) {
            pushToFreeps(key, freepsUrl, validated = false)
            return
        }
        mistralStatus = "Prüfe Key…"
        viewModelScope.launch(Dispatchers.IO) {
            val valid = runCatching {
                Mistral(key.trim(), mistralBase.trim().trimEnd('/')).listModels().size
            }
            withContext(Dispatchers.Main) {
                valid.fold(
                    onSuccess = {
                        mistralStatus = "OK: ${it} Modelle"
                        pushToFreeps(key, freepsUrl, validated = true)
                    },
                    onFailure = { mistralStatus = "Key ungültig: ${it.message ?: "Fehler"}" },
                )
            }
        }
    }

    private fun pushToFreeps(key: String, freepsUrl: String, validated: Boolean) {
        freepsStatus = "Speichere Key…"
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching { Freeps(freepsUrl.trim().trimEnd('/')).setMistralKey(key.trim()) }
            withContext(Dispatchers.Main) {
                freepsStatus = res.fold(
                    onSuccess = { if (validated) "Key gespeichert." else "Key gespeichert (ungeprüft)." },
                    onFailure = { "freeps: ${it.message ?: "Fehler"}" },
                )
            }
        }
    }

    fun startRecording() {
        if (busy) return
        runCatching { recorder.start() }
            .onFailure { status = it.message ?: "Mikrofonfehler" }
            .onSuccess { recording = true }
    }

    fun stopRecordingAndRun() {
        if (!recording) return
        recording = false
        val wav = recorder.stop()
        if (wav.size < MIN_WAV_BYTES) {
            status = "Zu kurz — Taste gedrückt halten."
            return
        }
        runTurn(wav, null)
    }

    /** Gesture cancelled (finger slid off): discard the recording. */
    fun cancelRecording() {
        if (!recording) return
        recording = false
        recorder.stop()
    }

    fun sendTyped(text: String) {
        if (text.isBlank() || busy) return
        runTurn(null, text)
    }

    private fun runTurn(wav: ByteArray?, typed: String?) {
        busy = true
        transcript = ""
        reply = ""
        viewModelScope.launch(Dispatchers.IO) {
            try {
                VoiceController(settings,
                    onStatus = { status = it },
                    onTranscript = { transcript = it },
                    onReply = { reply = it }
                ).runTurn(wav, typed)
            } finally {
                busy = false
            }
        }
    }

    companion object {
        /** Shorter than a quarter second is a mis-tap, not a command. */
        private const val MIN_WAV_BYTES = 44 + Wav.SAMPLE_RATE / 2
    }
}
