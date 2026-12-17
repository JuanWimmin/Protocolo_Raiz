package com.raiz.app.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Espejo de `assets/deployments.json`, el despliegue de v1. La app solo toma de aquí la red y el
 * USDC del fondo, que son los mismos en v2; los contratos salen de `assets/deployments.v2.json`
 * (`data/chain/DeploymentsV2.kt`).
 */
@Serializable
data class Deployments(
    val network: String,
    val admin: String,
    @SerialName("admin_identity") val adminIdentity: String? = null,
    @SerialName("usdc_sac") val usdcSac: String,
    val pool: String,
    val governance: String,
    val treasury: String,
    val rewards: String,
    @SerialName("deployed_at") val deployedAt: String,
    // Campos opcionales — null si no están en deployments.json (backward-compat).
    // `ignoreUnknownKeys = true` en DeploymentsLoader hace que claves no
    // mapeadas aquí (p. ej. `protocol_fee_bps`, o las viejas `defindex_vault`/
    // `defindex_usdc` que puedan seguir presentes en el asset hasta el
    // re-deploy F1) se ignoren sin romper el parseo.
    /** Contrato `yield_adapter` de v1. */
    @SerialName("yield_adapter") val yieldAdapter: String? = null,
    /** Pool USDC de Blend v2 (TestnetV2). */
    @SerialName("blend_pool") val blendPool: String? = null,
    /**
     * Emisor (G...) del USDC para operaciones clásicas en Horizon (trustline,
     * balance, faucet). Si es null, se usa `admin` (deploy previo, USDC propio).
     * Es el USDC de Blend (el mismo que ya custodia el fondo tras el re-deploy
     * a Camino A).
     */
    @SerialName("usdc_issuer") val usdcIssuer: String? = null,
)
