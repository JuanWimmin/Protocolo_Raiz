//! Vectores del adaptador de rendimiento: sus errores y su `upgraded`, con el mismo formato que
//! los eventos del Pool (ver `pool::events`). Sus eventos de v1 (`supply` y `withdrw`) no van:
//! la sección 4 del plan no los lista.

use crate::json::{self, Json};
use crate::{pool, stage};
use soroban_sdk::Address;
use yield_adapter::{BlendAdapter, BlendAdapterClient};

pub fn errors() -> Json {
    json::errors(&yield_adapter::Error::spec_xdr())
}

/// `upgraded`, con el BlendAdapter de verdad en la dirección del adaptador. En el escenario del
/// Pool esa dirección la ocupa un adaptador de prueba, así que este va en un entorno propio. El
/// pool de Blend es solo una dirección: ni el constructor ni `upgrade` lo llaman.
pub fn events() -> Vec<Json> {
    let env = stage::env();
    let adapter = stage::contract(&env, "yield_adapter");
    env.register_at(
        &adapter,
        BlendAdapter,
        (
            &stage::account(&env, "admin"),
            &stage::contract(&env, "pool"),
            &stage::contract(&env, "blend-pool"),
            &Address::from_str(&env, stage::USDC_CONTRACT),
        ),
    );
    let wasm_hash = stage::upload(&env, "yield_adapter", BlendAdapter);
    BlendAdapterClient::new(&env, &adapter).upgrade(&wasm_hash);
    vec![pool::example_of(
        &env,
        "yield_adapter",
        &adapter,
        "upgrade",
        &[],
        pool::upgraded(&env, &wasm_hash),
    )]
}
