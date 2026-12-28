package com.raiz.app.data.chain

import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.chain.V2Fixtures.scVal
import com.raiz.app.data.chain.V2Fixtures.str
import com.raiz.app.data.model.v2.PaymentQuote
import com.raiz.app.data.model.v2.PaymentReceipt
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.xdr.InvokeContractArgsXdr
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizationEntryXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizedFunctionXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizedInvocationXdr
import com.soneso.stellar.sdk.xdr.fromXdrBase64
import com.soneso.stellar.sdk.xdr.toXdrBase64
import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals

/**
 * Los casos de `vectors/payment_v2.json` (copia de `contracts/vectors/`), para los tests del pago de
 * C2: la invocación de cada caso, lo que devuelve el contrato, su evento `payment_v2` y el recibo
 * que declara el vector con sus valores ya decodificados.
 */
object PaymentVectors {
    private val vectors = V2Fixtures.json("vectors/payment_v2.json")

    val cases: List<JsonObject> = vectors.arr("cases").map { it.jsonObject }

    /** El territorio de los vectores (`territory.name`): el de todos los casos. */
    val territoryName: String = vectors.obj("territory").getValue("name").str()

    fun case(name: String): JsonObject = cases.single { it.getValue("name").str() == name }

    private fun args(case: JsonObject) = case.obj("invocation").arr("args").map { it.jsonObject }

    /** El valor declarado de un argumento de la invocación, como texto. */
    fun arg(case: JsonObject, name: String): String = args(case).single { it.getValue("name").str() == name }.getValue("value").str()

    /** Un argumento de la invocación en XDR, tal cual lo trae el vector. */
    fun argXdr(case: JsonObject, name: String): String = args(case).single { it.getValue("name").str() == name }.getValue("xdr").str()

    /**
     * El caso cuya invocación lleva estos `price` y `contribute` (comparados en XDR); `null` si no hay
     * ninguno. Así contesta el contrato de los vectores a una llamada de la app.
     */
    fun caseFor(call: ContractCall): JsonObject? = cases.singleOrNull { case ->
        argXdr(case, "price") == call.argument("price").toXdrBase64() &&
            argXdr(case, "contribute") == call.argument("contribute").toXdrBase64()
    }

    fun price(case: JsonObject): Long = arg(case, "price").toLong()

    fun contribute(case: JsonObject): Boolean = arg(case, "contribute").toBooleanStrict()

    /** El aporte que devuelve `pay_merchant` en ese caso. */
    fun returned(case: JsonObject): Long = case.obj("returns").getValue("value").str().toLong()

    fun returnedXdr(case: JsonObject): SCValXdr = scVal(case.obj("returns").getValue("xdr").str())

    /** El pago de ese caso, como lo enseña la pantalla. */
    fun quote(case: JsonObject): PaymentQuote =
        PaymentQuote(arg(case, "merchant"), price(case), returned(case), price(case) + returned(case), contribute(case))

    /**
     * Lo que autoriza quien paga, como lo grabó el contrato: la llamada y, dentro, sus transferencias. Con [payer], las de
     * esa cuenta y no las del `C…` del vector.
     */
    fun authorization(case: JsonObject, payer: String? = null): SorobanAuthorizedInvocationXdr {
        // El vector trae solo la invocación. Con cuatro ceros delante, las credenciales de la cuenta fuente, es una entrada entera.
        val entry = ByteArray(4) + Base64.getDecoder().decode(case.getValue("authorization_xdr").str())
        val recorded = SorobanAuthorizationEntryXdr.fromXdrBase64(Base64.getEncoder().encodeToString(entry)).rootInvocation
        return if (payer == null) recorded else recorded.replacing(argXdr(case, "payer"), Address(payer).toSCVal())
    }

    /** La misma, con [new] donde ponía [old] (en XDR). */
    fun SorobanAuthorizedInvocationXdr.replacing(old: String, new: SCValXdr): SorobanAuthorizedInvocationXdr {
        val call = (function as SorobanAuthorizedFunctionXdr.ContractFn).value
        val args = call.args.map { if (it.toXdrBase64() == old) new else it }
        return SorobanAuthorizedInvocationXdr(
            SorobanAuthorizedFunctionXdr.ContractFn(InvokeContractArgsXdr(call.contractAddress, call.functionName, args)),
            subInvocations.map { it.replacing(old, new) },
        )
    }

    /** El evento `payment_v2` del caso, como lo entrega el RPC. */
    fun eventOf(case: JsonObject): ContractEvent {
        val event = case.obj("event")
        return ContractEvent(
            contractId = event.getValue("contract_id").str(),
            topics = event.arr("topics").map { scVal(it.jsonObject.getValue("xdr").str()) },
            data = scVal(event.obj("data").getValue("xdr").str()),
        )
    }

    /** El recibo con los valores que el vector declara para su evento, con el hash y el ledger dados. */
    fun receipt(case: JsonObject, txHash: String, ledger: Long): PaymentReceipt {
        val event = case.obj("event")
        val fields = event.obj("data").arr("fields").map { it.jsonObject }
            .associate { it.getValue("name").str() to it.getValue("value").str() }
        val topics = event.arr("topics").map { it.jsonObject }
            .associate { it.getValue("name").str() to it.getValue("value").str() }
        return PaymentReceipt(
            territoryId = topics.getValue("territory"),
            merchant = topics.getValue("merchant"),
            asset = fields.getValue("asset"),
            price = fields.getValue("price").toLong(),
            contribution = fields.getValue("contribution").toLong(),
            contribute = fields.getValue("contribute").toBooleanStrict(),
            txHash = txHash,
            ledger = ledger,
        )
    }

    /**
     * Lo enviado es exactamente la invocación del vector, argumento por argumento y en orden. Con
     * [payer], el `payer` es esa dirección y no el `C…` del vector.
     */
    fun assertSentAsVector(call: ContractCall, case: JsonObject, payer: String? = null) {
        val label = case.getValue("name").str()
        assertEquals(label, V2Fixtures.POOL, call.contractId)
        assertEquals(label, "pay_merchant", call.function)
        val expected = args(case)
        assertEquals(label, expected.map { it.getValue("name").str() }, call.args.map { it.name })
        expected.zip(call.args).forEach { (vector, sent) ->
            val name = vector.getValue("name").str()
            val want = if (name == "payer" && payer != null) Address(payer).toSCVal().toXdrBase64() else vector.getValue("xdr").str()
            assertEquals("$label: $name", want, sent.value.toXdrBase64())
        }
    }

    /** Un pago a [merchant] que la pantalla enseñó con este aporte. */
    fun quoted(price: Long = 42_000_000L, contribution: Long = 840_000L, contribute: Boolean = true, merchant: String = V2Fixtures.MERCHANT) =
        PaymentQuote(merchant, price, contribution, price + contribution, contribute)

    /** El valor de un argumento por su nombre. */
    fun ContractCall.argument(name: String): SCValXdr = args.single { it.name == name }.value
}
