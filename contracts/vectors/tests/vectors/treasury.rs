//! Vectores del Treasury: sus errores y su `upgraded`. El ejemplo de `execution_v2` (4.4) sale
//! del ciclo de vida de una propuesta, en `governance::events`: solo lo emite la ejecución de
//! una propuesta aprobada.

use crate::json::{self, Json};
use crate::{pool, stage};
use treasury::{TreasuryContract, TreasuryContractClient};

pub fn errors() -> Json {
    json::errors(&treasury::Error::spec_xdr())
}

/// `upgraded`, con el Treasury desplegado en el escenario del Pool, donde solo es una dirección.
pub fn events() -> Vec<Json> {
    let st = pool::deploy();
    let env = &st.env;
    let governance = stage::contract(env, "governance");
    env.register_at(
        &st.treasury,
        TreasuryContract,
        (&st.admin, &st.pool.address, &governance),
    );
    let wasm_hash = stage::upload(env, "treasury", TreasuryContract);
    TreasuryContractClient::new(env, &st.treasury).upgrade(&wasm_hash);
    vec![pool::example_of(
        env,
        "treasury",
        &st.treasury,
        "upgrade",
        &[],
        pool::upgraded(env, &wasm_hash),
    )]
}
