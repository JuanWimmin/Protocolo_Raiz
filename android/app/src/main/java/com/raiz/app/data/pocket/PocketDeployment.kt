package com.raiz.app.data.pocket

import android.content.Context
import android.util.Log
import com.raiz.app.data.chain.DeploymentsV2
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.isAccount
import com.raiz.app.data.chain.isContract
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.RelayerHealth
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** El contrato del pago sin señal y las claves con las que el operador firma sus recibos. */
data class PocketDeployment(
    val networkPassphrase: String,
    val contract: String,
    val pool: String,
    val asset: String,
    val receiptKeys: List<String>,
) {
    /** ¿Atiende ese relayer este contrato, y firma los recibos con una clave que trae la app? */
    fun servedBy(health: RelayerHealth): Boolean =
        health.pocket?.contract == contract && health.pocket.receiptKey in receiptKeys
}

/** De dónde sale el despliegue. Un error quiere decir que el pago sin señal está apagado; el resto de la app sigue. */
fun interface PocketDeploymentSource {
    fun load(): RaizResult<PocketDeployment>
}

/**
 * Lee de los assets, una sola vez, la copia del `deployments.pocket.json` publicado y las claves de los recibos, que
 * van aparte: el despliegue no las trae.
 */
@Singleton
class PocketDeploymentLoader internal constructor(
    private val v2: DeploymentsV2Source,
    private val open: (String) -> InputStream,
) : PocketDeploymentSource {

    @Inject
    constructor(v2: DeploymentsV2Source, @ApplicationContext context: Context) : this(v2, { context.assets.open(it) })

    private val loaded: RaizResult<PocketDeployment> by lazy {
        when (val main = v2.load()) {
            is RaizResult.Success -> read(main.data)
            is RaizResult.Error -> main
        }
    }

    override fun load(): RaizResult<PocketDeployment> = loaded

    private fun read(main: DeploymentsV2): RaizResult<PocketDeployment> = try {
        val file = Json.decodeFromString<DeploymentFile>(text(DEPLOYMENT_FILE))
        val receiptKeys = text(RECEIPT_KEYS_FILE).lines().map { it.trim() }.filter { it.isNotEmpty() }
        require(file.schema == SCHEMA) { "esquema ${file.schema}" }
        require(isContract(file.id)) { "el contrato ${file.id} no es una dirección" }
        require(receiptKeys.isNotEmpty() && receiptKeys.all { isAccount(it) }) { "las claves de los recibos: $receiptKeys" }
        // Con otro Pool u otro activo, un sobre pagaría fuera de RAÍZ.
        require(file.networkPassphrase == main.networkPassphrase) { "es de otra red" }
        require(file.pool == main.contracts.pool.id) { "es de otro Pool" }
        require(file.asset.contract == main.asset.contract) { "es de otro activo" }
        RaizResult.Success(PocketDeployment(file.networkPassphrase, file.id, file.pool, file.asset.contract, receiptKeys))
    } catch (e: IOException) {
        off(e)
    } catch (e: IllegalArgumentException) {
        // También los fallos del JSON.
        off(e)
    }

    private fun text(file: String): String = open(file).bufferedReader().use { it.readText() }

    private fun off(why: Exception): RaizResult.Error {
        Log.w("RAIZ", "pago sin señal apagado: ${why.message}")
        return RaizResult.Error(RaizErrorCode.OFFLINE_PAYMENTS_OFF, DEPLOYMENT_FILE)
    }

    @Serializable
    private data class DeploymentFile(
        val schema: String,
        val network: String,
        val networkPassphrase: String,
        val release: String,
        val id: String,
        val wasmHash: String,
        val pool: String,
        val asset: AssetFile,
    )

    @Serializable
    private data class AssetFile(val contract: String, val code: String, val issuer: String)

    companion object {
        const val DEPLOYMENT_FILE = "deployments.pocket.json"

        /** Una clave `G…` por línea. */
        const val RECEIPT_KEYS_FILE = "pocket-receipt-keys.txt"

        private const val SCHEMA = "raiz-pocket-deployment/1"
    }
}
