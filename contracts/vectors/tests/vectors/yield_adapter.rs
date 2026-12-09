//! Vectores del adaptador de rendimiento: sus errores. Los ejemplos de sus eventos van en
//! `events()`, con el mismo formato que los del Pool (ver `pool::events`).

use crate::json::{self, Json};

pub fn errors() -> Json {
    json::errors(&yield_adapter::Error::spec_xdr())
}

pub fn events() -> Vec<Json> {
    Vec::new()
}
