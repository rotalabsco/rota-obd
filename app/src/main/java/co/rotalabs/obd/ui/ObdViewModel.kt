package co.rotalabs.obd.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import co.rotalabs.obd.android.BleLink
import co.rotalabs.obd.android.ContributionUploader
import co.rotalabs.obd.core.Contribution
import co.rotalabs.obd.android.ClassicLink
import co.rotalabs.obd.android.DeviceScanner
import co.rotalabs.obd.android.FoundDevice
import co.rotalabs.obd.android.InstallResultReceiver
import co.rotalabs.obd.android.FloatingPanel
import co.rotalabs.obd.android.ObdService
import co.rotalabs.obd.android.StartLog
import co.rotalabs.obd.android.Updater
import co.rotalabs.obd.core.UpdateCheck
import co.rotalabs.obd.core.FuelModel
import co.rotalabs.obd.core.AdapterInfo
import co.rotalabs.obd.core.ByteLink
import co.rotalabs.obd.core.Deadline
import co.rotalabs.obd.core.DeadlineStore
import co.rotalabs.obd.core.Deadlines
import co.rotalabs.obd.core.Discovery
import co.rotalabs.obd.core.DtcCatalog
import co.rotalabs.obd.core.LiveSelection
import co.rotalabs.obd.core.Elm327
import co.rotalabs.obd.core.ElmExchanger
import co.rotalabs.obd.core.ExportLayout
import co.rotalabs.obd.core.GuidedCollection
import co.rotalabs.obd.core.FuelEntry
import co.rotalabs.obd.core.FuelEstimate
import co.rotalabs.obd.core.Garage
import co.rotalabs.obd.core.GarageData
import co.rotalabs.obd.core.GarageStore
import co.rotalabs.obd.core.MaintenanceItem
import co.rotalabs.obd.core.MaintenanceRecord
import co.rotalabs.obd.core.Module
import co.rotalabs.obd.core.Modules
import co.rotalabs.obd.core.NdjsonRecorder
import co.rotalabs.obd.core.ObservingRecorder
import co.rotalabs.obd.core.PanelItems
import co.rotalabs.obd.core.PerfilMitsubishi
import co.rotalabs.obd.core.Formato
import co.rotalabs.obd.core.ObdPids
import co.rotalabs.obd.core.ObdResult
import co.rotalabs.obd.core.SimulatedLink
import co.rotalabs.obd.core.SleepPolicy
import co.rotalabs.obd.core.SendStatus
import co.rotalabs.obd.core.TripRecovery
import co.rotalabs.obd.core.TripReport
import co.rotalabs.obd.core.Vehicle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

sealed class ConnState {
    object Idle : ConnState()
    data class Connecting(val name: String) : ConnState()
    data class Connected(val name: String, val detail: String) : ConnState()
    data class Failed(val message: String) : ConnState()
}

/**
 * Texto da notificação do serviço em primeiro plano; null quando o serviço pode sair.
 * Com "Iniciar junto com a central" ligado ([autoStart]) o app fica sempre em primeiro plano, mesmo sem
 * conexão: na central, um app sem serviço é fechado assim que sai da tela.
 */
internal fun serviceText(c: ConnState, busy: String?, autoStart: Boolean): String? = when (c) {
    is ConnState.Connected -> "Conectado a ${c.name}" + (busy?.let { " · $it" } ?: "")
    is ConnState.Connecting -> if (c.name.contains("aguardando")) "Aguardando o carro ligar" else "Conectando ao adaptador"
    else -> if (autoStart) "Em espera" else null
}

/** Uma leitura ao vivo. Sem valor, [status] diz por quê (sem dados, tempo esgotado...): nunca vira zero. */
data class LiveValue(
    val pid: Int,
    val name: String,
    val unit: String,
    val value: Double?,
    val status: String? = null,
    /** Valor em texto quando não é número (ex.: marcha "3ª", "P"). */
    val text: String? = null,
)

data class LidWatch(
    val module: Module,
    val lid: Int,
    val bytes: IntArray = IntArray(0),
    val changeCount: IntArray = IntArray(0),
    val min: IntArray = IntArray(0),
    val max: IntArray = IntArray(0),
    val samples: Int = 0,
    val last: String = "",
)

/** O tanque subiu desde a última leitura: provável abastecimento. */
/** Andamento da atualização pelo próprio app. */
sealed class UpdateState {
    object Idle : UpdateState()
    object Checking : UpdateState()
    data class UpToDate(val build: Long) : UpdateState()
    data class Available(val release: UpdateCheck.Release) : UpdateState()
    data class Downloading(val release: UpdateCheck.Release, val progress: Float?) : UpdateState()
    /** Falta liberar "instalar apps desconhecidos" para o Rota.OBD. */
    data class NeedsPermission(val release: UpdateCheck.Release) : UpdateState()
    data class Installing(val release: UpdateCheck.Release) : UpdateState()
    data class Failed(val message: String, val release: UpdateCheck.Release?) : UpdateState()
}

/** Códigos lidos logo antes de uma limpeza (modo 04) e se o módulo confirmou. */
data class ClearedCodes(val module: Module, val codes: List<String>, val atMillis: Long, val ok: Boolean, val readFailed: Boolean)

/** Passo da Coleta guiada em andamento. */
data class GuidedRun(val stepId: String, val startedAt: Long, val samples: Int = 0)

data class RefuelPrompt(val fromPct: Double, val toPct: Double, val suggestedLiters: Double?)

class ObdViewModel(app: Application) : AndroidViewModel(app) {
    val scanner = DeviceScanner(app)

    private val _conn = MutableStateFlow<ConnState>(ConnState.Idle)
    val conn: StateFlow<ConnState> = _conn
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy
    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress
    private val _report = MutableStateFlow<String?>(null)
    val report: StateFlow<String?> = _report
    private val _live = MutableStateFlow<List<LiveValue>>(emptyList())
    val live: StateFlow<List<LiveValue>> = _live
    private val _dtcs = MutableStateFlow<List<Elm327.DtcRead>?>(null)
    val dtcs: StateFlow<List<Elm327.DtcRead>?> = _dtcs
    /** Últimos códigos apagados, para a tela continuar mostrando o que era depois da limpeza. */
    private val _lastCleared = MutableStateFlow<ClearedCodes?>(null)
    val lastCleared: StateFlow<ClearedCodes?> = _lastCleared
    private val _watch = MutableStateFlow<LidWatch?>(null)
    val watch: StateFlow<LidWatch?> = _watch
    private val _lidsFound = MutableStateFlow<Map<Module, List<Int>>>(emptyMap())
    val lidsFound: StateFlow<Map<Module, List<Int>>> = _lidsFound
    /** Tensão lida no adaptador (ATRV). */
    private val _voltage = MutableStateFlow<Double?>(null)
    val voltage: StateFlow<Double?> = _voltage
    /** Estado do modo de espera; null sem conexão real (desconectado ou simulador). */
    private val _sleepMode = MutableStateFlow<SleepPolicy.Mode?>(null)
    val sleepMode: StateFlow<SleepPolicy.Mode?> = _sleepMode
    /** Etapa atual da descoberta, para mostrar na tela. */
    private val _step = MutableStateFlow<String?>(null)
    val step: StateFlow<String?> = _step

    private var link: ByteLink? = null
    private var elm: Elm327? = null
    private var recorder: NdjsonRecorder? = null
    private var adapterInfo: AdapterInfo? = null
    private var engineSupported: List<Int>? = null
    private var job: Job? = null
    private var jobLabel: String? = null

    // Modo de espera do adaptador
    private var sleepPolicy: SleepPolicy? = null
    private var watchdog: Job? = null
    private var reconnectJob: Job? = null
    private var quiet = false
    private var resumeLive = false
    private var currentDevice: FoundDevice? = null
    private var currentName = ""
    private var currentDetail = ""
    private val prefs = app.getSharedPreferences(ObdService.PREFS, Context.MODE_PRIVATE)
    /** Gravação automática da viagem ao ligar o motor (veja maybeAutoTrip). */
    private val _autoTrip = MutableStateFlow(prefs.getBoolean(KEY_AUTO_TRIP, true))
    val autoTrip: StateFlow<Boolean> = _autoTrip
    private var autoTripSuppressed = false
    /** Iniciar junto com a central (veja [co.rotalabs.obd.android.BootReceiver]). Desligado por padrão. */
    private val _autoStart = MutableStateFlow(prefs.getBoolean(ObdService.KEY_AUTO_START, false))
    val autoStart: StateFlow<Boolean> = _autoStart
    private val _guidedDone = MutableStateFlow(prefs.getStringSet(KEY_GUIDED_DONE, null)?.toSet() ?: emptySet())
    val guidedDone: StateFlow<Set<String>> = _guidedDone
    private val _guidedRun = MutableStateFlow<GuidedRun?>(null)
    val guidedRun: StateFlow<GuidedRun?> = _guidedRun

    /** O que este carro permite mostrar no Ao vivo (guardado da última leitura) e o que está marcado. */
    private val _liveAvailable = MutableStateFlow(LiveSelection.decode(prefs.getString(KEY_LIVE_AVAILABLE, null))?.let { LiveSelection.order(it) } ?: emptyList())
    val liveAvailable: StateFlow<List<Int>> = _liveAvailable
    private val _liveSelection = MutableStateFlow(LiveSelection.effective(LiveSelection.decode(prefs.getString(KEY_LIVE_SELECTION, null)), _liveAvailable.value))
    val liveSelection: StateFlow<List<Int>> = _liveSelection

    val sessionsDir: File = File(app.getExternalFilesDir(null) ?: app.filesDir, "sessoes").apply { mkdirs() }
    private val dataDir: File = app.getExternalFilesDir(null) ?: app.filesDir
    private val garageFile = File(dataDir, "garagem.json")
    private val garageStore = GarageStore(garageFile)
    private val _garage = MutableStateFlow(garageStore.load())
    val garage: StateFlow<GarageData> = _garage
    private val _refuel = MutableStateFlow<RefuelPrompt?>(null)
    val refuel: StateFlow<RefuelPrompt?> = _refuel
    private val deadlinesFile = File(dataDir, "vencimentos.json")
    private val deadlineStore = DeadlineStore(deadlinesFile)
    private val _deadlines = MutableStateFlow(deadlineStore.load())
    val deadlines: StateFlow<List<Deadline>> = _deadlines

    // ---------- Painel flutuante ----------

    private val _pidReadings = MutableStateFlow<Map<Int, PanelItems.Reading>>(emptyMap())
    /** Últimas respostas do câmbio (21 08 e 21 02) com a hora, para o perfil da Pajero. */
    private val _transmission = MutableStateFlow<Map<String, Pair<IntArray, Long>>>(emptyMap())

    private fun profileActive(): Boolean = PerfilMitsubishi.active(_garage.value.vehicle.calibration)

    /** Resposta do câmbio se tiver menos de 60 s. */
    private fun transmission(req: String): IntArray? =
        _transmission.value[req]?.takeIf { System.currentTimeMillis() - it.second <= 60_000 }?.first

    /** Valores do perfil para o Ao vivo e o painel: temperatura do fluido e marcha. */
    private fun profileValue(id: Int): Pair<Double?, String?> = when (id) {
        PerfilMitsubishi.ATF -> PerfilMitsubishi.atf(transmission(PerfilMitsubishi.REQ_2108)) to null
        PerfilMitsubishi.GEAR -> null to PerfilMitsubishi.gearText(transmission(PerfilMitsubishi.REQ_2108), transmission(PerfilMitsubishi.REQ_2102))
        // Com a diferença para o painel informada na Garagem, mostra o mesmo número do painel.
        PerfilMitsubishi.ODO -> _transmission.value[PerfilMitsubishi.REQ_2103]?.first.let { PerfilMitsubishi.odometer(it) }
            ?.let { it + (_garage.value.vehicle.odometerOffsetKm ?: 0.0) } to null
        else -> null to null
    }

