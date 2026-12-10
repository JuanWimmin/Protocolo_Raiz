//! Vectores de Rewards: sus errores y su `upgraded`, con el mismo formato que los eventos del
//! Pool (ver `pool::events`). Su `operator_set` es el mismo que el del Pool. Sus eventos de v1
//! (`redeem` y `claim`) no van: la sección 4 del plan no los lista.

use crate::json::{self, Json};
use crate::{pool, stage};
use rewards::{RewardsContract, RewardsContractClient};

pub fn errors() -> Json {
    json::errors(&rewards::Error::spec_xdr())
}

/// `upgraded`, con el Rewards del escenario del Pool.
pub fn events() -> Vec<Json> {
    let st = pool::deploy();
    let env = &st.env;
    let wasm_hash = stage::upload(env, "rewards", RewardsContract);
    RewardsContractClient::new(env, &st.rewards).upgrade(&wasm_hash);
    vec![pool::example_of(
        env,
        "rewards",
        &st.rewards,
        "upgrade",
        &[],
        pool::upgraded(env, &wasm_hash),
    )]
}
