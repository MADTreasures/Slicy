package io.github.madtreasures.slicy.printerlink

/** The product families. Printers of one family behave alike on the network. */
enum class PrinterSeries { X1, P1, A1, H2, P2, X2, A2, H3, P3, UNKNOWN }

/** What the file server of a printer (FTPS, port 990) stores the files on. */
enum class StorageKind { SD_CARD, USB, UNKNOWN }

/** How the camera of a printer can be watched in the local network. */
enum class CameraKind {
    /** The printer has no camera stream for the local network. */
    NONE,

    /** Single JPEG pictures over TLS on port 6000. */
    JPEG_STREAM,

    /** RTSP over TLS on port 322. */
    RTSPS,

    /** RTSP without TLS; no known printer uses it, but the status report can name it. */
    RTSP,
    UNKNOWN,
}

/** The choices a calibration step offers before a print. */
enum class CalibrationChoice {
    /** The printer does not have this step. */
    NONE,

    /** The step can only be switched on or off. */
    ON_OFF,

    /** The printer can also decide on its own whether the step is needed. */
    ON_OFF_AUTO,
}

/**
 * What is known about a printer model before it has reported anything. The values come from the
 * printer descriptions of Bambu Studio (resources/printers/<code>.json) unless a comment says
 * otherwise. What a printer reports about itself wins over this table, see [PrinterCapabilities].
 */
data class PrinterModel(
    /** Model code as sent in the discovery packet and stored in the slicer's printer profiles. */
    val code: String,
    /** Product name, e.g. "Bambu Lab H2D". */
    val name: String,
    val series: PrinterSeries,
    /** First characters of the serial numbers of this model, "" if unknown. */
    val serialPrefix: String,
    /** Number of extruders that print in one job. */
    val nozzleCount: Int,
    /** True if the printer changes its hotend from a rack by itself. */
    val nozzleRack: Boolean,
    val storage: StorageKind,
    val camera: CameraKind,
    /** 1: the flat "ams_mapping" describes every filament source; 2: "ams_mapping2" is needed. */
    val amsMappingVersion: Int,
    val bedLeveling: CalibrationChoice,
    val flowCalibration: CalibrationChoice,
    val nozzleOffsetCalibration: Boolean,
    /** False if the "chamber temperature" in the report is not a measured value. */
    val chamberSensor: Boolean,
    val auxFan: Boolean,
    val chamberFan: Boolean,
    /** False for a model code that is not in the table. */
    val known: Boolean = true,
) {
    /** The name without the manufacturer, e.g. "H2D". */
    val shortName: String get() = name.removePrefix("Bambu Lab ").ifEmpty { name }

    /**
     * How an uploaded file is named in the start command. Community senders use "ftp://<name>"
     * with the file in the root of the FTPS storage for every family, SD card (X1, P1, A1) and
     * USB stick (H2D) alike; Bambu Studio's own choice is made inside its closed network plugin.
     * Other forms exist ([PrintJob.UrlStyle]), none is known to be required by a family.
     */
    val urlStyle: PrintJob.UrlStyle get() = PrintJob.UrlStyle.HOST_STYLE

    /**
     * Directory of the FTPS storage that print files are uploaded to. The start command names the
     * file relative to the root, so that is where it has to be. (The "ftp_folder" entry "sdcard/"
     * of the P1, A1 and A2L descriptions is passed to the closed network plugin; what it does
     * with it is not known.)
     */
    val uploadDirectory: String get() = "/"
}

