package dev.glassworks.avtransport

/** A UPnP error an action answers with: `401 Invalid Action`, `701 Transition not available` and so on. */
internal class UpnpError(val code: Int, val description: String) : Exception("$code $description") {
    companion object {
        fun invalidAction() = UpnpError(401, "Invalid Action")
        fun invalidArgs() = UpnpError(402, "Invalid Args")
        fun actionFailed() = UpnpError(501, "Action Failed")
        fun argumentValueInvalid() = UpnpError(600, "Argument Value Invalid")
        fun argumentOutOfRange() = UpnpError(601, "Argument Value Out of Range")
        fun transitionNotAvailable() = UpnpError(701, "Transition not available")
        fun invalidName() = UpnpError(701, "Invalid Name")
        fun invalidConnection() = UpnpError(706, "Invalid connection reference")
        fun seekModeNotSupported() = UpnpError(710, "Seek mode not supported")
        fun illegalSeekTarget() = UpnpError(711, "Illegal seek target")
        fun illegalMimeType() = UpnpError(714, "Illegal MIME-type")
        fun resourceNotFound() = UpnpError(716, "Resource not found")
        fun playSpeedNotSupported() = UpnpError(717, "Play speed not supported")
        fun invalidAvtInstance() = UpnpError(718, "Invalid InstanceID")
        fun invalidRcsInstance() = UpnpError(702, "Invalid InstanceID")
    }
}

/** A SOAP action: its name, the service type its element named, and its arguments by name. */
internal class SoapAction(val name: String, val serviceType: String?, val args: Map<String, String>) {
    /** The argument [name]; a missing one is `402 Invalid Args`. */
    fun arg(name: String): String = args[name] ?: throw UpnpError.invalidArgs()
}

internal object Soap {
    private const val ENVELOPE_NS = "http://schemas.xmlsoap.org/soap/envelope/"
    private const val ENCODING = "http://schemas.xmlsoap.org/soap/encoding/"

    /** The action in a SOAP request [body], or null when it isn't one. */
    fun parse(body: String): SoapAction? {
        val root = Xml.parse(body) ?: return null
        if (Xml.localName(root) != "Envelope") return null
        val soapBody = Xml.child(root, "Body") ?: return null
        val action = Xml.children(soapBody).firstOrNull() ?: return null
        val prefix = action.nodeName.substringBefore(':', "")
        val attr = if (prefix.isEmpty()) "xmlns" else "xmlns:$prefix"
        var ns: String? = null
        var node: org.w3c.dom.Node? = action
        while (ns == null && node is org.w3c.dom.Element) {
            ns = node.getAttribute(attr).ifEmpty { null }
            node = node.parentNode
        }
        val args = LinkedHashMap<String, String>()
        for (arg in Xml.children(action)) Xml.localName(arg).let { if (it !in args) args[it] = arg.textContent ?: "" }
        return SoapAction(Xml.localName(action), ns, args)
    }

    /** An action's response with its out arguments, in order. */
    fun response(serviceType: String, action: String, out: List<Pair<String, String>>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<s:Envelope xmlns:s=\"$ENVELOPE_NS\" s:encodingStyle=\"$ENCODING\"><s:Body>")
        append("<u:").append(action).append("Response xmlns:u=\"").append(serviceType).append("\">")
        for ((name, value) in out) append('<').append(name).append('>').append(Xml.escape(value)).append("</").append(name).append('>')
        append("</u:").append(action).append("Response></s:Body></s:Envelope>")
    }

    /** The SOAP fault that carries [error], sent with HTTP 500. */
    fun fault(error: UpnpError): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<s:Envelope xmlns:s=\"$ENVELOPE_NS\" s:encodingStyle=\"$ENCODING\"><s:Body><s:Fault>")
        append("<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>")
        append("<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>").append(error.code)
        append("</errorCode><errorDescription>").append(Xml.escape(error.description)).append("</errorDescription></UPnPError>")
        append("</detail></s:Fault></s:Body></s:Envelope>")
    }
}
