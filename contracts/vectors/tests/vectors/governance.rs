//! Vectores de Governance: sus errores. Los ejemplos de sus eventos (4.3) van en `events()`,
//! con el mismo formato que los del Pool (ver `pool::events`).

use crate::json::{self, Json};

pub fn errors() -> Json {
    json::errors(&governance::Error::spec_xdr())
}

pub fn events() -> Vec<Json> {
    Vec::new()
}
