package dev.glassworks.avtransport

/** The three services a MediaRenderer has, and where each one lives on the HTTP server. */
internal enum class Service(val id: String, val type: String) {
    AV_TRANSPORT("AVTransport", "urn:schemas-upnp-org:service:AVTransport:1"),
    RENDERING_CONTROL("RenderingControl", "urn:schemas-upnp-org:service:RenderingControl:1"),
    CONNECTION_MANAGER("ConnectionManager", "urn:schemas-upnp-org:service:ConnectionManager:1");

    val serviceId: String get() = "urn:upnp-org:serviceId:$id"
    val scpdPath: String get() = "/$id/scpd.xml"
    val controlPath: String get() = "/$id/control"
    val eventPath: String get() = "/$id/event"
}

/** The device description and each service's SCPD (its actions and state variables). */
internal object Descriptions {
    const val DEVICE_PATH = "/description.xml"

    fun device(udn: String, friendlyName: String, manufacturer: String, modelName: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<root xmlns=\"urn:schemas-upnp-org:device-1-0\">")
        append("<specVersion><major>1</major><minor>0</minor></specVersion><device>")
        append("<deviceType>").append(AvTransportRenderer.DEVICE_TYPE).append("</deviceType>")
        append("<friendlyName>").append(Xml.escape(friendlyName)).append("</friendlyName>")
        append("<manufacturer>").append(Xml.escape(manufacturer)).append("</manufacturer>")
        append("<modelName>").append(Xml.escape(modelName)).append("</modelName>")
        append("<UDN>").append(Xml.escape(udn)).append("</UDN><serviceList>")
        for (s in Service.entries) {
            append("<service><serviceType>").append(s.type).append("</serviceType>")
            append("<serviceId>").append(s.serviceId).append("</serviceId>")
            append("<SCPDURL>").append(s.scpdPath).append("</SCPDURL>")
            append("<controlURL>").append(s.controlPath).append("</controlURL>")
            append("<eventSubURL>").append(s.eventPath).append("</eventSubURL></service>")
        }
        append("</serviceList></device></root>")
    }

    fun scpd(service: Service): String = SCPDS.getValue(service)

    private class Var(
        val name: String,
        val type: String = "string",
        val events: Boolean = false,
        val allowed: List<String> = emptyList(),
        val range: IntRange? = null,
    )

    private class Arg(val name: String, val out: Boolean, val variable: String)

    private fun inp(name: String, variable: String) = Arg(name, false, variable)
    private fun out(name: String, variable: String) = Arg(name, true, variable)

    private fun scpd(actions: List<Pair<String, List<Arg>>>, vars: List<Var>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion>")
        append("<actionList>")
        for ((name, args) in actions) {
            append("<action><name>").append(name).append("</name>")
            if (args.isNotEmpty()) {
                append("<argumentList>")
                for (a in args) {
                    append("<argument><name>").append(a.name).append("</name><direction>")
                    append(if (a.out) "out" else "in").append("</direction><relatedStateVariable>")
                    append(a.variable).append("</relatedStateVariable></argument>")
                }
                append("</argumentList>")
            }
            append("</action>")
        }
        append("</actionList><serviceStateTable>")
        for (v in vars) {
            append("<stateVariable sendEvents=\"").append(if (v.events) "yes" else "no").append("\">")
            append("<name>").append(v.name).append("</name><dataType>").append(v.type).append("</dataType>")
            if (v.allowed.isNotEmpty()) {
                append("<allowedValueList>")
                for (a in v.allowed) append("<allowedValue>").append(a).append("</allowedValue>")
                append("</allowedValueList>")
            }
            v.range?.let { append("<allowedValueRange><minimum>${it.first}</minimum><maximum>${it.last}</maximum><step>1</step></allowedValueRange>") }
            append("</stateVariable>")
        }
        append("</serviceStateTable></scpd>")
    }

    private const val ID = "A_ARG_TYPE_InstanceID"

    private val AVT = scpd(
        listOf(
            "SetAVTransportURI" to listOf(inp("InstanceID", ID), inp("CurrentURI", "AVTransportURI"), inp("CurrentURIMetaData", "AVTransportURIMetaData")),
            "SetNextAVTransportURI" to listOf(inp("InstanceID", ID), inp("NextURI", "NextAVTransportURI"), inp("NextURIMetaData", "NextAVTransportURIMetaData")),
            "GetMediaInfo" to listOf(
                inp("InstanceID", ID), out("NrTracks", "NumberOfTracks"), out("MediaDuration", "CurrentMediaDuration"),
                out("CurrentURI", "AVTransportURI"), out("CurrentURIMetaData", "AVTransportURIMetaData"),
                out("NextURI", "NextAVTransportURI"), out("NextURIMetaData", "NextAVTransportURIMetaData"),
                out("PlayMedium", "PlaybackStorageMedium"), out("RecordMedium", "RecordStorageMedium"),
                out("WriteStatus", "RecordMediumWriteStatus"),
            ),
            "GetTransportInfo" to listOf(
                inp("InstanceID", ID), out("CurrentTransportState", "TransportState"),
                out("CurrentTransportStatus", "TransportStatus"), out("CurrentSpeed", "TransportPlaySpeed"),
            ),
            "GetPositionInfo" to listOf(
                inp("InstanceID", ID), out("Track", "CurrentTrack"), out("TrackDuration", "CurrentTrackDuration"),
                out("TrackMetaData", "CurrentTrackMetaData"), out("TrackURI", "CurrentTrackURI"),
                out("RelTime", "RelativeTimePosition"), out("AbsTime", "AbsoluteTimePosition"),
                out("RelCount", "RelativeCounterPosition"), out("AbsCount", "AbsoluteCounterPosition"),
            ),
            "GetDeviceCapabilities" to listOf(
                inp("InstanceID", ID), out("PlayMedia", "PossiblePlaybackStorageMedia"),
                out("RecMedia", "PossibleRecordStorageMedia"), out("RecQualityModes", "PossibleRecordQualityModes"),
            ),
            "GetTransportSettings" to listOf(inp("InstanceID", ID), out("PlayMode", "CurrentPlayMode"), out("RecQualityMode", "CurrentRecordQualityMode")),
            "Stop" to listOf(inp("InstanceID", ID)),
            "Play" to listOf(inp("InstanceID", ID), inp("Speed", "TransportPlaySpeed")),
            "Pause" to listOf(inp("InstanceID", ID)),
            "Seek" to listOf(inp("InstanceID", ID), inp("Unit", "A_ARG_TYPE_SeekMode"), inp("Target", "A_ARG_TYPE_SeekTarget")),
            "Next" to listOf(inp("InstanceID", ID)),
            "Previous" to listOf(inp("InstanceID", ID)),
            "GetCurrentTransportActions" to listOf(inp("InstanceID", ID), out("Actions", "CurrentTransportActions")),
        ),
        listOf(
            Var("TransportState", allowed = TransportState.entries.map { it.wire }),
            Var("TransportStatus", allowed = listOf("OK", "ERROR_OCCURRED")),
            Var("PlaybackStorageMedium", allowed = listOf("NONE", "NETWORK")),
            Var("RecordStorageMedium", allowed = listOf("NOT_IMPLEMENTED")),
            Var("PossiblePlaybackStorageMedia"),
            Var("PossibleRecordStorageMedia"),
            Var("CurrentPlayMode", allowed = listOf("NORMAL")),
            Var("TransportPlaySpeed", allowed = listOf("1")),
            Var("RecordMediumWriteStatus", allowed = listOf("NOT_IMPLEMENTED")),
            Var("CurrentRecordQualityMode", allowed = listOf("NOT_IMPLEMENTED")),
            Var("PossibleRecordQualityModes"),
            Var("NumberOfTracks", "ui4", range = 0..1),
            Var("CurrentTrack", "ui4", range = 0..1),
            Var("CurrentTrackDuration"),
            Var("CurrentMediaDuration"),
            Var("CurrentTrackMetaData"),
            Var("CurrentTrackURI"),
            Var("AVTransportURI"),
            Var("AVTransportURIMetaData"),
            Var("NextAVTransportURI"),
            Var("NextAVTransportURIMetaData"),
            Var("RelativeTimePosition"),
            Var("AbsoluteTimePosition"),
            Var("RelativeCounterPosition", "i4"),
            Var("AbsoluteCounterPosition", "i4"),
            Var("CurrentTransportActions"),
            Var("LastChange", events = true),
            Var("A_ARG_TYPE_SeekMode", allowed = listOf("REL_TIME", "ABS_TIME")),
            Var("A_ARG_TYPE_SeekTarget"),
            Var(ID, "ui4"),
        ),
    )

    private val RCS = scpd(
        listOf(
            "ListPresets" to listOf(inp("InstanceID", ID), out("CurrentPresetNameList", "PresetNameList")),
            "SelectPreset" to listOf(inp("InstanceID", ID), inp("PresetName", "A_ARG_TYPE_PresetName")),
            "GetMute" to listOf(inp("InstanceID", ID), inp("Channel", "A_ARG_TYPE_Channel"), out("CurrentMute", "Mute")),
            "SetMute" to listOf(inp("InstanceID", ID), inp("Channel", "A_ARG_TYPE_Channel"), inp("DesiredMute", "Mute")),
            "GetVolume" to listOf(inp("InstanceID", ID), inp("Channel", "A_ARG_TYPE_Channel"), out("CurrentVolume", "Volume")),
            "SetVolume" to listOf(inp("InstanceID", ID), inp("Channel", "A_ARG_TYPE_Channel"), inp("DesiredVolume", "Volume")),
        ),
        listOf(
            Var("PresetNameList"),
            Var("LastChange", events = true),
            Var("Mute", "boolean"),
            Var("Volume", "ui2", range = 0..100),
            Var("A_ARG_TYPE_Channel", allowed = listOf("Master")),
            Var(ID, "ui4"),
            Var("A_ARG_TYPE_PresetName", allowed = listOf("FactoryDefaults")),
        ),
    )

    private val CMS = scpd(
        listOf(
            "GetProtocolInfo" to listOf(out("Source", "SourceProtocolInfo"), out("Sink", "SinkProtocolInfo")),
            "GetCurrentConnectionIDs" to listOf(out("ConnectionIDs", "CurrentConnectionIDs")),
            "GetCurrentConnectionInfo" to listOf(
                inp("ConnectionID", "A_ARG_TYPE_ConnectionID"), out("RcsID", "A_ARG_TYPE_RcsID"),
                out("AVTransportID", "A_ARG_TYPE_AVTransportID"), out("ProtocolInfo", "A_ARG_TYPE_ProtocolInfo"),
                out("PeerConnectionManager", "A_ARG_TYPE_ConnectionManager"), out("PeerConnectionID", "A_ARG_TYPE_ConnectionID"),
                out("Direction", "A_ARG_TYPE_Direction"), out("Status", "A_ARG_TYPE_ConnectionStatus"),
            ),
        ),
        listOf(
            Var("SourceProtocolInfo", events = true),
            Var("SinkProtocolInfo", events = true),
            Var("CurrentConnectionIDs", events = true),
            Var("A_ARG_TYPE_ConnectionStatus", allowed = listOf("OK", "ContentFormatMismatch", "InsufficientBandwidth", "UnreliableChannel", "Unknown")),
            Var("A_ARG_TYPE_ConnectionManager"),
            Var("A_ARG_TYPE_Direction", allowed = listOf("Input", "Output")),
            Var("A_ARG_TYPE_ProtocolInfo"),
            Var("A_ARG_TYPE_ConnectionID", "i4"),
            Var("A_ARG_TYPE_AVTransportID", "i4"),
            Var("A_ARG_TYPE_RcsID", "i4"),
        ),
    )

    private val SCPDS = mapOf(Service.AV_TRANSPORT to AVT, Service.RENDERING_CONTROL to RCS, Service.CONNECTION_MANAGER to CMS)
}
