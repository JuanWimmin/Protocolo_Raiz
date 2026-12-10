package com.raiz.app.data.chain

import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.xdr.ContractEventBodyXdr
import com.soneso.stellar.sdk.xdr.DiagnosticEventXdr
import com.soneso.stellar.sdk.xdr.SCErrorTypeXdr
import com.soneso.stellar.sdk.xdr.SCErrorXdr
import com.soneso.stellar.sdk.xdr.SCValXdr

/**
 * De lo que deja el host al fallar una llamada a un [ChainFailure]: el número de error de contrato
 * y quién lo lanzó, o el tipo de error del host.
 *
 * El host anota cada error en un evento de diagnóstico con temas `[error, Error(…)]`, emitido por el
 * contrato donde ocurrió. Cuando un contrato llama a otro (el Pool al token) y el error sube, el
 * primero en orden de emisión es el del que lo lanzó: así se distingue un `BalanceError` del token
 * (#10, emitido por el contrato del activo) de un error del Pool.
 */
internal object HostErrors {
    private val ERROR_TEXT = Regex("""Error\((\w+), #?(\w+)\)""")

    /** El primer evento `error` de los diagnósticos, en orden de emisión; `null` si no hay ninguno. */
    fun fromDiagnostics(events: List<DiagnosticEventXdr>): ChainFailure? {
        for (diagnostic in events) {
            val event = diagnostic.event
            val v0 = (event.body as? ContractEventBodyXdr.V0)?.value ?: continue
            val topics = v0.topics
            if (topics.size < 2 || (topics[0] as? SCValXdr.Sym)?.value?.value != "error") continue
            val error = (topics[1] as? SCValXdr.Error)?.value ?: continue
            val contractId = event.contractId?.let { StrKey.encodeContract(it.value.value) }
            val detail = describeData(v0.data)
            return when (error) {
                is SCErrorXdr.ContractCode -> {
                    val number = error.value.value.toLong()
                    ChainFailure.Contract(contractId, number, "Error(Contract, #$number) en ${contractId ?: "?"}: $detail")
                }
                is SCErrorXdr.Code -> {
                    val type = typeName(error.discriminant)
                    ChainFailure.Host(type, "Error($type, ${error.value.name}) en ${contractId ?: "el host"}: $detail")
                }
            }
        }
        return null
    }

    /** Sin eventos de diagnóstico: el primer `Error(Tipo, código)` del texto del error. */
    fun fromText(text: String?): ChainFailure? {
        val match = ERROR_TEXT.find(text ?: return null) ?: return null
        val (type, code) = match.destructured
        return if (type == "Contract") {
            val number = code.toLongOrNull() ?: return null
            ChainFailure.Contract(null, number, match.value)
        } else {
            ChainFailure.Host(type, match.value)
        }
    }

    fun classify(events: List<DiagnosticEventXdr>?, text: String?): ChainFailure =
        events?.let { fromDiagnostics(it) } ?: fromText(text) ?: ChainFailure.Rejected(text?.take(300) ?: "sin detalle")

    /** El tipo de error como lo escribe el host (`Error(Auth, …)`). */
    private fun typeName(type: SCErrorTypeXdr): String = when (type) {
        SCErrorTypeXdr.SCE_CONTRACT -> "Contract"
        SCErrorTypeXdr.SCE_WASM_VM -> "WasmVm"
        SCErrorTypeXdr.SCE_CONTEXT -> "Context"
        SCErrorTypeXdr.SCE_STORAGE -> "Storage"
        SCErrorTypeXdr.SCE_OBJECT -> "Object"
        SCErrorTypeXdr.SCE_CRYPTO -> "Crypto"
        SCErrorTypeXdr.SCE_EVENTS -> "Events"
        SCErrorTypeXdr.SCE_BUDGET -> "Budget"
        SCErrorTypeXdr.SCE_VALUE -> "Value"
        SCErrorTypeXdr.SCE_AUTH -> "Auth"
    }

    private fun describeData(data: SCValXdr): String = when (data) {
        is SCValXdr.Str -> data.value.value
        is SCValXdr.Vec -> data.value?.value.orEmpty().joinToString(", ") { (it as? SCValXdr.Str)?.value?.value ?: it.discriminant.name }
        else -> data.discriminant.name
    }.take(200)
}