object PrinterModels {
    private fun model(
        code: String,
        name: String,
        series: PrinterSeries,
        serialPrefix: String,
        nozzleCount: Int = 1,
        nozzleRack: Boolean = false,
        storage: StorageKind,
        camera: CameraKind,
        newGeneration: Boolean,
        flowCalibration: CalibrationChoice,
        nozzleOffsetCalibration: Boolean = false,
        chamberSensor: Boolean = true,
        auxFan: Boolean = true,
        chamberFan: Boolean = true,
    ) = PrinterModel(
        code = code,
        name = name,
        series = series,
        serialPrefix = serialPrefix,
        nozzleCount = nozzleCount,
        nozzleRack = nozzleRack,
        storage = storage,
        camera = camera,
        // Two nozzles, AMS HT units and the AMS built into the rack printers cannot be named in
        // the flat list. Older firmware of the first generation only knows the flat list.
        amsMappingVersion = if (newGeneration) 2 else 1,
        // "support_bed_leveling": 1 = on/off, 2 = on/off/automatic
        bedLeveling = if (newGeneration) CalibrationChoice.ON_OFF_AUTO else CalibrationChoice.ON_OFF,
        flowCalibration = flowCalibration,
        nozzleOffsetCalibration = nozzleOffsetCalibration,
        chamberSensor = chamberSensor,
        auxFan = auxFan,
        chamberFan = chamberFan,
    )

    // Camera: "ipcam.liveview.local" is "local" (pictures on port 6000) in the descriptions of
    // the P1 and A1 series and the A2L. All others name no local protocol there and report an
    // RTSP address in their status instead.
    // Storage: the first generation and the A2L take a micro SD card (community list of "SD card
    // printers"; "ftp_folder": "sdcard/" for P1, A1 and A2L). The H2D mounts a USB stick
    // (community: a file there is reported as file:///media/usb0/<name>), the recorded H3C reports
    // a storage named "usb". For H2D Pro, H2S, H2C, P2S, X2D and P3C USB is assumed (the only P3C
    // recording is an edited copy of the H3C one, so it does not count for the P3C).
    // Flow calibration: "support_flow_calibration" and "support_auto_flow_calibration".
    // Nozzle offset calibration: "support_nozzle_offset_calibration".
    // Chamber sensor: "support_chamber_temp_display" where a description has it (only the P1S,
    // where it is false), else "support_chamber"; Bambu Studio decides the same way whether it
    // shows the reported chamber temperature (DevConfig.cpp, SupportChamberTempDisplay).
    // Fans: "support_aux_fan", "support_chamber_fan".

