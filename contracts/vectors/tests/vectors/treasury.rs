//! Vectores del Treasury: sus errores. El ejemplo de su evento (`execution_v2`, 4.4) va en
//! `events()`, con el mismo formato que los del Pool (ver `pool::events`).

use crate::json::{self, Json};

pub fn errors() -> Json {
    json::errors(&treasury::Error::spec_xdr())
}

pub fn events() -> Vec<Json> {
    Vec::new()
}
