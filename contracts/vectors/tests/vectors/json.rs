//! JSON escrito a mano, lo justo para los vectores (sin dependencias nuevas), y la forma en que
//! los vectores muestran un `ScVal`: su tipo, su valor decodificado y su XDR en base64.

use soroban_sdk::xdr::{Limits, ReadXdr, ScSpecEntry, ScVal, WriteXdr};

/// Un valor JSON. Los objetos conservan el orden en que se escriben sus campos: así el archivo
/// sale siempre igual.
pub enum Json {
    Bool(bool),
    Int(i64),
    Str(String),
    Arr(Vec<Json>),
    Obj(Vec<(String, Json)>),
}

impl Json {
    /// El documento entero: dos espacios de sangría, saltos de línea LF y uno al final.
    pub fn render(&self) -> String {
        let mut out = String::new();
        self.write(&mut out, 0);
        out.push('\n');
        out
    }

    fn write(&self, out: &mut String, depth: usize) {
        match self {
            Json::Bool(value) => out.push_str(if *value { "true" } else { "false" }),
            Json::Int(value) => out.push_str(&value.to_string()),
            Json::Str(value) => quote(out, value),
            Json::Arr(items) if items.is_empty() => out.push_str("[]"),
            Json::Arr(items) => {
                out.push('[');
                for (i, item) in items.iter().enumerate() {
                    if i > 0 {
                        out.push(',');
                    }
                    newline(out, depth + 1);
                    item.write(out, depth + 1);
                }
                newline(out, depth);
                out.push(']');
            }
            Json::Obj(fields) if fields.is_empty() => out.push_str("{}"),
            Json::Obj(fields) => {
                out.push('{');
                for (i, (key, value)) in fields.iter().enumerate() {
                    if i > 0 {
                        out.push(',');
                    }
                    newline(out, depth + 1);
                    quote(out, key);
                    out.push_str(": ");
                    value.write(out, depth + 1);
                }
                newline(out, depth);
                out.push('}');
            }
        }
    }
}

fn newline(out: &mut String, depth: usize) {
    out.push('\n');
    for _ in 0..depth {
        out.push_str("  ");
    }
}

fn quote(out: &mut String, value: &str) {
    out.push('"');
    for c in value.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
}

/// Un objeto con esos campos, en ese orden.
pub fn obj<const N: usize>(fields: [(&str, Json); N]) -> Json {
    Json::Obj(
        fields
            .into_iter()
            .map(|(key, value)| (key.to_string(), value))
            .collect(),
    )
}

pub fn string(value: impl Into<String>) -> Json {
    Json::Str(value.into())
}

/// Una lista de cadenas.
pub fn strings(values: &[&str]) -> Json {
    Json::Arr(values.iter().map(|value| string(*value)).collect())
}

/// El XDR de un valor, en base64: como lo entrega el RPC.
pub fn base64(value: &impl WriteXdr) -> String {
    value.to_xdr_base64(Limits::none()).unwrap()
}

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// Una dirección como texto: `G…` o `C…`.
pub fn strkey(address: &soroban_sdk::Address) -> String {
    soroban_sdk::xdr::ScAddress::try_from(address)
        .unwrap()
        .to_string()
}

/// El tipo de un `ScVal`, con los nombres de la sección 4 del plan, y su valor decodificado.
/// Los enteros de 64 bits o más van como cadenas (no caben en un número de JavaScript); las
/// direcciones, como `G…` o `C…`; los bytes, en hexadecimal; un enum sin datos, como el nombre
/// de su variante (su tipo lo pone `field`).
pub fn decode(value: &ScVal) -> (&'static str, Json) {
    match value {
        ScVal::Bool(value) => ("bool", Json::Bool(*value)),
        ScVal::U32(value) => ("u32", Json::Int((*value).into())),
        ScVal::I32(value) => ("i32", Json::Int((*value).into())),
        ScVal::U64(value) => ("u64", string(value.to_string())),
        ScVal::I128(value) => ("i128", string(i128::from(value).to_string())),
        ScVal::Symbol(value) => ("Symbol", string(value.to_utf8_string().unwrap())),
        ScVal::String(value) => ("String", string(value.to_utf8_string().unwrap())),
        ScVal::Bytes(value) if value.len() == 32 => ("BytesN<32>", string(hex(value))),
        ScVal::Address(value) => ("Address", string(value.to_string())),
        // Un enum de variantes sin datos viaja como un vector con el nombre de la variante.
        ScVal::Vec(Some(items)) if matches!(items.as_slice(), [ScVal::Symbol(_)]) => {
            let [ScVal::Symbol(variant)] = items.as_slice() else {
                unreachable!();
            };
            ("enum", string(variant.to_utf8_string().unwrap()))
        }
        other => panic!("los vectores no tienen forma para {other:?}"),
    }
}

/// Los campos que llevan un enum sin datos, con el nombre de su tipo: el valor solo trae la
/// variante. Un campo enum que no esté aquí hace fallar el test hasta que se añada.
const ENUM_FIELDS: [(&str, &str); 1] = [("status", "ProposalStatus")];

/// El tipo de un campo: el de su valor o, si es un enum, el de `ENUM_FIELDS`.
fn type_of(name: &str, kind: &'static str) -> &'static str {
    if kind != "enum" {
        return kind;
    }
    ENUM_FIELDS
        .iter()
        .find(|(field, _)| *field == name)
        .map(|(_, enum_type)| *enum_type)
        .unwrap_or_else(|| panic!("{name}: falta el tipo de este enum en ENUM_FIELDS"))
}

/// Un valor con nombre: su tipo y su valor decodificado.
pub fn field(name: &str, value: &ScVal) -> Json {
    let (kind, decoded) = decode(value);
    obj([
        ("name", string(name)),
        ("type", string(type_of(name, kind))),
        ("value", decoded),
    ])
}

/// Un valor con nombre, y además su XDR.
pub fn field_with_xdr(name: &str, value: &ScVal) -> Json {
    let (kind, decoded) = decode(value);
    obj([
        ("name", string(name)),
        ("type", string(type_of(name, kind))),
        ("value", decoded),
        ("xdr", string(base64(value))),
    ])
}

/// Los errores de un contrato, sacados de su especificación (la misma que viaja en el Wasm):
/// nombre y número de cada variante, por número. Una variante nueva sale aquí sola, y el
/// archivo versionado deja de coincidir hasta que se regenera.
pub fn errors(spec: &[u8]) -> Json {
    let ScSpecEntry::UdtErrorEnumV0(spec) = ScSpecEntry::from_xdr(spec, Limits::none()).unwrap()
    else {
        panic!("no es la especificación de un enum de errores");
    };
    let mut cases: Vec<(u32, String)> = spec
        .cases
        .iter()
        .map(|case| (case.value, case.name.to_utf8_string().unwrap()))
        .collect();
    cases.sort();
    let mut codes: Vec<u32> = cases.iter().map(|(code, _)| *code).collect();
    codes.dedup();
    assert_eq!(codes.len(), cases.len(), "dos errores con el mismo número");
    Json::Arr(
        cases
            .into_iter()
            .map(|(code, name)| obj([("name", string(name)), ("code", Json::Int(code.into()))]))
            .collect(),
    )
}
