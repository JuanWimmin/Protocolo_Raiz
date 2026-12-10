package com.raiz.app.data.chain

import android.content.Context
import android.util.Log
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lee `assets/deployments.v2.json` una vez y lo valida con [DeploymentsV2Parser]. Si falta o no es
 * válido, cada operación de v2 devuelve el error (sin arrancar a medias) y el diagnóstico va al
 * registro. El archivo de v1 y su lector (`DeploymentsLoader`) no se tocan.
 *
 * Sin el archivo, que no existe hasta el despliegue de v2, el error es explícito: `NOT_FOUND` con
 * [NO_DEPLOYMENT] como mensaje. Ninguna operación de v2 llega a la red ni usa una dirección por
 * defecto.
 *
 * [open] abre el archivo. En la app es `assets.open`, que lanza `FileNotFoundException` si no está;
 * `DeploymentsV2Test` le pasa el de `src/main/assets` del árbol.
 */
@Singleton
class DeploymentsV2Loader internal constructor(
    private val open: () -> InputStream,
) : DeploymentsV2Source {

    @Inject
    constructor(@ApplicationContext context: Context) : this({ context.assets.open(ASSET_FILE) })

    private val loaded: RaizResult<DeploymentsV2> by lazy { read() }

    override fun load(): RaizResult<DeploymentsV2> = loaded

    private fun read(): RaizResult<DeploymentsV2> {
        val text = try {
            open().bufferedReader().use { it.readText() }
        } catch (e: FileNotFoundException) {
            Log.w(TAG, "deployments v2: no existe assets/$ASSET_FILE")
            return RaizResult.Error(RaizErrorCode.NOT_FOUND, NO_DEPLOYMENT)
        } catch (e: IOException) {
            Log.w(TAG, "deployments v2: no se pudo leer assets/$ASSET_FILE: ${e.message}")
            return RaizResult.Error(RaizErrorCode.PARSE_ERROR, ASSET_FILE)
        }
        return when (val parsed = DeploymentsV2Parser.parse(text)) {
            is DeploymentsV2Parser.Parsed.Valid -> RaizResult.Success(parsed.deployments)
            is DeploymentsV2Parser.Parsed.Invalid -> {
                Log.w(TAG, "deployments v2: assets/$ASSET_FILE no es válido: ${parsed.problems.joinToString("; ")}")
                RaizResult.Error(RaizErrorCode.PARSE_ERROR, ASSET_FILE)
            }
        }
    }

    companion object {
        const val ASSET_FILE = "deployments.v2.json"

        /** El mensaje del error sin archivo: todavía no hay despliegue de v2. Va al registro. */
        const val NO_DEPLOYMENT = "sin despliegue v2: falta assets/$ASSET_FILE"

        private const val TAG = "RAIZ"
    }
}
