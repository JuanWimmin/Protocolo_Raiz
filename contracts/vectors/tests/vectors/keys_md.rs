//! La tabla de clases de `docs/contracts/keys.md` tiene una fila por cada clase de
//! `contracts/key-classes.json` y del de `pocket`, ni más ni menos, con la misma durabilidad y el
//! mismo ciclo de vida. Compara contra los documentos que genera `key_classes`, que son los que se
//! guardan en esos archivos: si una clase cambia, el test falla hasta que cambian los dos.
//!
//! Solo mira las cuatro primeras columnas. La enumeración y las llamadas que extienden cada clave
//! no están en `key-classes.json`: las revisa quien cambia la tabla.

use crate::json::Json;
use std::collections::BTreeSet;
use std::path::Path;

/// El principio de la cabecera de la tabla: las cuatro columnas que se comparan.
const HEADER: &str = "| Contrato | Clave | Durabilidad | Ciclo de vida |";

/// Contrato, clave (la variante con sus argumentos, como en `Vote(u64, Address)`), durabilidad y
/// ciclo de vida.
type Row = (String, String, String, String);

pub fn check(documents: &[Json]) {
    let path = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("..")
        .join("..")
        .join("docs")
        .join("contracts")
        .join("keys.md");
    let text = std::fs::read_to_string(&path)
        .unwrap_or_else(|error| panic!("no se puede leer {}: {error}", path.display()));

    let mut rows = BTreeSet::new();
    for row in table(&text) {
        let repeated = row.clone();
        assert!(
            rows.insert(row),
            "docs/contracts/keys.md repite la fila {repeated:?}"
        );
    }
    let classes: BTreeSet<Row> = documents.iter().flat_map(classes).collect();

    let missing: Vec<&Row> = classes.difference(&rows).collect();
    let extra: Vec<&Row> = rows.difference(&classes).collect();
    assert!(
        missing.is_empty() && extra.is_empty(),
        "La tabla de clases de docs/contracts/keys.md no coincide con los key-classes.json.\n\
         Faltan: {missing:?}\nSobran: {extra:?}"
    );
}

/// Las filas de la tabla que empieza con `HEADER`: las líneas de tabla que siguen a la de
/// separación, hasta la primera que no lo es. Sin las comillas invertidas de cada celda.
fn table(text: &str) -> Vec<Row> {
    let headers = text.lines().filter(|line| line.starts_with(HEADER)).count();
    assert_eq!(
        headers, 1,
        "docs/contracts/keys.md tiene que tener una sola tabla que empiece con `{HEADER}`"
    );
    text.lines()
        .skip_while(|line| !line.starts_with(HEADER))
        .skip(2)
        .take_while(|line| line.starts_with('|'))
        .map(|line| {
            let cells: Vec<String> = line
                .split('|')
                .skip(1)
                .take(4)
                .map(|cell| cell.trim().trim_matches('`').to_string())
                .collect();
            assert_eq!(cells.len(), 4, "fila con menos de cuatro columnas: {line}");
            (
                cells[0].clone(),
                cells[1].clone(),
                cells[2].clone(),
                cells[3].clone(),
            )
        })
        .collect()
}

/// Las clases del documento de `key-classes.json`, como filas.
fn classes(document: &Json) -> BTreeSet<Row> {
    let mut rows = BTreeSet::new();
    let Json::Obj(contracts) = field(document, "contracts") else {
        panic!("`contracts` no es un objeto");
    };
    for (contract, entry) in contracts {
        let Json::Arr(classes) = field(entry, "classes") else {
            panic!("`classes` de {contract} no es una lista");
        };
        for class in classes {
            let variant = text(field(class, "variant"));
            let Json::Arr(args) = field(class, "args") else {
                panic!("`args` de {variant} no es una lista");
            };
            let args: Vec<&str> = args.iter().map(text).collect();
            let key = if args.is_empty() {
                variant.to_string()
            } else {
                format!("{variant}({})", args.join(", "))
            };
            rows.insert((
                contract.clone(),
                key,
                text(field(class, "durability")).to_string(),
                text(field(class, "lifecycle")).to_string(),
            ));
        }
    }
    rows
}

fn field<'a>(json: &'a Json, name: &str) -> &'a Json {
    match json {
        Json::Obj(fields) => fields
            .iter()
            .find(|(key, _)| key == name)
            .map(|(_, value)| value)
            .unwrap_or_else(|| panic!("falta el campo `{name}`")),
        _ => panic!("se esperaba un objeto con el campo `{name}`"),
    }
}

fn text(json: &Json) -> &str {
    match json {
        Json::Str(value) => value,
        _ => panic!("se esperaba una cadena"),
    }
}
