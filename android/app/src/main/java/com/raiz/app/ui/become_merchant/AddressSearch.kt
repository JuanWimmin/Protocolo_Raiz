package com.raiz.app.ui.become_merchant

import android.util.Log
import com.raiz.app.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * El resultado de buscar una dirección. [Found] trae la posición sin redondear: el ViewModel la
 * redondea a la celda al recibirla y no la guarda.
 */
sealed interface AddressSearchResult {
    data class Found(val latitude: Double, val longitude: Double) : AddressSearchResult

    data object NotFound : AddressSearchResult

    data class HttpError(val status: Int) : AddressSearchResult

    data object NetworkError : AddressSearchResult
}

/** La búsqueda de una dirección del registro de comercio. En la app, [MapboxAddressSearch]. */
fun interface AddressSearch {
    suspend fun search(query: String): AddressSearchResult
}

/**
 * La búsqueda con la geocodificación de Mapbox (API v5), la que la pantalla usaba antes. El texto
 * buscado va a Mapbox con el token público de la app: lo dice el consentimiento y no lo cubre la
 * frontera de privacidad (`com.raiz.app.privacy`). De la respuesta solo se lee el centro del
 * primer resultado, y el registro no lleva ni el texto ni la posición.
 */
class MapboxAddressSearch @Inject constructor() : AddressSearch {

    override suspend fun search(query: String): AddressSearchResult = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
            val url = "https://api.mapbox.com/geocoding/v5/mapbox.places/$encoded.json?access_token=${BuildConfig.MAPBOX_TOKEN}&country=co&limit=1"
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                readTimeout = TIMEOUT_MS
                connectTimeout = TIMEOUT_MS
                requestMethod = "GET"
            }
            try {
                val status = connection.responseCode
                if (status != HttpURLConnection.HTTP_OK) {
                    Log.w(TAG, "Geocodificación: HTTP $status")
                    return@withContext AddressSearchResult.HttpError(status)
                }
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val features = JSONObject(body).getJSONArray("features")
                if (features.length() == 0) return@withContext AddressSearchResult.NotFound
                // Mapbox da el centro como [longitud, latitud].
                val feat = features.getJSONObject(0)
                val center = feat.getJSONArray("center")
                AddressSearchResult.Found(latitude = center.getDouble(1), longitude = center.getDouble(0))
            } finally {
                connection.disconnect()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Geocodificación: ${e.javaClass.simpleName}")
            AddressSearchResult.NetworkError
        }
    }

    private companion object {
        const val TAG = "RAIZ"
        const val TIMEOUT_MS = 8_000
    }
}
