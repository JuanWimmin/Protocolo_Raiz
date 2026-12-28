package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ContractEvent
import com.raiz.app.data.chain.PocketTerms
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.chain.V2Fixtures.scVal
import com.raiz.app.data.chain.V2Fixtures.str
import com.raiz.app.data.model.RaizResult
import com.soneso.stellar.sdk.xdr.SCValXdr
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Los vectores del pago diferido, leídos del repositorio, y el despliegue que sale de ellos:
 *  - `contract-v1.json`: las llamadas a `pocket`, lo que devuelven, sus eventos y cómo queda el bolsillo, tal como
 *    los dio el contrato. Su Pool, su activo y su pagador son los de los vectores de v2 (`V2Fixtures`);
 *  - `envelope-v1.json`: el mismo bolsillo con 16 llaves, sus sobres y la clave del operador. El activo es otro.
 */
object PocketFixtures {
    val contract: JsonObject = vectors("contract-v1.json")
    val envelopes: JsonObject = vectors("envelope-v1.json")

    val POCKET: String = contract.obj("addresses").text("pocket")
    val POCKET_ID: String = envelopes.obj("pocket").text("pocketId")
    val OPERATOR_KEY: String = envelopes.text("operatorKey")

    val deployment = PocketDeployment(
        networkPassphrase = contract.text("networkPassphrase"),
        contract = POCKET,
        pool = contract.obj("addresses").text("pool"),
        asset = contract.obj("addresses").text("asset"),
        receiptKeys = listOf(OPERATOR_KEY),
    )
    val source = PocketDeploymentSource { RaizResult.Success(deployment) }

    /** Los datos del bolsillo de `contract-v1.json`, que tiene las cinco primeras llaves. */
    val terms: PocketTerms = call("open").obj("status").let { status ->
        PocketTerms(
            pocketId = POCKET_ID,
            publicKeys = status.arr("keys").map { it.jsonObject.text("publicKey") },
            cap = status.text("cap").toLong(),
            validUntil = status.text("validUntil").toLong(),
            redeemUntil = status.text("redeemUntil").toLong(),
            attestationHash = status.text("attestationHash"),
        )
    }

    /** `open`, `redeem` o `refund`, con lo que pasó al llamarla. */
    fun call(function: String): JsonObject = contract.arr("calls").map { it.jsonObject }.single { it.text("function") == function }

    /** El `status` del bolsillo después de esa llamada. */
    fun statusAfter(function: String): SCValXdr = scVal(call(function).obj("status").text("xdr"))

    fun eventsOf(function: String): List<ContractEvent> = call(function).arr("events").map { it.jsonObject }.map { event ->
        ContractEvent(event.text("contract"), event.arr("topics").map { scVal(it.str()) }, scVal(event.text("data")))
    }

    /** Un sobre bueno de `envelope-v1.json`. */
    fun valid(name: String): JsonObject =
        envelopes.obj("envelopes").arr("valid").map { it.jsonObject }.single { it.text("name") == name }

    fun envelopeOf(vector: JsonObject) = Envelope(
        keyIndex = vector.text("keyIndex").toInt(),
        merchant = vector.text("merchant"),
        amount = vector.text("amount").toLong(),
        contribute = vector.text("contribute").toBooleanStrict(),
    )

    fun JsonObject.text(key: String): String = getValue(key).str()

    private fun vectors(name: String): JsonObject =
        Json.parseToJsonElement(File("../../contracts/vectors/pocket/$name").readText()).jsonObject
}
