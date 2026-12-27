package com.raiz.app.data.pocket

/** Lo que liga la atestación de las llaves a su bolsillo. */
object Attestation {
    private const val CHALLENGE_DOMAIN = "RAIZ/POCKET/ATTEST/v1"
    private const val BUNDLE_DOMAIN = "RAIZ/POCKET/BUNDLE/v1"

    /** El reto con el que se generan las llaves, el mismo para todas. Por eso `pocket_id` se elige antes. */
    fun challenge(pocket: PocketRef): ByteArray = sha256(CHALLENGE_DOMAIN.toByteArray() + pocket.toBytes())

    /**
     * Las cadenas de certificados en DER, en el orden de los índices y cada una desde el certificado de la llave. El
     * `attestation_hash` del bolsillo es el SHA-256 de este paquete.
     */
    fun bundle(chains: List<List<ByteArray>>): ByteArray {
        var bundle = BUNDLE_DOMAIN.toByteArray() + u32(chains.size.toLong())
        for (chain in chains) {
            bundle += u32(chain.size.toLong())
            for (certificate in chain) bundle += u32(certificate.size.toLong()) + certificate
        }
        return bundle
    }
}