    /** All known models. */
    val all: List<PrinterModel> = listOf(
        model(
            "BL-P001", "Bambu Lab X1 Carbon", PrinterSeries.X1, "00M",
            storage = StorageKind.SD_CARD, camera = CameraKind.RTSPS, newGeneration = false,
            flowCalibration = CalibrationChoice.ON_OFF,
        ),
        model(
            "BL-P002", "Bambu Lab X1", PrinterSeries.X1, "00W",
            storage = StorageKind.SD_CARD, camera = CameraKind.RTSPS, newGeneration = false,
            flowCalibration = CalibrationChoice.ON_OFF,
        ),
        model(
            "C13", "Bambu Lab X1E", PrinterSeries.X1, "03W",
            storage = StorageKind.SD_CARD, camera = CameraKind.RTSPS, newGeneration = false,
            flowCalibration = CalibrationChoice.ON_OFF,
        ),
        model(
            "C11", "Bambu Lab P1P", PrinterSeries.P1, "01S",
            storage = StorageKind.SD_CARD, camera = CameraKind.JPEG_STREAM, newGeneration = false,
            flowCalibration = CalibrationChoice.NONE, chamberSensor = false,
        ),
        // Its description says "support_chamber" but also "support_chamber_temp_display": false.
        model(
            "C12", "Bambu Lab P1S", PrinterSeries.P1, "01P",
            storage = StorageKind.SD_CARD, camera = CameraKind.JPEG_STREAM, newGeneration = false,
            flowCalibration = CalibrationChoice.NONE, chamberSensor = false,
        ),
        model(
            "N1", "Bambu Lab A1 mini", PrinterSeries.A1, "030",
            storage = StorageKind.SD_CARD, camera = CameraKind.JPEG_STREAM, newGeneration = false,
            flowCalibration = CalibrationChoice.ON_OFF, chamberSensor = false, auxFan = false, chamberFan = false,
        ),
        model(
            "N2S", "Bambu Lab A1", PrinterSeries.A1, "039",
            storage = StorageKind.SD_CARD, camera = CameraKind.JPEG_STREAM, newGeneration = false,
            flowCalibration = CalibrationChoice.ON_OFF, chamberSensor = false, auxFan = false, chamberFan = false,
        ),
        model(
            "O1D", "Bambu Lab H2D", PrinterSeries.H2, "094", nozzleCount = 2,
            storage = StorageKind.USB, camera = CameraKind.RTSPS, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO, nozzleOffsetCalibration = true,
        ),
        model(
            "O1E", "Bambu Lab H2D Pro", PrinterSeries.H2, "239", nozzleCount = 2,
            storage = StorageKind.USB, camera = CameraKind.RTSPS, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO, nozzleOffsetCalibration = true,
        ),
        model(
            "O1S", "Bambu Lab H2S", PrinterSeries.H2, "093",
            storage = StorageKind.USB, camera = CameraKind.RTSPS, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO,
        ),
        model(
            "N7", "Bambu Lab P2S", PrinterSeries.P2, "22E",
            storage = StorageKind.USB, camera = CameraKind.RTSPS, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO,
        ),
        // The H2C has two descriptions with the same name. Its right extruder takes its hotend
        // from a rack; the left one is fixed.
        model(
            "O1C2", "Bambu Lab H2C", PrinterSeries.H2, "31B", nozzleCount = 2, nozzleRack = true,
            storage = StorageKind.USB, camera = CameraKind.RTSPS, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO, nozzleOffsetCalibration = true,
        ),
        model(
            "O1C", "Bambu Lab H2C", PrinterSeries.H2, "31B", nozzleCount = 2, nozzleRack = true,
            storage = StorageKind.USB, camera = CameraKind.RTSPS, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO, nozzleOffsetCalibration = true,
        ),
        model(
            "N6", "Bambu Lab X2D", PrinterSeries.X2, "20P", nozzleCount = 2,
            storage = StorageKind.USB, camera = CameraKind.RTSPS, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO, nozzleOffsetCalibration = true,
        ),
        model(
            "N9", "Bambu Lab A2L", PrinterSeries.A2, "26A",
            storage = StorageKind.SD_CARD, camera = CameraKind.JPEG_STREAM, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO, chamberSensor = false, auxFan = false, chamberFan = false,
        ),
        // One extruder that changes between the hotends of a rack (nine and seven of them).
        model(
            "N10", "Bambu Lab H3C", PrinterSeries.H3, "32X", nozzleRack = true,
            storage = StorageKind.USB, camera = CameraKind.RTSPS, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO, nozzleOffsetCalibration = true,
        ),
        model(
            "N11", "Bambu Lab P3C", PrinterSeries.P3, "331", nozzleRack = true,
            storage = StorageKind.USB, camera = CameraKind.RTSPS, newGeneration = true,
            flowCalibration = CalibrationChoice.ON_OFF_AUTO, nozzleOffsetCalibration = true,
        ),
    )

    // Other codes for the models above. "3DPrinter-X1-Carbon" and "3DPrinter-X1" are the
    // "printer_type" of the two X1 descriptions, which the X1 announce in the discovery instead of
    // their model code; Bambu Studio maps them back (DevConfigUtil.h, _parse_printer_type). The
    // others are codes that community software has seen.
    private val aliases: Map<String, String> = mapOf(
        "3DPrinter-X1-Carbon" to "BL-P001",
        "3DPrinter-X1" to "BL-P002",
        "O2D" to "O1E",
        "A11" to "N2S",
        "A12" to "N1",
        "A04" to "N1",
    ).mapKeys { key(it.key) }

    private val byCode: Map<String, PrinterModel> = all.associateBy { key(it.code) }

    private val byName: Map<String, PrinterModel> = LinkedHashMap<String, PrinterModel>().apply {
        for (model in all.reversed()) {
            put(key(model.name), model)
            put(key(model.shortName), model)
        }
        put(key("X1C"), all.first { it.code == "BL-P001" })
    }

    private fun key(text: String): String = text.filter { it.isLetterOrDigit() }.uppercase()

