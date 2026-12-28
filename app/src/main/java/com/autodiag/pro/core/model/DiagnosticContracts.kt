package com.autodiag.pro.core.model

enum class TransportType { BLUETOOTH_SPP, BLUETOOTH_BLE, WIFI, DEMO }
enum class ConnectionPhase { DISCONNECTED, SCANNING, CONNECTING, INITIALIZING, READY, RECONNECTING, ERROR }

data class VehicleProfile(
    val id: String,
    val make: String = "",
    val model: String = "",
    val year: Int? = null,
    val vin: String? = null,
    val plate: String? = null,
    val odometerKm: Long? = null
)

data class ConnectionStatus(
    val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val transport: TransportType? = null,
    val adapterName: String? = null,
    val protocol: String? = null,
    val batteryVoltage: Double? = null,
    val latencyMs: Long? = null,
    val message: String? = null
)

enum class DtcSystem { POWERTRAIN, CHASSIS, BODY, NETWORK, UNKNOWN }
enum class DtcStatus { STORED, PENDING, PERMANENT }
enum class Severity { INFO, WARNING, CRITICAL }

data class DiagnosticCode(
    val code: String,
    val system: DtcSystem,
    val status: DtcStatus,
    val severity: Severity = Severity.WARNING,
    val titleAr: String = "",
    val titleEn: String = "",
    val symptoms: List<String> = emptyList(),
    val commonCauses: List<String> = emptyList(),
    val checks: List<String> = emptyList(),
    val rawPayload: String
)

data class LiveMetricSample(
    val pid: Int,
    val name: String,
    val value: Double,
    val unit: String,
    val timestampMs: Long,
    val rawPayload: String
)

data class FreezeFrameSnapshot(
    val dtc: String?,
    val capturedAtMs: Long,
    val metrics: List<LiveMetricSample>,
    val rawPayload: String
)

enum class InspectionRating { EXCELLENT, GOOD, REPAIR_NEEDED, INOPERATIVE, NOT_CHECKED }
data class InspectionItem(
    val id: String,
    val section: String,
    val title: String,
    val rating: InspectionRating = InspectionRating.NOT_CHECKED,
    val note: String = "",
    val photoUris: List<String> = emptyList()
)

data class InspectionReport(
    val id: String,
    val vehicle: VehicleProfile,
    val items: List<InspectionItem>,
    val inspectorNotes: String = "",
    val createdAtMs: Long,
    val overallPercent: Int
)