    private val trip = FuelEstimate.Trip()
    private val smoother = FuelEstimate.Smoother()

    /** Como o consumo é calculado neste carro (null = o carro não permite); refeito quando o carro ou os PIDs mudam. */
    private val _fuelModel = MutableStateFlow<FuelModel?>(null)
    val fuelModel: StateFlow<FuelModel?> = _fuelModel

    private fun chooseFuelModel(supported: Collection<Int>): FuelModel? =
        FuelModel.choose(_garage.value.vehicle, supported, if (profileActive()) FuelModel.DieselLoad() else null)

    /** Leitura recente de um PID para a conta do consumo; os lentos (temperatura do ar, teor de etanol) valem por mais tempo. */
    private fun fuelReading(readings: Map<Int, PanelItems.Reading>, now: Long): (Int) -> Double? = { pid ->
        val maxAge = if (pid in SLOW_FUEL_PIDS) 120_000L else 10_000L
        readings[pid]?.takeIf { now - it.atMillis <= maxAge }?.value
    }

    /** Linha de base de eficiência da gravação da viagem em andamento (uma por gravação). */
    private var tripAcc: TripReport.Accumulator? = null

    /** Relatório de eficiência da última viagem gravada (o mais novo da pasta, ao abrir o app). */
    private val _tripReport = MutableStateFlow(latestTripReport())
    val tripReport: StateFlow<String?> = _tripReport

    private fun latestTripReport(): String? = runCatching {
        sessionsDir.listFiles { f -> f.isFile && f.name.startsWith("relatorio_") && f.name.endsWith("_viagem.md") }
            ?.maxByOrNull { it.name }?.readText()
    }.getOrNull()

    /** Consumo instantâneo suavizado, já em texto ("11,8 km/L ▲", "∞ km/L"), para o painel. */
    private val _instantText = MutableStateFlow<String?>(null)
    private val _tripAverage = MutableStateFlow<Double?>(null)
    val tripAverage: StateFlow<Double?> = _tripAverage
    private val _appVisible = MutableStateFlow(true)
    private val _overlayAllowed = MutableStateFlow(Settings.canDrawOverlays(app))
    val overlayAllowed: StateFlow<Boolean> = _overlayAllowed
    private val _panelEnabled = MutableStateFlow(prefs.getBoolean(KEY_PANEL, false))
    val panelEnabled: StateFlow<Boolean> = _panelEnabled
    private val _panelItems = MutableStateFlow(PanelItems.decode(prefs.getString(KEY_PANEL_ITEMS, null)) ?: PanelItems.default)
    val panelItems: StateFlow<List<Int>> = _panelItems

    /** O ✕ do painel fecha até a próxima conexão (o interruptor do painel desliga de vez). */
    private val _panelDismissed = MutableStateFlow(false)

    private val panel = FloatingPanel(
        app,
        onMoved = { x, y -> prefs.edit().putInt(KEY_PANEL_X, x).putInt(KEY_PANEL_Y, y).apply() },
        onClose = {
            _panelDismissed.value = true
            log("Painel fechado até a próxima conexão")
        },
        onTap = {
            app.startActivity(
                Intent(app, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
        },
    )

    /** Na primeira abertura o app pergunta qual é o carro; some depois de responder ou de pular. */
    private val _askCar = MutableStateFlow(!prefs.getBoolean(KEY_CAR_ASKED, false) && !PerfilMitsubishi.describe(_garage.value.vehicle).identified)
    val askCar: StateFlow<Boolean> = _askCar

    fun answerCar(v: Vehicle?) {
        prefs.edit().putBoolean(KEY_CAR_ASKED, true).apply()
        _askCar.value = false
        v?.let { updateVehicle(it) }
    }

    /**
     * Tour da primeira abertura: depois do carro, o app sugere a Descoberta, e o pedido de envio dos dados
     * só aparece quando ela termina (aí a pessoa já viu o que o carro informa, e o aceite envia na hora).
     * Quem já usava o app não vê esta sugestão.
     */
    private val _askDiscovery = MutableStateFlow(_askCar.value && !prefs.getBoolean(KEY_TOUR_DISCOVERY_ASKED, false))
    val askDiscovery: StateFlow<Boolean> = _askDiscovery

    /** A pessoa aceitou fazer a Descoberta no tour e ela ainda não terminou: o pedido de envio espera. */
    private val _tourDiscoveryPending = MutableStateFlow(prefs.getBoolean(KEY_TOUR_DISCOVERY_PENDING, false))
    val tourDiscoveryPending: StateFlow<Boolean> = _tourDiscoveryPending

    /** Passou pelo tour novo (com a sugestão da Descoberta): o pedido de envio aparece como o último passo dele. */
    val fromTour: Boolean get() = prefs.getBoolean(KEY_TOUR_DISCOVERY_ASKED, false)

    fun answerDiscovery(doIt: Boolean) {
        prefs.edit().putBoolean(KEY_TOUR_DISCOVERY_ASKED, true).putBoolean(KEY_TOUR_DISCOVERY_PENDING, doIt).apply()
        _askDiscovery.value = false
        _tourDiscoveryPending.value = doIt
        // Já conectado: começa agora. Senão, começa sozinha assim que conectar (veja openConnection).
        if (doIt && _conn.value is ConnState.Connected) runDiscovery(true)
    }

    /** A Descoberta do tour terminou, ou a pessoa desistiu dela: o pedido de envio pode aparecer. */
    private fun endTourDiscovery() {
        if (!_tourDiscoveryPending.value) return
        prefs.edit().putBoolean(KEY_TOUR_DISCOVERY_PENDING, false).apply()
        _tourDiscoveryPending.value = false
    }

    // ---------- Dados enviados à RotaLabs (só com o aceite da pessoa) ----------

    /** Fila na área interna do app: não entra na exportação nem fica visível para outros apps. */
    private val contributionQueue = Contribution.Queue(File(app.filesDir, "fila-de-envios"))
    private val uploader = ContributionUploader()
    private val sending = Mutex()
    private var lastReports: List<Discovery.ModuleReport>? = null
    @Volatile private var tripSamples: Contribution.TripSamples? = null
    /** Modo demonstração: as leituras são inventadas e nunca são enviadas. */
    private var simulated = false
    private var tripStartedAt = 0L

    private val _consent = MutableStateFlow(
        Contribution.Consent(
            prefs.getBoolean(KEY_SEND_BASIC, false), prefs.getBoolean(KEY_SEND_TRIPS, false),
            prefs.getInt(KEY_CONSENT_TERM, 0), prefs.getString(KEY_CONSENT_DATE, null).orEmpty(),
        ),
    )
    val consent: StateFlow<Contribution.Consent> = _consent

    /** Pergunta uma vez. Se o termo mudar, pergunta de novo só a quem tinha aceitado (até lá, nada é enviado). */
    private val _askConsent = MutableStateFlow(
        prefs.getInt(KEY_CONSENT_ASKED, 0).let { asked -> asked == 0 || (asked < Contribution.TERM && _consent.value.basic) },
    )
    val askConsent: StateFlow<Boolean> = _askConsent

    private val _sendStatus = MutableStateFlow<String?>(null)
    val sendStatus: StateFlow<String?> = _sendStatus
    private val _sendQueued = MutableStateFlow(contributionQueue.pending().size)
    val sendQueued: StateFlow<Int> = _sendQueued
    private val _lastSentAt = MutableStateFlow(prefs.getLong(KEY_LAST_SENT, 0L).takeIf { it > 0 })
    val lastSentAt: StateFlow<Long?> = _lastSentAt

    /** Estado de cada tipo de envio, para a tela dizer o que saiu, o que está na fila e o que falta. */
    private val _sendDetail = MutableStateFlow(readSendDetail(null))
    val sendDetail: StateFlow<SendStatus> = _sendDetail

    private fun readSendDetail(problem: String?): SendStatus {
        val names = contributionQueue.pending().map { it.name }
        return SendStatus(
            SendStatus.queued(names, Contribution.TYPE_BASIC), SendStatus.queued(names, Contribution.TYPE_TRIP),
            prefs.getLong(KEY_LAST_SENT_BASIC, 0L).takeIf { it > 0 }, prefs.getLong(KEY_LAST_SENT_TRIP, 0L).takeIf { it > 0 }, problem,
        )
    }

    /** Refaz o estado depois de qualquer mudança na fila; [problem] fica como estava se não for informado. */
    private fun refreshSendDetail(problem: String? = _sendDetail.value.problem) {
        _sendQueued.value = contributionQueue.pending().size
        _sendDetail.value = readSendDetail(problem)
    }

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())

    private fun savedIdentity(): Contribution.Identity? {
        val installation = prefs.getString(KEY_INSTALLATION, null) ?: return null
        val secret = prefs.getString(KEY_SECRET, null) ?: return null
        return Contribution.Identity(installation, secret)
    }

    /** Número da instalação e segredo de apagar: sorteados aqui, na primeira vez que são necessários. */
    private fun identity(): Contribution.Identity = savedIdentity() ?: run {
        val secret = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val flags = android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        Contribution.Identity(java.util.UUID.randomUUID().toString(), android.util.Base64.encodeToString(secret, flags)).also {
            prefs.edit().putString(KEY_INSTALLATION, it.installation).putString(KEY_SECRET, it.secret).apply()
        }
    }

    private fun appInfo() = Contribution.App(updater.installedName, updater.installedBuild, Build.VERSION.RELEASE.orEmpty(), "${Build.MANUFACTURER} ${Build.MODEL}")

    /** Guarda a escolha. Desligar um interruptor também tira da fila o que ainda não tinha saído. */
    fun setConsent(basic: Boolean, trips: Boolean) {
        val was = _consent.value
        val next = Contribution.Consent(
            basic = basic, trips = basic && trips, term = Contribution.TERM,
            acceptedOn = if (!basic) "" else if (was.sendsBasic) was.acceptedOn else today(),
        )
        prefs.edit()
            .putBoolean(KEY_SEND_BASIC, next.basic).putBoolean(KEY_SEND_TRIPS, next.trips)
            .putInt(KEY_CONSENT_TERM, next.term).putString(KEY_CONSENT_DATE, next.acceptedOn)
            .putInt(KEY_CONSENT_ASKED, Contribution.TERM).apply()
        _consent.value = next
        _askConsent.value = false
        endTourDiscovery()
        if (!next.sendsBasic) contributionQueue.clear() else if (!next.sendsTrips) contributionQueue.clear(Contribution.TYPE_TRIP)
        if (!next.sendsTrips) tripSamples = null
        refreshSendDetail(null)
        if (next != was) {
            _sendStatus.value = null
            log(
                when {
                    next.sendsTrips -> "Envio à RotaLabs: dados do carro e viagens"
                    next.sendsBasic -> "Envio à RotaLabs: só os dados do carro"
                    else -> "Envio à RotaLabs: desligado"
                },
            )
        }
        if (next.sendsBasic && !was.sendsBasic) queueBasic() else flushContributions()
    }

    private fun nextBasic(consent: Contribution.Consent): Map<String, Any> = Contribution.basic(
        identity(), consent, today(), appInfo(), adapterInfo, _garage.value.vehicle, _fuelModel.value,
        _tripAverage.value, Garage.fuelSummary(_garage.value.fuel).averageKmPerLiter, lastReports.orEmpty(),
    )

    /** O envio de dados básicos como sairia agora, em texto. As leituras entram depois de uma Descoberta. */
    fun contributionPreview(): String {
        val c = _consent.value.takeIf { it.sendsBasic } ?: Contribution.Consent(true, false, Contribution.TERM, today())
        return Contribution.readable(nextBasic(c))
    }

    val hasDiscoveryToSend: Boolean get() = lastReports != null

    /** Dados do carro já entraram na fila alguma vez (hoje ou antes): a tela deixa de pedir a Descoberta. */
    private val _basicQueuedOnce = MutableStateFlow(prefs.getString(KEY_BASIC_DAY, null) != null)
    val basicQueuedOnce: StateFlow<Boolean> = _basicQueuedOnce

    /** Depois de uma Descoberta completa. No máximo dois por dia (a coleta guiada faz uma a frio e outra a quente). */
    private fun queueBasic() {
        val consent = _consent.value
        if (!consent.sendsBasic || lastReports.isNullOrEmpty()) return
        if (simulated) {
            log("Modo demonstração: os dados não são enviados")
            return
        }
        val day = today()
        val count = if (prefs.getString(KEY_BASIC_DAY, null) == day) prefs.getInt(KEY_BASIC_COUNT, 0) else 0
        if (count >= 2) return
        if (contributionQueue.add(Contribution.TYPE_BASIC, Contribution.json(nextBasic(consent)), System.currentTimeMillis())) {
            prefs.edit().putString(KEY_BASIC_DAY, day).putInt(KEY_BASIC_COUNT, count + 1).apply()
            _basicQueuedOnce.value = true
            log("Dados do carro na fila de envio")
        }
        flushContributions()
    }

    /** Depois de uma viagem gravada de pelo menos 10 minutos. No máximo uma por dia. */
    private fun queueTrip(samples: Contribution.TripSamples, durationS: Long) {
        val consent = _consent.value
        val day = today()
        if (!consent.sendsTrips || durationS < Contribution.MIN_TRIP_S || prefs.getString(KEY_TRIP_DAY, null) == day) return
        val tripId = ByteArray(8).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val id = identity()
        val app = appInfo()
        val adapter = adapterInfo
        val vehicle = _garage.value.vehicle
        // Montar e comprimir uma viagem longa leva um instante: fora da thread da tela.
        viewModelScope.launch(Dispatchers.IO) {
            val parts = Contribution.trip(id, consent, day, app, adapter, vehicle, samples, durationS, tripId)
            if (parts.isEmpty()) return@launch
            val now = System.currentTimeMillis()
            parts.forEachIndexed { i, part -> contributionQueue.add(Contribution.TYPE_TRIP, Contribution.json(part), now + i) }
            prefs.edit().putString(KEY_TRIP_DAY, day).apply()
            log("Viagem na fila de envio (${samples.size} leituras, ${parts.size} parte${if (parts.size > 1) "s" else ""})")
            // A pessoa pode ter desligado as viagens enquanto a fila era montada.
            if (!_consent.value.sendsTrips) contributionQueue.clear(Contribution.TYPE_TRIP)
            flushContributions()
        }
    }

    /** Manda o que estiver na fila, um de cada vez. Sem internet, fica para a próxima. */
    private fun flushContributions() {
        refreshSendDetail()
        if (!_consent.value.sendsBasic || _sendQueued.value == 0) return
        viewModelScope.launch(Dispatchers.IO) {
            if (!sending.tryLock()) return@launch
            var problem: String? = null
            try {
                for (file in contributionQueue.pending()) {
                    if (!_consent.value.sendsBasic) break
                    val code = uploader.send(file)
                    val now = System.currentTimeMillis()
                    val outcome = Contribution.outcome(code)
                    if (outcome != Contribution.Outcome.SENT) {
                        problem = SendStatus.problem(code, SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(now)))
                        log("Envio à RotaLabs: " + problem)
                    }
                    when (outcome) {
                        Contribution.Outcome.SENT -> {
                            val trip = file.name.contains("-${Contribution.TYPE_TRIP}-")
                            file.delete()
                            prefs.edit().putLong(KEY_LAST_SENT, now).putLong(if (trip) KEY_LAST_SENT_TRIP else KEY_LAST_SENT_BASIC, now).apply()
                            _lastSentAt.value = now
                            problem = null
                            log(if (trip) "Parte da viagem enviada à RotaLabs" else "Dados do carro enviados à RotaLabs")
                        }
                        Contribution.Outcome.DROP -> file.delete()
                        Contribution.Outcome.RETRY -> break
                    }
                }
            } finally {
                sending.unlock()
                refreshSendDetail(problem)
            }
        }
    }

