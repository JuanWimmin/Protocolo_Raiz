package com.raiz.app.data.local

import com.raiz.app.data.model.v2.Merchant

/** Las listas guardadas, en memoria y con la hora 0. */
class FakeMerchantCache : MerchantCache {
    val saved = mutableMapOf<String, List<Merchant>>()

    /** Lo que tarda en leerlas. */
    var before: suspend () -> Unit = {}

    override suspend fun save(territoryId: String, merchants: List<Merchant>) {
        saved[territoryId] = merchants
    }

    override suspend fun all(): Map<String, SavedMerchants> {
        before()
        return saved.mapValues { SavedMerchants(it.value, readAtMillis = 0) }
    }
}