    /**
     * What to assume about a printer whose model is not known: one nozzle, the calibration
     * choices of the current generation, everything else to be found out from its reports.
     */
    fun generic(code: String = ""): PrinterModel = PrinterModel(
        code = code,
        name = if (code.isBlank()) "Bambu Lab" else "Bambu Lab $code",
        series = PrinterSeries.UNKNOWN,
        serialPrefix = "",
        nozzleCount = 1,
        nozzleRack = false,
        storage = StorageKind.UNKNOWN,
        camera = CameraKind.UNKNOWN,
        amsMappingVersion = 2,
        bedLeveling = CalibrationChoice.ON_OFF_AUTO,
        flowCalibration = CalibrationChoice.ON_OFF_AUTO,
        nozzleOffsetCalibration = false,
        chamberSensor = true,
        auxFan = true,
        chamberFan = true,
        known = false,
    )

    /** The model with this code, or null if the code is not in the table. */
    fun find(code: String?): PrinterModel? {
        if (code.isNullOrBlank()) return null
        val wanted = key(code)
        return byCode[wanted] ?: aliases[wanted]?.let { byCode[key(it)] }
    }

    /** The model with this code; a code that is not in the table gives the [generic] model. */
    fun byCode(code: String?): PrinterModel = find(code) ?: generic(clean(code))

    /** The model with this product name ("Bambu Lab X1 Carbon", "X1-Carbon", "A1 Mini", ...). */
    fun byProductName(name: String?): PrinterModel? = if (name.isNullOrBlank()) null else byName[key(name)]

    /**
     * The model of a printer that announced [code] and has the serial number [serial]: the code
     * if it is a known one, else what the serial number tells, else the [generic] model for the
     * code. (A code that is not in the table must not hide what the serial number tells; Bambu
     * Studio also falls back to the serial number, DevManager.cpp.)
     */
    fun resolve(code: String?, serial: String?): PrinterModel = find(code) ?: bySerial(serial) ?: generic(clean(code))

    /** The model that the serial number belongs to, as far as its first characters tell. */
    fun bySerial(serial: String?): PrinterModel? {
        val text = serial?.trim()?.uppercase().orEmpty()
        if (text.length < 3) return null
        return all.firstOrNull { text.startsWith(it.serialPrefix) }
    }

    /** Name to show for a model code: the product name, or the code itself if it is unknown. */
    fun displayName(code: String?): String = find(code)?.name ?: clean(code)

    private fun clean(code: String?): String = code.orEmpty().filter { !it.isISOControl() }.trim().take(24)
}

/**
 * What one printer can do: the defaults of its model, corrected by what the printer itself
 * reported (see [PrinterStatus.capabilities]).
 */
data class PrinterCapabilities(
    val model: PrinterModel,
    val nozzleCount: Int,
    val nozzleRack: Boolean,
    val storage: StorageKind,
    val camera: CameraKind,
    val amsMappingVersion: Int,
    val bedLeveling: CalibrationChoice,
    val flowCalibration: CalibrationChoice,
    val nozzleOffsetCalibration: Boolean,
    val urlStyle: PrintJob.UrlStyle,
    /** Kind of every attached AMS unit by its id (see [AmsUnit.kind]): it decides how the slots are numbered. */
    val amsKinds: Map<Int, Int> = emptyMap(),
) {
    val isDualNozzle: Boolean get() = nozzleCount >= 2

    /**
     * True if Bambu Studio asks this printer which of its hotends prints what before it starts a
     * job (the printers with a hotend rack, bit 60 of "fun"). Whether a plate needs it is decided
     * by [NozzleMapping.versionFor]; [PrinterSession.requestNozzleMapping] does both.
     */
    val needsNozzleMapping: Boolean get() = nozzleRack

    companion object {
        /** The capabilities of a model as long as the printer has not reported anything. */
        fun of(model: PrinterModel): PrinterCapabilities = PrinterCapabilities(
            model = model,
            nozzleCount = model.nozzleCount,
            nozzleRack = model.nozzleRack,
            storage = model.storage,
            camera = model.camera,
            amsMappingVersion = model.amsMappingVersion,
            bedLeveling = model.bedLeveling,
            flowCalibration = model.flowCalibration,
            nozzleOffsetCalibration = model.nozzleOffsetCalibration,
            urlStyle = model.urlStyle,
        )
    }
}
