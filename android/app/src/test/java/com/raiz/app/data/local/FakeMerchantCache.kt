package com.raiz.app.data.local

import com.raiz.app.data.model.v2.Merchant

/** Las listas guardadas, en memoria y con la hora 0. */
class FakeMerchantCache : MerchantCache {
    val saved = mutableMapOf<String, List<Merchant>>()

    override suspend fun save(territoryId: String, merchants: List<Merchant>) {
        saved[territoryId] = merchants
    }

    override suspend fun all(): Map<String, SavedMerchants> = saved.mapValues { SavedMerchants(it.value, readAtMillis = 0) }
}