    // ---------- Viagem que ficou sem fim (o app morreu com a ignição) ----------

    /**
     * Na central o app morre junto com o carro, antes de a viagem chegar ao fim. Na abertura seguinte,
     * fecha as viagens que ficaram abertas: relatório de eficiência, envio (com o aceite) e o marcador de
     * fim que faltou no arquivo. Veja [TripRecovery].
     */
    private fun recoverUnfinishedTrips() {
        val cutoff = System.currentTimeMillis() - RECOVER_DAYS * 24 * 3_600_000L
        // A lista é tirada agora, antes de qualquer conexão: a sessão que vai nascer não entra.
        val files = sessionsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".ndjson") && it.lastModified() >= cutoff }
            ?.sortedByDescending { it.name }.orEmpty()
        if (files.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            // Deixa a conexão sair na frente: ler os arquivos disputa o processador da central.
            delay(5_000L)
            var closed = 0
            var reports = 0
            var queued = false
            for (f in files) {
                runCatching {
                    val open = f.useLines { TripRecovery.open(it) } ?: return@runCatching
                    if (open.recorded) {
                        // Sem conexão ainda, o modelo pode não ter sido escolhido: o carro com perfil já basta.
                        val model = (_fuelModel.value as? FuelModel.DieselLoad) ?: if (profileActive()) FuelModel.DieselLoad() else null
                        model?.let { diesel ->
                            val acc = f.useLines { TripRecovery.report(it, open, diesel.refMm3) }
                            File(sessionsDir, ExportLayout.guidedReportName(open.startTs, TripRecovery.STEP))
                                .writeText(TripReport.text(acc, open.startTs, versionLabel()))
                            reports++
                        }
                        val consent = _consent.value
                        val demo = f.useLines { it.firstOrNull() }?.contains("\"device\":\"Simulador\"") == true
                        // Só a viagem mais nova, e só se começou depois do aceite: o que foi gravado antes não é enviado.
                        val startDay = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(open.startTs))
                        if (!queued && !demo && consent.sendsTrips && consent.acceptedOn.isNotEmpty() && startDay >= consent.acceptedOn &&
                            open.durationMs / 1000 >= Contribution.MIN_TRIP_S && prefs.getString(KEY_TRIP_DAY, null) != today()
                        ) {
                            queued = true
                            queueTrip(f.useLines { TripRecovery.samples(it, open) }, open.durationMs / 1000)
                        }
                    }
                    appendLine(f, TripRecovery.endMarker(open))
                    closed++
                }.onFailure { log("Não deu para fechar a viagem de ${f.name}: ${it.message}") }
            }
            if (closed > 0) {
                log("$closed viagem(ns) que ficaram sem fim foram fechadas" + if (reports > 0) " ($reports com relatório de eficiência)" else "")
                if (reports > 0) {
                    setGuidedDone(TripRecovery.STEP, true)
                    _tripReport.value = latestTripReport()
                }
            }
        }
    }

    /** Acrescenta uma linha a uma sessão já fechada. Se a última linha ficou cortada, começa em linha nova. */
    private fun appendLine(file: File, line: String) {
        java.io.RandomAccessFile(file, "rw").use { raf ->
            val len = raf.length()
            var prefix = ""
            if (len > 0) {
                raf.seek(len - 1)
                if (raf.read() != '\n'.code) prefix = "\n"
            }
            raf.seek(len)
            raf.write((prefix + line + "\n").toByteArray())
        }
    }

    /** "Apagar o que já enviei": desliga os envios, esvazia a fila e pede ao servidor para apagar tudo desta instalação. */
    fun deleteContributions() {
        setConsent(false, false)
        _sendStatus.value = "Apagando…"
        viewModelScope.launch {
            val id = savedIdentity()
            // Espera um envio em andamento terminar, para ele não chegar depois do pedido de apagar.
            val code = if (id == null) 404 else sending.withLock { withContext(Dispatchers.IO) { uploader.delete(id) } }
            _sendStatus.value = when (code) {
                200, 404 -> {
                    // Instalação nova se a pessoa voltar a enviar: nada liga os envios futuros aos apagados.
                    prefs.edit().remove(KEY_INSTALLATION).remove(KEY_SECRET).remove(KEY_LAST_SENT)
                        .remove(KEY_LAST_SENT_BASIC).remove(KEY_LAST_SENT_TRIP).remove(KEY_BASIC_DAY).apply()
                    _lastSentAt.value = null
                    _basicQueuedOnce.value = false
                    refreshSendDetail(null)
                    if (code == 200) "Apagado do servidor. Os envios ficaram desligados." else "Não havia nada seu no servidor. Os envios ficaram desligados."
                }
                null -> "Os envios foram desligados, mas não deu para falar com o servidor (sem internet?). Toque de novo para apagar o que já foi enviado."
                else -> "Os envios foram desligados, mas o servidor recusou o pedido (código $code). Tente de novo mais tarde."
            }
            log("Apagar dados enviados: ${code ?: "sem resposta"}")
        }
    }

    init {
        // Carro com perfil instalado antes de o app perguntar qual é o carro: preenche pelo perfil.
        PerfilMitsubishi.describe(_garage.value.vehicle).let { d -> if (d != _garage.value.vehicle) updateGarage { PerfilMitsubishi.describe(it.vehicle).let { v -> it.copy(vehicle = v) } } }
        // Lista salva por uma versão anterior: refaz os calculados (ex.: λ) sem esperar o Ao vivo ou a Descoberta.
        _liveAvailable.value.filter { it < 0x100 }.takeIf { it.isNotEmpty() }?.let { setLiveAvailable(it) }
        // Antes do serviço: sem tela, ele já nasce com "aguardando o carro" e não é desligado por engano.
        autoConnectOnStart()
        keepRunningInBackground()
        driveFloatingPanel()
    }

    /** O app subiu sem tela (a central ligou): o painel flutuante pode aparecer, como com outro app na frente. */
    fun startedWithoutScreen() {
        _appVisible.value = false
    }

    /** PIDs que o painel flutuante precisa, se ele estiver ligado. */
    private fun panelPids(): List<Int> = if (_panelEnabled.value) PanelItems.pidsToRead(_panelItems.value, _fuelModel.value) else emptyList()

    fun setAppVisible(visible: Boolean) {
        _appVisible.value = visible
        if (visible) _overlayAllowed.value = Settings.canDrawOverlays(getApplication())
    }

    fun setPanelEnabled(enabled: Boolean) {
        _panelEnabled.value = enabled
        prefs.edit().putBoolean(KEY_PANEL, enabled).apply()
    }

    fun togglePanelItem(id: Int) {
        val next = PanelItems.toggle(_panelItems.value, id, PanelItems.options(_liveAvailable.value).map { it.id })
        _panelItems.value = next
        prefs.edit().putString(KEY_PANEL_ITEMS, PanelItems.encode(next)).apply()
    }

    /** Guarda o último valor de cada PID do motor, lido pelo Ao vivo ou pela Coleta guiada. */
    private fun observeReading(kind: String, fields: Map<String, Any?>) {
        // Viagem com envio aceito: guarda a leitura com o tempo contado do começo da viagem (sem data nem hora).
        tripSamples?.let { samples ->
            val mod = fields["mod"] as? String
            val req = fields["req"] as? String
            if (mod != null && req != null && fields["status"] == "ok") {
                val t = System.currentTimeMillis() - tripStartedAt
                when (kind) {
                    "pid" -> (fields["value"] as? Double)?.let { samples.addValue(t, mod, req, it) }
                    "lid_watch" -> (fields["resp"] as? String)?.let { samples.addHex(t, mod, req, it) }
                }
            }
        }
        // Câmbio da Pajero (serviço 21): guarda a última resposta do 21 08 e do 21 02, venha de onde vier.
        if ((kind == "lid_watch" || kind == "lid_sweep") && fields["status"] == "ok") {
            val req = fields["req"] as? String
            val mod = fields["mod"]
            val wanted = (mod == Modules.TRANSMISSION.id && (req == PerfilMitsubishi.REQ_2108 || req == PerfilMitsubishi.REQ_2102)) ||
                (mod == Modules.ENGINE.id && req == PerfilMitsubishi.REQ_2103)
            if (req != null && wanted) {
                PerfilMitsubishi.hex(fields["resp"] as? String)?.let { _transmission.value = _transmission.value + (req to (it to System.currentTimeMillis())) }
                // Marcha engatada para o relatório da viagem (consumo por marcha e marcha do cruzeiro).
                if (mod == Modules.TRANSMISSION.id && req == PerfilMitsubishi.REQ_2102 && profileActive()) {
                    tripAcc?.gear(System.currentTimeMillis(), PerfilMitsubishi.gear(PerfilMitsubishi.hex(fields["resp"] as? String)))
                }
                if (req == PerfilMitsubishi.REQ_2103) rememberEcuOdometer()
            }
            return
        }
        if (kind != "pid" || fields["mod"] != Modules.ENGINE.id) return
        val pid = (fields["req"] as? String)?.takeIf { it.length == 4 }?.substring(2)?.toIntOrNull(16) ?: return
        val value = fields["value"] as? Double ?: return
        val now = System.currentTimeMillis()
        val readings = _pidReadings.value + (pid to PanelItems.Reading(value, now))
        _pidReadings.value = readings
        val sample = tripAcc?.add(now, pid, value)
        // λ estimado na chegada do MAF, com carga e rotação recentes; no corte de injeção some.
        val diesel = _fuelModel.value as? FuelModel.DieselLoad
        if (pid == 0x10 && diesel != null) {
            fun recent(p: Int) = readings[p]?.takeIf { now - it.atMillis <= LAMBDA_PAIR_MS }?.value
            val l = TripReport.lambda(value, recent(0x04), recent(0x0C), diesel.refMm3)
            _pidReadings.value = if (l != null) readings + (LiveSelection.LAMBDA to PanelItems.Reading(l, now)) else readings - LiveSelection.LAMBDA
        }
        // (o resto da função trata os PIDs do motor)
        // A cada rotação lida, soma o consumo da viagem com a vazão e a velocidade mais recentes.
        val fuel = _fuelModel.value
        if (pid == 0x0C && fuel != null) {
            val read = fuelReading(readings, now)
            val lph = fuel.litersPerHour(read)
            val speed = read(0x0D)
            if (lph != null && speed != null) {
                trip.addFlow(lph, speed, now)
                _tripAverage.value = trip.average()
                smoother.addFlow(lph, speed, now, fuel.fuelCut(read))
                _instantText.value = FuelEstimate.instantText(smoother.value(), smoother.fuelCut(), trip.average())
            }
        }
        sample?.let { recordConsumption(it) }
    }

    /**
     * Uma linha `consumo` por rotação lida na gravação da viagem: o instantâneo (cru e suavizado, o mesmo do
     * painel), a fase e a faixa. Assim a análise vê o consumo de cada momento sem refazer as contas.
     */
    private fun recordConsumption(s: TripReport.Sample) {
        val smooth = smoother.value()?.takeIf { it.second == "km/L" }?.first
        val now = System.currentTimeMillis()
        // Só valor recente; sem leitura, null (falha de leitura nunca vira zero).
        fun recent(id: Int, maxAge: Long) = _pidReadings.value[id]?.takeIf { now - it.atMillis <= maxAge }?.value
        runCatching {
            recorder?.record(
                "consumo",
                mapOf(
                    "fase" to s.phase.id, "faixa" to s.band.label, "vel" to s.speedKmh, "rpm" to s.rpm, "carga" to s.loadPct,
                    "marcha" to s.gear, "variacao_kmh_s" to s.slopeKmhPerS, "l_h" to s.litersPerHour,
                    "km_l" to s.kmPerLiter, "km_l_suave" to smooth, "media_km_l" to _tripAverage.value,
                    "pedal" to s.pedalPct, "temp_motor" to s.coolantC, "rpm_por_kmh" to s.rpmPerKmh,
                    "egr" to recent(0x2C, 5_000L), "lambda" to recent(LiveSelection.LAMBDA, 5_000L),
                ),
            )
        }
    }


    /** Mostra o painel quando o app sai da tela (Maps por cima) e há conexão; some quando o app volta. */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun driveFloatingPanel() {
        data class Live(val conn: ConnState, val busy: String?, val readings: Map<Int, PanelItems.Reading>, val volts: Double?, val visible: Boolean)
        viewModelScope.launch {
            combine(
                combine(_conn, _busy, _pidReadings, _voltage, _appVisible) { c, b, r, v, vis -> Live(c, b, r, v, vis) },
                _panelEnabled, _panelItems, _overlayAllowed, _panelDismissed,
            ) { live, enabled, items, allowed, dismissed -> Triple(live, enabled && allowed && !dismissed, items) }
                // Atualizar o painel a cada leitura redesenhava a janela dezenas de vezes por segundo.
                .sample(1000)
                .collect { (live, on, items) ->
                val connected = live.conn is ConnState.Connected || live.conn is ConnState.Connecting
                if (!on || live.visible || !connected) {
                    panel.hide()
                    return@collect
                }
                if (!panel.visible) panel.show(prefs.getInt(KEY_PANEL_X, 24), prefs.getInt(KEY_PANEL_Y, 120))
                val recording = live.busy?.startsWith(LABEL_GUIDED) == true
                val status = when {
                    live.conn is ConnState.Connecting -> "● Aguardando o carro"
                    recording -> "● Gravando · " + live.busy!!.removePrefix("$LABEL_GUIDED · ")
                    live.busy == LABEL_LIVE -> "● Ao vivo"
                    live.busy != null -> "● ${live.busy}"
                    else -> "● Conectado · sem leitura"
                }
                val readings = if (live.busy == null) emptyMap() else live.readings
                val profile = PerfilMitsubishi.ids.filter { it in items }.associateWith { id ->
                    val (v, t) = profileValue(id)
                    t ?: v?.let { Formato.leitura(it, PerfilMitsubishi.unit(id)) + " " + PerfilMitsubishi.unit(id) } ?: "—"
                }.toMutableMap()
                // Consumo instantâneo suavizado, com ▲/▼ contra a média e ∞ no corte de injeção.
                if (LiveSelection.CONSUMPTION in items && live.busy != null) _instantText.value?.let { profile[LiveSelection.CONSUMPTION] = it }
                panel.update(status, recording, PanelItems.lines(items, readings, live.volts, System.currentTimeMillis(), _tripAverage.value, profile, _fuelModel.value))
            }
        }
    }

    /**
     * Serviço em primeiro plano enquanto há adaptador conectado ou o app aguarda o carro: assim a leitura
     * e a gravação continuam com o Maps ou outro app na tela.
     */
    private fun keepRunningInBackground() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            combine(_conn, _busy, _autoStart) { c, b, auto -> serviceText(c, b, auto) }
                .distinctUntilChanged().collect { text ->
                if (text == null) ObdService.hide(app) else ObdService.show(app, text)
            }
        }
    }

    // ---------- Atualização ----------

    private val updater = Updater(app)
    private val _update = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val update: StateFlow<UpdateState> = _update
    val installedVersion: String get() = updater.installedName

    private fun carFields(): Map<String, Any?> = with(_garage.value.vehicle) {
        mapOf("make" to make, "model" to model, "year" to year, "engine" to engine, "fuel" to fuel, "displacementL" to displacementL, "transmission" to transmission)
    }

    /** Versão do app e do aparelho, gravada em toda sessão, relatório e exportação: o que mudou pode ser só a versão. */
    private fun versionFields(): Map<String, Any?> = mapOf(
        "app_version" to updater.installedName,
        "app_build" to updater.installedBuild,
        "android" to Build.VERSION.SDK_INT,
        "aparelho" to "${Build.MANUFACTURER} ${Build.MODEL}",
    )

    private fun versionLabel(): String = "versão ${updater.installedName} (build ${updater.installedBuild})"
    private var downloaded: File? = null

    /** Canal de teste: recebe cada mudança da main antes de virar versão estável. Desligado por padrão. */
    private val _testChannel = MutableStateFlow(prefs.getBoolean(KEY_TEST_CHANNEL, false))
    val testChannel: StateFlow<Boolean> = _testChannel
    private fun channel() = if (_testChannel.value) UpdateCheck.Channel.TEST else UpdateCheck.Channel.STABLE

    fun setTestChannel(on: Boolean) {
        prefs.edit().putBoolean(KEY_TEST_CHANNEL, on).apply()
        _testChannel.value = on
        // A versão vista era do outro canal.
        _latestRelease.value = null
        val s = _update.value
        if (s is UpdateState.Available || s is UpdateState.UpToDate || s is UpdateState.Failed) _update.value = UpdateState.Idle
        checkUpdate(manual = true)
    }

    /** Última versão vista no GitHub (para a aba Versão mostrar o que mudou) e quando se procurou. */
    private val _latestRelease = MutableStateFlow<UpdateCheck.Release?>(null)
    val latestRelease: StateFlow<UpdateCheck.Release?> = _latestRelease
    private val _lastCheckAt = MutableStateFlow<Long?>(null)
    val lastCheckAt: StateFlow<Long?> = _lastCheckAt
    private var lastCheckFailed = false
    val installedBuild: Long get() = updater.installedBuild
    val installedAt: Long get() = updater.installedAt

    init {
        // Depois das declarações acima: o Kotlin inicializa na ordem do arquivo.
        checkUpdate(manual = false)
        flushContributions()
        // O app pode ficar horas vivo (gravação em segundo plano): procura de novo de hora em hora.
        viewModelScope.launch {
            while (true) {
                delay(60 * 60_000L)
                checkUpdate(manual = false)
                flushContributions()
            }
        }
    }

    /**
     * Ao voltar para a tela: procura se a última busca tem mais de 15 min, ou mais de 2 min se falhou
     * (a central costuma ligar sem internet e ganhar internet depois).
     */
    private fun checkUpdateIfStale() {
        // Não mexe numa atualização em andamento (download, permissão, instalação) nem numa já encontrada.
        val s = _update.value
        if (s !is UpdateState.Idle && s !is UpdateState.UpToDate && s !is UpdateState.Failed) return
        val last = _lastCheckAt.value
        val wait = if (lastCheckFailed) 2 * 60_000L else 15 * 60_000L
        if (last == null || System.currentTimeMillis() - last >= wait) checkUpdate(manual = false)
    }

    /**
     * Procura a versão de teste no GitHub. Na abertura do app ([manual] falso) falha em silêncio:
     * a central costuma estar sem internet no carro.
     */
    fun checkUpdate(manual: Boolean) {
        val s = _update.value
        if (s is UpdateState.Checking || s is UpdateState.Downloading || s is UpdateState.Installing) return
        _update.value = UpdateState.Checking
        viewModelScope.launch {
            _update.value = try {
                val release = updater.fetchLatest(channel())
                lastCheckFailed = false
                _lastCheckAt.value = System.currentTimeMillis()
                _latestRelease.value = release
                when {
                    release == null -> if (manual) UpdateState.Failed("A versão mais nova não tem APK publicado", null) else UpdateState.Idle
                    UpdateCheck.isNewer(release, updater.installedBuild) -> UpdateState.Available(release).also {
                        log("Atualização disponível: ${release.label} (instalado build ${updater.installedBuild})")
                    }
                    else -> UpdateState.UpToDate(updater.installedBuild)
                }
            } catch (t: Throwable) {
                lastCheckFailed = true
                _lastCheckAt.value = System.currentTimeMillis()
                if (manual) UpdateState.Failed("Sem acesso ao GitHub: ${t.message ?: t.javaClass.simpleName}", null) else UpdateState.Idle
            }
        }
    }

    /** Instala a versão mais nova vista no GitHub, mesmo depois de "Depois" no aviso (aba Versão). */
    fun installLatest() {
        val latest = _latestRelease.value ?: return
        if (!UpdateCheck.isNewer(latest, updater.installedBuild)) return
        val s = _update.value
        if (s is UpdateState.Downloading || s is UpdateState.Installing) return
        _update.value = UpdateState.Available(latest)
        installUpdate()
    }

    fun installUpdate() {
        val release = when (val s = _update.value) {
            is UpdateState.Available -> s.release
            is UpdateState.NeedsPermission -> s.release
            is UpdateState.Failed -> s.release ?: return
            else -> return
        }
        if (!updater.canInstall()) {
            _update.value = UpdateState.NeedsPermission(release)
            updater.openInstallPermission()
            return
        }
        viewModelScope.launch {
            try {
                val apk = downloaded?.takeIf { it.exists() && it.name.contains("-${release.build}.") }
                    ?: updater.download(release) { p -> _update.value = UpdateState.Downloading(release, p) }.also { downloaded = it }
                _update.value = UpdateState.Installing(release)
                InstallResultReceiver.listener = { msg ->
                    log("Instalação recusada: $msg")
                    _update.value = UpdateState.Failed(
                        if ("UPDATE_INCOMPATIBLE" in msg) {
                            "A versão instalada tem outra assinatura. Desinstale o Rota.OBD uma vez e instale de novo; depois disso as atualizações seguem por aqui."
                        } else {
                            "Instalação recusada: $msg"
                        },
                        release,
                    )
                }
                log("Instalando build ${release.build}")
                updater.install(apk)
            } catch (t: Throwable) {
                _update.value = UpdateState.Failed("Não deu para baixar: ${t.message ?: t.javaClass.simpleName}", release)
            }
        }
    }

    /** Ao voltar das configurações, segue a instalação se a permissão foi dada. */
    fun onResume() {
        checkUpdateIfStale()
        flushContributions()
        val s = _update.value
        if (s is UpdateState.NeedsPermission && updater.canInstall()) installUpdate()
        // Voltou do instalador sem instalar (cancelou): oferece de novo.
        if (s is UpdateState.Installing) _update.value = UpdateState.Available(s.release)
    }

    fun dismissUpdate() {
        _update.value = UpdateState.Idle
    }

    // O log recebe uma linha por troca com o adaptador: guarda num buffer e publica no máximo 3x por segundo.
    private val logBuffer = ArrayDeque<String>()
    private var logPublishPending = false

    // ---------- Sinal de vida (diagnóstico da central) ----------

    private val aliveFile = File(app.filesDir, "vivo.txt")

    /**
     * Na central o app some sem aviso (Android 10 não guarda o motivo de um app ter sido fechado). A cada
     * 20 s o app anota a hora e o estado; na abertura seguinte, a última anotação vira uma linha nos
     * inícios: até quando ele ficou vivo, se estava com o serviço ligado e se a tela estava aberta.
     */
    private fun heartbeat() {
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                runCatching {
                    val c = when (val s = _conn.value) {
                        is ConnState.Connected -> "conectado"
                        is ConnState.Connecting -> if (s.name.contains("aguardando")) "aguardando o carro" else "conectando"
                        is ConnState.Failed -> "falha na conexão"
                        ConnState.Idle -> "sem conexão"
                    }
                    val line = listOf(
                        System.currentTimeMillis().toString(), c,
                        if (ObdService.running) "serviço ligado" else "serviço desligado",
                        if (_appVisible.value) "tela aberta" else "tela fechada",
                    ).joinToString("|")
                    aliveFile.writeText(line)
                }
                delay(20_000L)
            }
        }
    }

    private fun reportLastAlive() {
        runCatching {
            val parts = aliveFile.takeIf { it.exists() }?.readText()?.trim()?.split("|") ?: return
            val at = parts.getOrNull(0)?.toLongOrNull() ?: return
            val stamp = SimpleDateFormat("dd/MM HH:mm:ss", Locale.ROOT).format(Date(at))
            StartLog.add(getApplication(), "antes disso, vivo até $stamp (${parts.drop(1).joinToString(", ")})")
        }
    }

    init {
        // Aqui, e não no init lá de cima: o Registro só existe a partir deste ponto do arquivo.
        recoverUnfinishedTrips()
        reportLastAlive()
        heartbeat()
        StartLog.recent(getApplication(), 5).takeIf { it.isNotEmpty() }?.let { lines ->
            log("Últimos inícios do app:")
            lines.forEach { log("  $it") }
        }
    }

    /** HH:mm:ss.SSS da hora local, sem SimpleDateFormat (caro demais para uma linha por leitura). */
    private fun clock(): String {
        val now = System.currentTimeMillis()
        val local = now + java.util.TimeZone.getDefault().getOffset(now)
        val ms = (local % 1000).toInt()
        val s = (local / 1000 % 60).toInt()
        val m = (local / 60_000 % 60).toInt()
        val h = (local / 3_600_000 % 24).toInt()
        val sb = StringBuilder(12)
        fun pad(v: Int, n: Int) { var d = 10; repeat(n - 1) { if (v < d) sb.append('0'); d *= 10 }; sb.append(v) }
        pad(h, 2); sb.append(':'); pad(m, 2); sb.append(':'); pad(s, 2); sb.append('.'); pad(ms, 3)
        return sb.toString()
    }

    /** Aviso da tela para o Registro. */
    fun note(line: String) = log(line)

    private fun log(line: String) {
        synchronized(logBuffer) {
            logBuffer.addLast(clock() + " " + line)
            while (logBuffer.size > 400) logBuffer.removeFirst()
            if (logPublishPending) return
            logPublishPending = true
        }
        viewModelScope.launch {
            delay(300)
            synchronized(logBuffer) {
                logPublishPending = false
                _log.value = logBuffer.toList()
            }
        }
    }

    // ---------- Conexão ----------

    /** Conexão pedida pelo usuário (ou modo demonstração, com [found] nulo). */
    fun connect(found: FoundDevice?) {
        scanner.stop()
        stopReconnect()
        job?.cancel()
        if (found != null) {
            prefs.edit().putString(KEY_ADDRESS, found.address).putBoolean(KEY_BLE, found.ble)
                .putString(KEY_NAME, found.name).apply()
        }
        viewModelScope.launch { openConnection(found, silent = false) }
    }

    /** Abre a conexão e prepara o adaptador. Devolve true se ficou conectado. */
    private suspend fun openConnection(found: FoundDevice?, silent: Boolean): Boolean {
        autoTripSuppressed = false
        _panelDismissed.value = false
        disconnectInternal()
        val name = found?.name ?: "Simulador"
        if (!silent) _conn.value = ConnState.Connecting(name)
        simulated = found == null
        return try {
            val (l, detail) = when {
                found == null -> SimulatedLink() to "modo demonstração"
                found.ble -> BleLink(getApplication(), found.device).also {
                    it.onDisconnected = { onLinkLost() }
                    it.connect()
                }.let { it to it.describe }
                else -> ClassicLink(scanner.adapter, found.device).also {
                    it.onDisconnected = { onLinkLost() }
                    it.connect()
                } to "Bluetooth clássico (SPP)"
            }
            link = l
            currentDevice = found
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(Date())
            val rec = NdjsonRecorder(File(sessionsDir, "sessao_$stamp.ndjson"))
            recorder = rec
            // O carro informado pelo dono vai em cada sessão: é o que liga os dados a um modelo na hora de montar o perfil.
            rec.record("session", mapOf("device" to name, "link" to detail, "app" to "rota-obd", "car" to carFields()) + versionFields())
            val e = Elm327(ElmExchanger(l), ObservingRecorder(rec, ::observeReading), ::log)
            elm = e
            val info = e.initialize()
            adapterInfo = info
            _voltage.value = SleepPolicy.parseVoltage(info.voltage)
            log("Adaptador: ${info.version} | ${info.voltage} | protocolo ${info.protocol}")
            currentName = name
            currentDetail = "$detail · ${info.version} · protocolo ${info.protocol}"
            _conn.value = ConnState.Connected(name, currentDetail)
            if (found != null) startWatchdog(e)
            // Roda como operação exclusiva para não disputar o adaptador com a próxima ação do usuário.
            // Se a leitura ao vivo foi pausada pelo modo de espera, retoma depois da identificação.
            exclusive("Identificação do carro", userAction = false) {
                identifyAndCheckFuel(it)
                if (resumeLive) {
                    resumeLive = false
                    viewModelScope.launch { startLive() }
                } else if (_tourDiscoveryPending.value) {
                    // Combinada no tour da primeira abertura: começa sozinha assim que o carro é identificado.
                    viewModelScope.launch {
                        delay(500)
                        log("Descoberta combinada na primeira abertura")
                        runDiscovery(true)
                    }
                } else {
                    viewModelScope.launch {
                        delay(500)
                        maybeAutoTrip(_voltage.value)
                    }
                }
            }
            true
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            if (!silent) {
                log("Erro: ${ex.message}")
                _conn.value = ConnState.Failed(ex.message ?: ex.toString())
            }
            disconnectInternal()
            false
        }
    }

    private fun onLinkLost() {
        if (_conn.value is ConnState.Connected) {
            log("Conexão com o adaptador perdida (carro desligado ou adaptador em espera)")
            job?.cancel()
            waitForCar()
        }
    }

    /** Solta o adaptador e tenta reconectar de tempos em tempos, até o carro ligar de novo. */
    private fun waitForCar() {
        val device = currentDevice ?: return
        // O que estava rodando acabou de ser cancelado: espera ele fechar (a viagem grava o marcador de fim
        // e o relatório ao parar) antes de fechar o arquivo da sessão.
        val running = job
        viewModelScope.launch {
            withTimeoutOrNull(3_000L) { running?.join() }
            disconnectInternal()
            _conn.value = ConnState.Connecting("${device.name} · aguardando o carro ligar")
            startReconnect(device)
        }
    }

    private fun startReconnect(device: FoundDevice) {
        if (reconnectJob?.isActive == true) return
        reconnectJob = viewModelScope.launch {
            var wait = 20_000L
            while (isActive) {
                delay(wait)
                if (openConnection(device, silent = true)) {
                    log("Reconectado a ${device.name}")
                    return@launch
                }
                wait = minOf(wait + 10_000L, 60_000L)
            }
        }
    }

    private fun stopReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
    }

    /** Ao abrir o app, conecta sozinho ao último adaptador usado (se a permissão já foi dada). */
    private fun autoConnectOnStart() {
        val address = prefs.getString(KEY_ADDRESS, null) ?: return
        val adapter = scanner.adapter ?: return
        val permission = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.BLUETOOTH
        if (ContextCompat.checkSelfPermission(getApplication(), permission) != PackageManager.PERMISSION_GRANTED) return
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: return
        val found = FoundDevice(
            device, prefs.getString(KEY_NAME, null) ?: address, address,
            ble = prefs.getBoolean(KEY_BLE, true), rssi = null,
        )
        currentDevice = found
        viewModelScope.launch {
            _conn.value = ConnState.Connecting("${found.name} · aguardando o carro ligar")
            if (!openConnection(found, silent = true)) startReconnect(found)
        }
    }

    /**
     * Vigia o motor pela tensão lida no próprio adaptador (ATRV, sem tráfego no carro).
     * Motor desligado: pausa leituras contínuas e, depois, solta o adaptador para ele dormir.
     */
    private fun startWatchdog(e: Elm327) {
        watchdog?.cancel()
        quiet = false
        val policy = SleepPolicy(System.currentTimeMillis())
        sleepPolicy = policy
        _sleepMode.value = SleepPolicy.Mode.ACTIVE
        watchdog = viewModelScope.launch {
            while (isActive) {
                delay(if (quiet) 60_000L else 30_000L)
                val volts = SleepPolicy.parseVoltage(e.raw("ATRV", 1500))
                if (volts != null) _voltage.value = volts
                val mode = policy.observe(System.currentTimeMillis(), volts)
                _sleepMode.value = mode
                // Ligou o motor depois de conectar (ex.: conectou só com a ignição): começa a gravar a viagem.
                if (mode == SleepPolicy.Mode.ACTIVE) maybeAutoTrip(volts)
                when (mode) {
                    SleepPolicy.Mode.ACTIVE -> if (quiet) {
                        quiet = false
                        log("Motor ligado (%.1f V): leituras retomadas".format(Locale.ROOT, volts ?: 0.0))
                        _conn.value = ConnState.Connected(currentName, currentDetail)
                        if (resumeLive) {
                            resumeLive = false
                            startLive()
                        }
                    }
                    SleepPolicy.Mode.QUIET -> if (!quiet) {
                        quiet = true
                        log("Motor desligado (%.1f V): leituras pausadas para não manter o carro acordado".format(Locale.ROOT, volts ?: 0.0))
                        _conn.value = ConnState.Connected(currentName, "$currentDetail · motor desligado, leituras pausadas")
                        if (jobLabel == LABEL_LIVE || jobLabel?.startsWith(LABEL_LID) == true || guidedWatchRunning()) {
                            resumeLive = jobLabel == LABEL_LIVE
                            job?.cancel()
                        }
                    }
                    SleepPolicy.Mode.RELEASE -> {
                        log("Liberando o adaptador para entrar em espera")
                        job?.cancel()
                        waitForCar()
                        return@launch
                    }
                }
            }
        }
    }

    fun disconnect() {
        stopReconnect()
        job?.cancel()
        prefs.edit().remove(KEY_ADDRESS).apply()
        resumeLive = false
        viewModelScope.launch {
            disconnectInternal()
            _conn.value = ConnState.Idle
        }
    }

    private suspend fun disconnectInternal() {
        watchdog?.cancel()
        watchdog = null
        _sleepMode.value = null
        runCatching { link?.close() }
        runCatching { recorder?.close() }
        link = null
        elm = null
        recorder = null
        _busy.value = null
    }

    /** Roda uma operação por vez; a nova cancela a anterior. */
    private fun exclusive(label: String, userAction: Boolean = true, block: suspend (Elm327) -> Unit) {
        val e = elm ?: run { log("Conecte ao adaptador primeiro"); return }
        if (userAction) sleepPolicy?.touch(System.currentTimeMillis())
        val previous = job
        job = viewModelScope.launch {
            previous?.cancel()
            previous?.join()
            _busy.value = label
            jobLabel = label
            try {
                block(e)
            } catch (ex: CancellationException) {
                log("$label interrompido")
            } catch (ex: Exception) {
                log("$label falhou: ${ex.message}")
            } finally {
                if (_busy.value == label) _busy.value = null
                if (jobLabel == label) jobLabel = null
            }
        }
    }

    fun stop() {
        resumeLive = false
        // Parou de propósito: a gravação automática só volta na próxima conexão.
        autoTripSuppressed = true
        endTourDiscovery()
        job?.cancel()
    }

    // ---------- Gravação automática da viagem ----------


    fun setAutoStart(on: Boolean) {
        _autoStart.value = on
        prefs.edit().putBoolean(ObdService.KEY_AUTO_START, on).apply()
        log(if (on) "Iniciar junto com a central: ligado" else "Iniciar junto com a central: desligado")
    }

    fun setAutoTrip(on: Boolean) {
        _autoTrip.value = on
        prefs.edit().putBoolean(KEY_AUTO_TRIP, on).apply()
        if (on) maybeAutoTrip(_voltage.value)
    }

    /**
     * Com o adaptador conectado, o motor ligado (alternador carregando) e nada rodando, começa sozinho a
     * gravação da viagem da Coleta guiada. Assim toda viagem vira dado, sem tocar na central.
     */
    private fun maybeAutoTrip(volts: Double?) {
        if (!_autoTrip.value || autoTripSuppressed) return
        if (_conn.value !is ConnState.Connected || _busy.value != null || job?.isActive == true) return
        if (volts == null || volts < AUTO_TRIP_VOLTS) return
        val step = GuidedCollection.step("viagem") ?: return
        log("Gravação automática da viagem (motor ligado, %.1f V)".format(Locale.ROOT, volts))
        runGuidedStep(step)
    }

    // ---------- Leituras ----------

    fun runDiscovery(sweep21: Boolean) = exclusive("Descoberta") { e ->
        discover(e, sweep21, "relatorio_${System.currentTimeMillis()}.md")
    }

    /** LIDs do serviço 21 que responderam na última Descoberta completa (guardados entre sessões). */
    private fun knownLids(): Map<Module, List<Int>>? {
        val raw = prefs.getString(KEY_KNOWN_LIDS, null) ?: return null
        val byId = listOf(Modules.ENGINE, Modules.TRANSMISSION).associateBy { it.id }
        val map = raw.split(';').mapNotNull { part ->
            val (id, list) = part.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
            val m = byId[id] ?: return@mapNotNull null
            m to list.split(',').mapNotNull { it.toIntOrNull(16) }
        }.toMap()
        return map.takeIf { it.isNotEmpty() }
    }

    private suspend fun discover(e: Elm327, sweep21: Boolean, reportName: String, fast: Boolean = false) {
        _report.value = null
        _progress.value = 0f
        val reports = Discovery(e, recorder!!) { step, fraction ->
            _progress.value = fraction
            _step.value = step
            log(step)
        }.run(sweepService21 = sweep21, knownLids = if (fast) knownLids() else null)
        lastReports = reports
        engineSupported = reports.firstOrNull { it.module == Modules.ENGINE }?.supportedPids
        engineSupported?.let { setLiveAvailable(it) }
        _lidsFound.value = reports.associate { r ->
            r.module to r.lids.filter { it.result is ObdResult.Ok }.map { it.lid }
        }.filterValues { it.isNotEmpty() }
        if (sweep21 && !fast) {
            val found = _lidsFound.value
            if (found.isNotEmpty()) {
                prefs.edit().putString(KEY_KNOWN_LIDS, found.entries.joinToString(";") { (m, l) -> m.id + ":" + l.joinToString(",") { "%02X".format(it) } }).apply()
            }
        }
        val text = Discovery.textReport(adapterInfo, reports, versionLabel(), _garage.value.vehicle.description)
        File(sessionsDir, reportName).writeText(text)
        _report.value = text
        _step.value = null
        // Só a Descoberta completa vai para o envio: a rápida relê apenas o que já se conhece.
        if (sweep21 && !fast) {
            endTourDiscovery()
            queueBasic()
        }
    }

    /** Marca ou desmarca um dado do Ao vivo; vale na hora, inclusive com a leitura em andamento. */
    fun setLiveSelected(id: Int, selected: Boolean) {
        val current = _liveSelection.value.toMutableSet()
        if (selected) current.add(id) else current.remove(id)
        val ordered = LiveSelection.order(current)
        _liveSelection.value = ordered
        prefs.edit().putString(KEY_LIVE_SELECTION, LiveSelection.encode(ordered)).apply()
    }

    private fun setLiveAvailable(supported: List<Int>) {
        val fuel = chooseFuelModel(supported)
        _fuelModel.value = fuel
        val available = LiveSelection.order(LiveSelection.available(supported, fuel) + (if (profileActive()) PerfilMitsubishi.ids else emptyList()))
        // Na primeira vez que o perfil da Pajero aparece, marca câmbio e marcha mesmo em quem já tinha escolhido os dados.
        if (profileActive() && !prefs.getBoolean(KEY_PROFILE_OFFERED, false)) {
            LiveSelection.decode(prefs.getString(KEY_LIVE_SELECTION, null))?.let { saved ->
                prefs.edit().putString(KEY_LIVE_SELECTION, LiveSelection.encode(saved + PerfilMitsubishi.autoSelect)).apply()
            }
            prefs.edit().putBoolean(KEY_PROFILE_OFFERED, true).apply()
        }
        _liveAvailable.value = available
        prefs.edit().putString(KEY_LIVE_AVAILABLE, LiveSelection.encode(available)).apply()
        _liveSelection.value = LiveSelection.effective(LiveSelection.decode(prefs.getString(KEY_LIVE_SELECTION, null)), available)
    }

    fun startLive() = exclusive(LABEL_LIVE) { e ->
        val supported = engineSupported ?: e.supportedPids(Modules.ENGINE).also { engineSupported = it }
        setLiveAvailable(supported)
        if (_liveAvailable.value.isEmpty()) {
            log("O motor não informou PIDs padrão com fórmula conhecida")
            return@exclusive
        }
        val raw = HashMap<Int, Pair<ObdResult, Double?>>()
        fun status(r: ObdResult?, v: Double?): String? = when {
            v != null -> null
            r == null -> null
            r is ObdResult.Ok -> "não decodificada · ${r.hex}"
            else -> Discovery.describe(r)
        }
        fun publish(selected: List<Int>) {
            _live.value = selected.map { id ->
                val d = LiveSelection.derived[id]
                if (d != null) {
                    val (value, unit) = when (id) {
                        LiveSelection.BOOST -> LiveSelection.boostBar(raw[0x0B]?.second, raw[0x33]?.second) to d.unit
                        LiveSelection.CONSUMPTION -> smoother.value() ?: (null to d.unit)
                        LiveSelection.TRIP_AVG -> _tripAverage.value to d.unit
                        LiveSelection.LAMBDA -> _pidReadings.value[LiveSelection.LAMBDA]?.takeIf { System.currentTimeMillis() - it.atMillis <= 10_000 }?.value to d.unit
                        else -> null to d.unit
                    }
                    val missing = LiveSelection.needs(id, _fuelModel.value).orEmpty().firstOrNull { raw[it]?.second == null }
                    val cut = id == LiveSelection.CONSUMPTION && smoother.fuelCut()
                    LiveValue(
                        id, d.name, unit, value, if (value == null && missing != null) status(raw[missing]?.first, null) else null,
                        text = if (cut) "∞" else null,
                    )
                } else if (id in PerfilMitsubishi.ids) {
                    val (value, text) = profileValue(id)
                    LiveValue(id, LiveSelection.name(id), LiveSelection.unit(id), value, text = text)
                } else {
                    val (r, v) = raw[id] ?: (null to null)
                    LiveValue(id, LiveSelection.name(id), LiveSelection.unit(id), LiveSelection.shown(id, v), status(r, v))
                }
            }
        }
        // Rápidos a cada volta; lentos (temperaturas, nível) a cada 10 voltas.
        val slow = setOf(0x05, 0x0F, 0x1F, 0x21, 0x2F, 0x30, 0x31, 0x33, 0x46, 0x52, 0x5C, 0x63)
        var round = 0
        while (kotlin.coroutines.coroutineContext.isActive) {
            val selected = _liveSelection.value
            // O nível do tanque é lido mesmo desmarcado: alimenta a detecção de abastecimento.
            val reads = LiveSelection.pidsToRead(selected, _fuelModel.value) + panelPids().filter { it in supported } +
                (if (FUEL_LEVEL_PID in supported) listOf(FUEL_LEVEL_PID) else emptyList())
            publish(selected)
            for (p in reads.distinct()) {
                if (p in slow && round % 10 != 0 && raw.containsKey(p)) continue
                val (r, v) = e.readPid(Modules.ENGINE, p)
                raw[p] = r to v
                if (p == FUEL_LEVEL_PID && v != null) {
                    val stored = _garage.value.lastFuelLevelPct
                    if (stored == null || kotlin.math.abs(v - stored) >= 1.0) recordFuelLevel(v)
                }
                publish(_liveSelection.value)
            }
            // Câmbio da Pajero: a cada 3 voltas lê o 21 08 (fluido, alavanca) e o 21 02 (marcha), se estiverem
            // no Ao vivo ou no painel. Trocar de módulo custa dois comandos, por isso não vai a cada volta.
            val wantProfile = (selected + (if (_panelEnabled.value) _panelItems.value else emptyList())).any { it in PerfilMitsubishi.ids }
            val wanted = selected + (if (_panelEnabled.value) _panelItems.value else emptyList())
            if (wantProfile && profileActive() && round % 3 == 0 && (PerfilMitsubishi.ATF in wanted || PerfilMitsubishi.GEAR in wanted)) {
                e.request(Modules.TRANSMISSION, PerfilMitsubishi.REQ_2108, 1000, kind = "lid_watch")
                e.request(Modules.TRANSMISSION, PerfilMitsubishi.REQ_2102, 1000, kind = "lid_watch")
                publish(_liveSelection.value)
            }
            if (PerfilMitsubishi.ODO in wanted && profileActive() && round % 20 == 0) {
                e.request(Modules.ENGINE, PerfilMitsubishi.REQ_2103, 1000, kind = "lid_watch")
                publish(_liveSelection.value)
            }
            if (reads.isEmpty()) delay(500)
            round++
        }
    }

    fun readDtcs() = exclusive("Leitura de falhas") { e ->
        _dtcs.value = e.readDtcs(Modules.ENGINE) + e.readDtcs(Modules.TRANSMISSION)
    }

    fun clearDtcs(module: Module) = exclusive("Limpeza de falhas") { e ->
        // Lê antes de apagar: depois da limpeza o módulo não guarda mais o que havia.
        val reads = e.readDtcs(module).filter { it.mode == "03" || it.mode == "07" }
        // Leitura sem resposta não é "sem códigos": não dá para saber o que foi apagado.
        val readFailed = reads.any { it.codes == null }
        val before = reads.flatMap { it.codes.orEmpty() }.distinct()
        val r = e.clearDtcs(module)
        val described = before.joinToString("; ") { "$it ${DtcCatalog.describe(it).summary()}" }
        val what = when {
            before.isNotEmpty() -> "apagados: $described" + if (readFailed) " (leitura incompleta)" else ""
            readFailed -> "não foi possível ler os códigos antes"
            else -> "não havia códigos"
        }
        log("Limpeza em ${module.name}: ${Discovery.describe(r)} · $what")
        _lastCleared.value = ClearedCodes(module, before, System.currentTimeMillis(), r is ObdResult.Ok, readFailed)
        delay(500)
        _dtcs.value = e.readDtcs(Modules.ENGINE) + e.readDtcs(Modules.TRANSMISSION)
    }

    /** Lê um identificador do serviço 21 repetidamente e marca quais bytes mudam. */
    fun watchLid(module: Module, lid: Int) = exclusive(LABEL_LID + "%02X".format(lid)) { e ->
        var w = LidWatch(module, lid)
        _watch.value = w
        while (kotlin.coroutines.coroutineContext.isActive) {
            val r = e.request(module, "21%02X".format(lid), 1000, kind = "lid_watch")
            if (r is ObdResult.Ok) {
                val b = r.bytes
                if (w.bytes.size != b.size) {
                    w = w.copy(
                        bytes = b, changeCount = IntArray(b.size), min = b.copyOf(), max = b.copyOf(),
                    )
                }
                val changes = w.changeCount.copyOf()
                val min = w.min.copyOf()
                val max = w.max.copyOf()
                for (i in b.indices) {
                    if (b[i] != w.bytes[i]) changes[i]++
                    if (b[i] < min[i]) min[i] = b[i]
                    if (b[i] > max[i]) max[i] = b[i]
                }
                w = w.copy(bytes = b, changeCount = changes, min = min, max = max, samples = w.samples + 1, last = "ok")
            } else {
                w = w.copy(last = Discovery.describe(r))
            }
            _watch.value = w
            delay(100)
        }
    }

    // ---------- Coleta guiada ----------

    private fun guidedWatchRunning(): Boolean =
        jobLabel?.startsWith(LABEL_GUIDED) == true &&
            _guidedRun.value?.let { GuidedCollection.step(it.stepId)?.action } is GuidedCollection.Action.Watch

    fun setGuidedDone(stepId: String, done: Boolean) {
        val next = if (done) _guidedDone.value + stepId else _guidedDone.value - stepId
        _guidedDone.value = next
        prefs.edit().putStringSet(KEY_GUIDED_DONE, next).apply()
    }

    /** Começa uma coleta nova: desmarca os passos. O que já foi gravado continua nas sessões. */
    fun resetGuided() {
        _guidedDone.value = emptySet()
        prefs.edit().remove(KEY_GUIDED_DONE).apply()
    }

    /** Roda um passo, gravando um marcador `coleta` no início e outro no fim da sessão. */
    fun runGuidedStep(step: GuidedCollection.Step) {
        val action = step.action
        if (action is GuidedCollection.Action.Manual) {
            setGuidedDone(step.id, true)
            return
        }
        // O Ao vivo não volta sozinho por cima de um passo (ex.: motor liga entre o 1º e o 2º passo).
        resumeLive = false
        exclusive("$LABEL_GUIDED · ${step.title}") { e ->
            val rec = recorder
            val started = System.currentTimeMillis()
            _guidedRun.value = GuidedRun(step.id, started)
            val openEnded = action is GuidedCollection.Action.Watch && action.durationSec == null
            // O relatório de eficiência usa o modelo do diesel (carga × volume de referência): só nos carros com perfil.
            val diesel = _fuelModel.value as? FuelModel.DieselLoad
            tripAcc = if (openEnded && diesel != null) TripReport.Accumulator(diesel.refMm3) else null
            tripStartedAt = started
            tripSamples = if (openEnded && _consent.value.sendsTrips && !simulated) Contribution.TripSamples() else null
            runCatching {
                rec?.record(ExportLayout.MARKER_KIND, mapOf("event" to ExportLayout.EVENT_START, "step" to step.id, "title" to step.title) + versionFields())
            }
            log("Coleta guiada: ${step.title}")
            var status = "interrompido"
            try {
                when (action) {
                    // Depois da primeira Descoberta completa, as da coleta leem só os LIDs que já responderam.
                    is GuidedCollection.Action.Discovery ->
                        discover(e, true, ExportLayout.guidedReportName(started, step.id), fast = !action.full && knownLids() != null)
                    is GuidedCollection.Action.Watch -> watchReads(e, action)
                    GuidedCollection.Action.Manual -> Unit
                }
                status = "concluído"
                setGuidedDone(step.id, true)
            } finally {
                // A gravação da viagem não tem duração: termina quando para, e vale se gravou ao menos 1 minuto.
                if (openEnded && System.currentTimeMillis() - started >= 60_000L) {
                    status = "gravado"
                    setGuidedDone(step.id, true)
                    tripAcc?.let { writeTripReport(it, started, step.id) }
                }
                tripAcc = null
                val samples = tripSamples
                tripSamples = null
                if (openEnded && samples != null) runCatching { queueTrip(samples, (System.currentTimeMillis() - started) / 1000) }
                runCatching {
                    rec?.record(ExportLayout.MARKER_KIND, mapOf("event" to ExportLayout.EVENT_END, "step" to step.id, "status" to status))
                }
                if (openEnded) _live.value = emptyList()
                log("Coleta guiada: ${step.title} · $status")
                _guidedRun.value = null
            }
        }
    }

    /** Grava o relatório de eficiência da viagem ao lado da sessão (entra na pasta do passo no .zip). */
    private fun writeTripReport(acc: TripReport.Accumulator, started: Long, stepId: String, quiet: Boolean = false) {
        runCatching {
            val text = TripReport.text(acc, started, versionLabel())
            File(sessionsDir, ExportLayout.guidedReportName(started, stepId)).writeText(text)
            _tripReport.value = text
            if (!quiet) log("Relatório de eficiência da viagem gravado")
        }.onFailure { log("Não deu para gravar o relatório da viagem: ${it.message}") }
    }

    /** Monta o Ao vivo a partir das leituras da gravação da viagem: só o que ela está lendo aparece. */
    private fun publishTripView() {
        val now = System.currentTimeMillis()
        val r = _pidReadings.value
        fun fresh(p: Int) = r[p]?.takeIf { now - it.atMillis <= PanelItems.STALE_MS }?.value
        _live.value = _liveSelection.value.mapNotNull { id ->
            val name = LiveSelection.name(id)
            when (id) {
                LiveSelection.BOOST -> LiveSelection.boostBar(fresh(0x0B), fresh(0x33))?.let { LiveValue(id, name, "bar", it) }
                LiveSelection.CONSUMPTION -> smoother.value()?.let { (v, u) -> LiveValue(id, name, u, v, text = if (smoother.fuelCut()) "∞" else null) }
                LiveSelection.TRIP_AVG -> LiveValue(id, name, "km/L", _tripAverage.value)
                LiveSelection.LAMBDA -> fresh(LiveSelection.LAMBDA)?.let { LiveValue(id, name, "λ", it) }
                in PerfilMitsubishi.ids -> profileValue(id).let { (v, t) -> if (v == null && t == null) null else LiveValue(id, name, LiveSelection.unit(id), v, text = t) }
                else -> fresh(id)?.let { LiveValue(id, name, LiveSelection.unit(id), LiveSelection.shown(id, it)) }
            }
        }
    }

    /** Lê as leituras do passo em rodízio até o tempo acabar (ou até parar, se não houver tempo). */
    private suspend fun watchReads(e: Elm327, a: GuidedCollection.Action.Watch) {
        val start = System.currentTimeMillis()
        var samples = 0
        // Rodízio: todos os LIDs que responderam na última Descoberta completa, fora os fixos do passo.
        val fixed = a.reads.toSet()
        val rotation = if (a.rotateKnown <= 0) emptyList() else
            knownLids().orEmpty().flatMap { (m, lids) -> lids.map { GuidedCollection.Read(m, 0x21, it) } }.filter { it !in fixed }
        var rotIdx = 0
        var lastDtcMs = 0L
        var lastReportMs = start
        while (kotlin.coroutines.coroutineContext.isActive) {
            if (a.durationSec != null && System.currentTimeMillis() - start >= a.durationSec * 1000L) break
            val acc = tripAcc
            if (a.durationSec == null && acc != null) {
                val now = System.currentTimeMillis()
                // Códigos do motor: para saber em que momento (velocidade, carga, EGR, temperatura) um P2426 aparece.
                if (now - lastDtcMs >= TRIP_DTC_EVERY_MS) {
                    lastDtcMs = now
                    for (d in e.readDtcs(Modules.ENGINE, listOf("03", "07"))) acc.dtcs(System.currentTimeMillis(), d.mode, d.codes)
                }
                // O relatório não depende de a gravação terminar direito (a central pode desligar no meio).
                val run = _guidedRun.value
                if (run != null && now - lastReportMs >= TRIP_REPORT_EVERY_MS) {
                    lastReportMs = now
                    writeTripReport(acc, run.startedAt, run.stepId, quiet = true)
                }
            }
            // Na viagem, o que está marcado no painel flutuante também é lido, para ele não mostrar "—".
            val extra = if (a.durationSec != null) emptyList() else {
                val have = a.reads.filter { it.service == 0x01 && it.module == Modules.ENGINE }.map { it.id }.toSet()
                val supported = engineSupported
                // O que o consumo deste carro precisa (vazão, MAF, coletor) também entra, mesmo fora da lista do passo.
                (panelPids() + _fuelModel.value?.needs.orEmpty()).distinct().filter { it !in have && (supported == null || it in supported) }
                    .map { GuidedCollection.Read(Modules.ENGINE, 0x01, it) }
            }
            val rotated = if (rotation.isEmpty()) emptyList() else
                List(minOf(a.rotateKnown, rotation.size)) { rotation[(rotIdx + it) % rotation.size] }.also { rotIdx = (rotIdx + it.size) % rotation.size }
            // Na viagem, carga, rotação e velocidade entram a cada 3 leituras: o consumo instantâneo fica com
            // cerca de 1 s de atraso em vez de uma volta inteira (~3 s).
            // PID padrão que o motor não informa não é pedido: cada um custaria uma espera por volta em outro carro.
            val supportedNow = engineSupported
            // Lista vazia (motor não respondeu ao 0100) conta como desconhecida: lê tudo, como antes.
            // Na viagem (gravada sozinha em qualquer carro), os LIDs fixos do câmbio da Pajero só vão para quem os conhece.
            val wanted = if (a.durationSec == null) GuidedCollection.tripReads(a.reads, profileActive(), knownLids()) else a.reads
            val all = wanted.filter { it.service != 0x01 || supportedNow.isNullOrEmpty() || it.id in supportedNow } + extra + rotated
            val core = if (a.durationSec == null) all.filter { it.service == 0x01 && it.id in FAST_PIDS } else emptyList()
            val seq = if (core.isEmpty()) all else (all - core.toSet()).chunked(3).flatMap { core + it }.ifEmpty { core }
            for ((i, r) in seq.withIndex()) {
                if (r.service == 0x01) e.readPid(r.module, r.id) else e.request(r.module, r.hex, 1000, kind = "lid_watch")
                samples++
                // Na viagem, o Ao vivo mostra o que a gravação está lendo (cerca de 1x por segundo).
                if (a.durationSec == null && core.isNotEmpty() && i % (core.size + 3) == core.size - 1) publishTripView()
            }
            if (a.durationSec == null) publishTripView()
            _guidedRun.value = _guidedRun.value?.copy(samples = samples)
            delay(50)
        }
    }

    /** Quantos arquivos estão gravados e quanto ocupam. Nada é apagado sozinho. */
    fun storedData(): Pair<Int, Long> {
        val files = sessionsDir.listFiles().orEmpty().filter { it.isFile }
        return files.size to files.sumOf { it.length() }
    }

    // ---------- Garagem ----------

    private fun updateGarage(change: (GarageData) -> GarageData) {
        // Atômico: a leitura do carro (contador de km, nível do tanque) também altera a Garagem, fora da tela.
        val next = _garage.updateAndGet(change)
        viewModelScope.launch(Dispatchers.IO) { garageStore.save(next) }
    }

    /** Salva o formulário do carro sem desfazer o contador da central lido enquanto ele estava aberto. */
    fun updateVehicle(v: Vehicle) {
        updateGarage { it.copy(vehicle = v.copy(ecuOdometerKm = it.vehicle.ecuOdometerKm)) }
        refreshLiveAvailable()
    }

    /** Combustível, cilindrada ou calibração mudaram: o consumo pode passar a existir, sumir ou trocar de conta. */
    private fun refreshLiveAvailable() {
        (engineSupported ?: _liveAvailable.value.filter { it < 0x100 }).takeIf { it.isNotEmpty() }?.let { setLiveAvailable(it) }
    }
    fun saveFuel(e: FuelEntry) = updateGarage { d -> d.copy(fuel = d.fuel.filterNot { it.id == e.id } + e) }
    fun deleteFuel(id: String) = updateGarage { d -> d.copy(fuel = d.fuel.filterNot { it.id == id }) }
    fun saveItem(i: MaintenanceItem) = updateGarage { d ->
        val idx = d.items.indexOfFirst { it.id == i.id }
        d.copy(items = if (idx < 0) d.items + i else d.items.toMutableList().also { it[idx] = i })
    }
    fun deleteItem(id: String) = updateGarage { d -> d.copy(items = d.items.filterNot { it.id == id }) }
    fun addRecord(r: MaintenanceRecord) = updateGarage { d -> d.copy(records = d.records + r) }
    fun deleteRecord(id: String) = updateGarage { d -> d.copy(records = d.records.filterNot { it.id == id }) }
    fun dismissRefuel() {
        _refuel.value = null
    }

    // ---------- Vencimentos ----------

    private fun updateDeadlines(change: (List<Deadline>) -> List<Deadline>) {
        val next = change(_deadlines.value)
        _deadlines.value = next
        viewModelScope.launch(Dispatchers.IO) { deadlineStore.save(next) }
    }

    fun saveDeadline(d: Deadline) = updateDeadlines { list ->
        val idx = list.indexOfFirst { it.id == d.id }
        if (idx < 0) list + d else list.toMutableList().also { it[idx] = d }
    }
    fun deleteDeadline(id: String) = updateDeadlines { list -> list.filterNot { it.id == id } }
    fun renewDeadline(id: String) = updateDeadlines { list -> list.map { if (it.id == id) Deadlines.renew(it) else it } }

    /** Ao conectar: preenche chassi e calibração se estiverem vazios e confere o nível do tanque. */
    private suspend fun identifyAndCheckFuel(e: Elm327) {
        val info = e.vehicleInfo(Modules.ENGINE)
        val v = _garage.value.vehicle
        val vin = v.vin.ifBlank { info["VIN"].orEmpty() }
        val cal = v.calibration.ifBlank { info["Calibração"].orEmpty() }
        if (vin != v.vin || cal != v.calibration) {
            updateGarage { it.copy(vehicle = PerfilMitsubishi.describe(it.vehicle.copy(vin = vin, calibration = cal))) }
            log("Carro identificado: chassi $vin, calibração $cal")
            refreshLiveAvailable()
        }
        // Na primeira conexão o app ainda não sabe o que o motor informa: sem isso a gravação automática da viagem
        // começaria sem consumo e com o Ao vivo vazio até alguém abrir o Ao vivo ou rodar a Descoberta.
        if (engineSupported == null) {
            e.supportedPids(Modules.ENGINE).takeIf { it.isNotEmpty() }?.let { engineSupported = it; setLiveAvailable(it) }
        }
        // Pajero: lê o contador de km da central a cada conexão, para o hodômetro da Garagem andar sozinho.
        if (PerfilMitsubishi.active(cal)) e.request(Modules.ENGINE, PerfilMitsubishi.REQ_2103, 1000, kind = "lid_watch")
        val (_, level) = e.readPid(Modules.ENGINE, FUEL_LEVEL_PID)
        if (level != null) recordFuelLevel(level) else log("A ECU não informa o nível do tanque (PID 2F)")
    }

    /** Guarda o contador de km da central na Garagem (grava o arquivo só quando muda, ~1 vez por km). */
    private fun rememberEcuOdometer() {
        if (!profileActive()) return
        val km = PerfilMitsubishi.odometer(_transmission.value[PerfilMitsubishi.REQ_2103]?.first) ?: return
        if (km == _garage.value.vehicle.ecuOdometerKm) return
        updateGarage { it.copy(vehicle = it.vehicle.copy(ecuOdometerKm = km)) }
    }

    private fun recordFuelLevel(level: Double) {
        val previous = _garage.value.lastFuelLevelPct
        if (Garage.looksLikeRefuel(previous, level) && _refuel.value == null) {
            val tank = _garage.value.vehicle.tankLiters
            _refuel.value = RefuelPrompt(previous!!, level, tank?.let { (level - previous) / 100.0 * it })
            log("Tanque subiu de %.0f%% para %.0f%%".format(Locale.ROOT, previous, level))
        }
        updateGarage { it.copy(lastFuelLevelPct = level, lastFuelLevelAt = System.currentTimeMillis()) }
    }

    /** Junta tudo num .zip organizado por categoria (veja [ExportLayout]) para compartilhar. */
    fun exportZip(): File {
        val out = File(getApplication<Application>().cacheDir, "rota-obd-sessoes.zip")
        val files = sessionsDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        val markers = mutableListOf<ExportLayout.Marker>()
        ZipOutputStream(out.outputStream()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            for (f in listOf(garageFile, deadlinesFile) + files) {
                if (!f.exists()) continue
                zip.putNextEntry(ZipEntry(ExportLayout.entryFor(f.name)))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            for (f in files.filter { it.name.endsWith(".ndjson") }) {
                markers += f.useLines { lines -> lines.mapNotNull(ExportLayout::marker).toList() }
                val parts = f.useLines { ExportLayout.splitByStep(it) }
                for ((step, lines) in parts) {
                    put("${ExportLayout.stepFolder(step)}/${f.name}", lines.joinToString("\n", postfix = "\n").toByteArray())
                }
            }
            StartLog.file(getApplication()).takeIf { it.exists() }?.let { put(StartLog.FILE, it.readBytes()) }
            put("LEIA-ME.txt", ExportLayout.readme(markers, versionLabel(), _garage.value.vehicle.description).toByteArray())
        }
        return out
    }

    companion object {
        const val FUEL_LEVEL_PID = 0x2F
        private const val LABEL_LIVE = "Ao vivo"
        private const val LABEL_LID = "Explorar 21"
        const val LABEL_GUIDED = "Coleta guiada"
        private const val KEY_PANEL = "painel_flutuante"
        private const val KEY_KNOWN_LIDS = "lids_conhecidos"
        private const val KEY_TEST_CHANNEL = "canal_de_teste"
        private const val KEY_CAR_ASKED = "carro_perguntado"
        private const val KEY_TOUR_DISCOVERY_ASKED = "tour_descoberta_perguntada"
        private const val KEY_TOUR_DISCOVERY_PENDING = "tour_descoberta_pendente"
        private const val KEY_SEND_BASIC = "envio_basico"
        private const val KEY_SEND_TRIPS = "envio_viagens"
        private const val KEY_CONSENT_TERM = "envio_termo"
        private const val KEY_CONSENT_DATE = "envio_aceito_em"
        private const val KEY_CONSENT_ASKED = "envio_perguntado_termo"
        private const val KEY_INSTALLATION = "envio_instalacao"
        private const val KEY_SECRET = "envio_segredo"
        private const val KEY_LAST_SENT = "envio_ultimo"
        private const val KEY_LAST_SENT_BASIC = "envio_ultimo_basico"
        private const val KEY_LAST_SENT_TRIP = "envio_ultimo_viagem"
        private const val KEY_BASIC_DAY = "envio_basico_dia"
        private const val KEY_BASIC_COUNT = "envio_basico_no_dia"
        private const val KEY_TRIP_DAY = "envio_viagem_dia"
        /** Viagens sem fim mais velhas que isto ficam como estão (a primeira abertura não relê o histórico inteiro). */
        private const val RECOVER_DAYS = 7L
        private const val KEY_PROFILE_OFFERED = "perfil_mitsubishi_oferecido"
        private const val KEY_AUTO_TRIP = "gravar_viagem_sozinho"
        // O pedal entra junto: a fase da viagem (pé solto em D ou cruzeiro) é decidida a cada rotação.
        private val FAST_PIDS = setOf(0x04, 0x0C, 0x0D, 0x49)
        /** Na gravação da viagem: códigos do motor (03 e 07) no começo e a cada 5 min; relatório regravado a cada 2 min. */
        private const val TRIP_DTC_EVERY_MS = 5 * 60_000L
        private const val TRIP_REPORT_EVERY_MS = 2 * 60_000L
        /** O λ do Ao vivo cruza o MAF com carga e rotação lidas até esse tempo antes. */
        private const val LAMBDA_PAIR_MS = 3_000L
        private val SLOW_FUEL_PIDS = setOf(FuelModel.PID_INTAKE_TEMP, FuelModel.PID_ETHANOL)
        private const val AUTO_TRIP_VOLTS = 13.0
        private const val KEY_PANEL_ITEMS = "painel_flutuante_itens"
        private const val KEY_PANEL_X = "painel_flutuante_x"
        private const val KEY_PANEL_Y = "painel_flutuante_y"
        private const val KEY_GUIDED_DONE = "coleta_guiada_feitos"
        private const val KEY_ADDRESS = ObdService.KEY_ADDRESS
        private const val KEY_BLE = "ultimo_adaptador_ble"
        private const val KEY_NAME = "ultimo_adaptador_nome"
        private const val KEY_LIVE_SELECTION = "ao_vivo_selecao"
        private const val KEY_LIVE_AVAILABLE = "ao_vivo_disponiveis"
    }

    override fun onCleared() {
        ObdService.hide(getApplication())
        panel.hide()
        scanner.stop()
        stopReconnect()
        watchdog?.cancel()
        job?.cancel()
        runCatching { recorder?.close() }
    }
}
