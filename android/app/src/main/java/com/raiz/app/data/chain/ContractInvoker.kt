package com.raiz.app.data.chain

import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.KeyPair
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.Transaction
import com.soneso.stellar.sdk.xdr.SCValXdr

/**
 * La única puerta de la app hacia los contratos de RAÍZ v2.
 *
 * Todo lo que la capa v2 manda a un contrato pasa por aquí como un [ContractCall] con sus
 * argumentos ya en `SCVal` y en orden, construidos por la app: la red recibe exactamente eso, y un
 * test sin red ve lo mismo con la puerta falsa (`FakeContractInvoker`, en los tests). La app no
 * descarga el spec de ningún contrato para convertir argumentos.
 *
 * Seis operaciones y ninguna más:
 * - [simulate]: simula la llamada sin firmar y devuelve su valor de retorno y el ledger en que se leyó;
 * - [submit]: la firma, la envía y espera su veredicto; confirmada, devuelve hash, ledger, valor de
 *   retorno y los eventos de contrato de esa transacción;
 * - [events]: lee los eventos de un contrato por temas en un rango de ledgers;
 * - [transaction] (C2): lee por su hash una transacción que envió otro, sin enviar nada. Es la de una
 *   wallet passkey: la firma y la envía el kit de smart accounts ([SmartAccountCaller]);
 * - [latestLedger]: el número del último ledger cerrado, para los plazos de un bolsillo;
 * - [entry]: una entrada guardada por un contrato, para lo que ninguna función suya cuenta (quién abrió
 *   un bolsillo).
 *
 * Nunca lanza por un fallo de la red o del contrato: lo devuelve como [ChainResult.Failed], con el
 * número de error del contrato si lo hay. Los textos de [ChainFailure] son diagnóstico, para el
 * registro; a la pantalla llega un código.
 */
interface ContractInvoker {
    suspend fun simulate(call: ContractCall): ChainResult<AtLedger<SCValXdr>>

    /**
     * Firma con [signer] (la cuenta fuente de la transacción), envía y espera. [journal] recibe el
     * hash en cuanto la transacción está firmada, antes de enviarla, y se cierra cuando hay
     * veredicto; si no lo hay, la transacción queda [TxOutcome.Pending] y el diario abierto.
     */
    suspend fun submit(
        call: ContractCall,
        signer: TxSigner,
        journal: TxJournal? = null,
    ): ChainResult<TxOutcome<SubmittedCall>>

    suspend fun events(query: EventQuery): ChainResult<EventSweep<ContractEvent>>

    /**
     * La transacción [txHash] (64 caracteres hexadecimales), leída de la red sin enviar nada:
     * - entró y se aplicó: [TxOutcome.Confirmed] con su valor de retorno y sus eventos de contrato, o
     *   [TxOutcome.ConfirmedUnreadable] si no se pueden leer;
     * - entró y falló: [ChainResult.Failed] con el error del contrato o del host si se conoce, o
     *   [ChainFailure.Rejected];
     * - el RPC no la conoce: [TxOutcome.Pending]. Puede no haber entrado todavía o estar ya fuera de
     *   la retención del RPC; no se sabe, y por eso no se repite;
     * - no se pudo leer: [ChainFailure.Network]. Un hash con otra forma es [ChainFailure.Malformed] y
     *   no llega a la red.
     */
    suspend fun transaction(txHash: String): ChainResult<TxOutcome<SubmittedCall>>

    suspend fun latestLedger(): ChainResult<Long>

    /** La entrada persistente [key] de [contractId], o `null` si en ese ledger no estaba. */
    suspend fun entry(contractId: String, key: SCValXdr): ChainResult<AtLedger<SCValXdr?>>
}

/**
 * Una llamada a una función de contrato. Los nombres de [args] no viajan (la invocación solo lleva
 * los valores, en orden): están para que los tests comparen cada argumento con la interfaz
 * exportada del contrato.
 *
 * [shown] es el dinero que mueve, si la pantalla se lo enseñó a quien la va a firmar. Si al firmarla la red pide mover
 * otra cosa, no se firma ([ChainFailure.NotAsShown]).
 *
 * [byAnyone]: la puede mandar cualquiera, porque el contrato no le pide permiso a nadie. Si la red pide el de quien la manda, el
 * contrato ya no es el que era, y no se firma.
 */
data class ContractCall(
    val contractId: String,
    val function: String,
    val args: List<CallArg>,
    val shown: List<TokenTransfer>? = null,
    val byAnyone: Boolean = false,
)

data class CallArg(val name: String, val value: SCValXdr)

/**
 * Quien firma una transacción: una cuenta `G…`, que es la fuente de la transacción y paga la
 * comisión. Para las funciones que piden la autorización de una dirección (`payer`, `resident`,
 * `proposer`), esa dirección es la de esta cuenta.
 *
 * Una wallet passkey es un smart account `C…`: no firma la transacción, sino las entradas de
 * autorización de su dirección (`SorobanAuthorizationEntry`) con la passkey, y la transacción la
 * paga otra cuenta. Esa firma no pasa por esta puerta: la hace el kit de smart accounts
 * ([SmartAccountCaller], C2), y la puerta solo lee después la transacción por su hash
 * ([ContractInvoker.transaction]). Por eso las dos puertas, la real y la falsa de los tests,
 * rechazan un firmante que no sea `G…` antes de construir nada ([unsupportedSigner]), y el cliente
 * lo devuelve como `UNAUTHORIZED`.
 */
interface TxSigner {
    val accountId: String

    suspend fun sign(transaction: Transaction)
}

/**
 * La precondición de [ContractInvoker.submit]: el fallo de autorización si [signer] no es una cuenta
 * `G…` (ver [TxSigner]), o `null` si puede firmar. La comparten la puerta real y la falsa, para que
 * un test con la falsa no acepte lo que la real rechaza.
 */
internal fun unsupportedSigner(signer: TxSigner): ChainFailure? =
    if (StrKey.isValidEd25519PublicKey(signer.accountId)) {
        null
    } else {
        ChainFailure.Host("Auth", "la cuenta que firma tiene que ser G…: ${signer.accountId}")
    }

/** Firmante con un par de claves en el teléfono (wallet de frase semilla). */
class KeyPairSigner(private val keyPair: KeyPair) : TxSigner {
    override val accountId: String = keyPair.getAccountId()

    override suspend fun sign(transaction: Transaction) {
        transaction.sign(keyPair)
    }
}
