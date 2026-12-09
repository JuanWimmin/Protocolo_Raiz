//! Vectores del Treasury: sus errores. El ejemplo de su evento (`execution_v2`, 4.4) sale del
//! ciclo de vida de una propuesta, en `governance::events`: solo lo emite la ejecución de una
//! propuesta aprobada. Aquí no queda ninguno más.

use crate::json::{self, Json};

pub fn errors() -> Json {
    json::errors(&treasury::Error::spec_xdr())
}

pub fn events() -> Vec<Json> {
    Vec::new()
}
