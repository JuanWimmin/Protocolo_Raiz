package com.raiz.app.data.chain

import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.Reward
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.xdr.SCValXdr
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cliente del contrato Rewards v2: lo que la app usa hoy (puntos, premios y canje), con los nombres
 * de argumentos de v2 (`payer`, `reward_id`).
 */
@Singleton
class RewardsClient @Inject constructor(
    invoker: ContractInvoker,
    deployments: DeploymentsV2Source,
) {
    private val calls = ChainCalls(invoker, deployments)

    suspend fun getPoints(payer: String): RaizResult<Long> =
        calls.read("rewards.get_points", { GET_POINTS.call(it.contracts.rewards.id, ScWrite.address(payer)) }) {
            ScRead.u64(it, "get_points")
        }

    suspend fun listRewards(territoryId: String): RaizResult<List<Reward>> =
        calls.read("rewards.list_rewards", { LIST_REWARDS.call(it.contracts.rewards.id, ScWrite.bytes32(territoryId)) }) { value ->
            ScRead.vec(value, "list_rewards").map(::decodeReward)
        }

    /** Canjea un premio con los puntos de quien firma (es el `payer`). Confirmado, devuelve el id del canje. */
    suspend fun redeem(signer: TxSigner, rewardId: Long, journal: TxJournal? = null): RaizResult<TxOutcome<Long>> =
        calls.submit(
            "rewards.redeem",
            signer,
            journal,
            { REDEEM.call(it.contracts.rewards.id, ScWrite.address(signer.accountId), ScWrite.u64(rewardId)) },
        ) { confirmed, _ -> ScRead.u64(confirmed.value.returnValue, "redeem") }

    /** Canjea un premio desde una wallet passkey (C5): el `payer` es el smart account de [account]. */
    suspend fun redeem(account: SmartAccountCaller, rewardId: Long): RaizResult<TxOutcome<Long>> =
        calls.submitThrough(
            "rewards.redeem",
            account,
            { REDEEM.call(it.contracts.rewards.id, ScWrite.address(account.accountId), ScWrite.u64(rewardId)) },
        ) { confirmed, _ -> ScRead.u64(confirmed.value.returnValue, "redeem") }

    companion object {
        private val BYTES32 = ScType.BytesN(32)

        val GET_POINTS = FunctionSpec("get_points", listOf(Param("payer", ScType.Address)), ScType.U64, fallible = false)
        val LIST_REWARDS = FunctionSpec("list_rewards", listOf(Param("territory_id", BYTES32)), ScType.Vec(ScType.Udt("Reward")), fallible = false)
        val REDEEM = FunctionSpec(
            "redeem",
            listOf(Param("payer", ScType.Address), Param("reward_id", ScType.U64)),
            ScType.U64,
            fallible = true,
        )

        /** Las funciones de Rewards que esta app invoca. */
        val FUNCTIONS = listOf(GET_POINTS, LIST_REWARDS, REDEEM)

        val REWARD = StructSpec(
            "Reward",
            listOf(
                Param("artisan", ScType.Address),
                Param("id", ScType.U64),
                Param("image_ref", ScType.Str),
                Param("name", ScType.Str),
                Param("points_cost", ScType.U64),
                Param("stock", ScType.U32),
                Param("territory_id", BYTES32),
            ),
        )
        val STRUCTS = listOf(REWARD)

        internal fun decodeReward(value: SCValXdr): Reward {
            val f = REWARD.read(value)
            return Reward(
                id = ScRead.u64(f["id"], f.label("id")),
                territoryId = ScRead.bytes32(f["territory_id"], f.label("territory_id")),
                artisan = ScRead.address(f["artisan"], f.label("artisan")),
                name = ScRead.string(f["name"], f.label("name")),
                imageRef = ScRead.string(f["image_ref"], f.label("image_ref")),
                pointsCost = ScRead.u64(f["points_cost"], f.label("points_cost")),
                stock = ScRead.u32(f["stock"], f.label("stock")),
            )
        }
    }
}
