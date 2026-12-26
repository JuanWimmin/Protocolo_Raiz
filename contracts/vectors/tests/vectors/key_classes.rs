//! `contracts/key-classes.json` (7.2.7 del plan): de qué clase es cada clave de los cinco
//! contratos, para la CLI de TTL del E4 (10.2, «Completitud, en dos niveles»).
//!
//! Nada se escribe a mano. Las variantes y los tipos de sus argumentos salen de la
//! especificación de cada `DataKey` (la misma que viaja en el Wasm), y la clase de cada una, de
//! su `DataKey::class`, un `match` sin rama `_`: una variante nueva cambia el archivo, y el test
//! falla hasta que se regenera. Los roles de `raiz_common::Role` entran en los contratos que los
//! guardan, y eso se mira en la instancia de cada uno, recién desplegado.
//!
//! `pocket` va en un archivo propio, `vectors/pocket/key-classes.json`, con la misma forma: no se
//! despliega con los cinco, y la CLI de TTL compara el suyo con `deployments.json`.

use crate::json::{obj, string, strings, Json};
use crate::stage;
use governance::GovernanceContract;
use pocket::PocketContract;
use pool::PoolContract;
use raiz_common::keys::{Durability, KeyClass, MUST_LIVE};
use raiz_common::Role;
use rewards::RewardsContract;
use soroban_sdk::{
    testutils::storage::Instance as _,
    xdr::{Limits, ReadXdr, ScSpecEntry, ScSpecTypeDef, ScSpecUdtUnionCaseV0, ScVal},
    Address, Bytes, Env, IntoVal, Symbol, TryFromVal, Val,
};
use treasury::TreasuryContract;
use yield_adapter::BlendAdapter;

pub fn document() -> Json {
    let env = &stage::env();
    let [admin, operator] = ["admin", "operator"].map(|role| stage::account(env, role));
    let [pool, governance, treasury, rewards, adapter, asset, blend] = [
        "pool",
        "governance",
        "treasury",
        "rewards",
        "yield_adapter",
        "asset",
        "blend_pool",
    ]
    .map(|role| stage::contract(env, role));
    // Los constructores solo comprueban que las referencias son direcciones de contrato: ninguno
    // llama a otro, y da igual en qué orden se despliegan.
    env.register_at(
        &pool,
        PoolContract,
        (&admin, &operator, &asset, &treasury, &rewards, &adapter),
    );
    env.register_at(
        &governance,
        GovernanceContract,
        (&admin, &operator, &treasury),
    );
    env.register_at(&treasury, TreasuryContract, (&admin, &pool, &governance));
    env.register_at(&rewards, RewardsContract, (&admin, &operator, &pool));
    env.register_at(&adapter, BlendAdapter, (&admin, &pool, &blend, &asset));

    obj([
        ("schema", string("raiz-key-classes/1")),
        (
            "notes",
            strings(&[
                "Generado por el test `vectors` de contracts/vectors. No se edita a mano: UPDATE_VECTORS=1 cargo test -p raiz-vectors.",
                "De qué clase es cada clave de almacenamiento de los cinco contratos (sección 7.2.7 del plan). La CLI de TTL (10.2) comprueba contra este archivo su manifiesto: una entrada por cada clase de aquí, y ninguna más.",
                "classes: las variantes de raiz_common::Role que guarda el contrato (en cadena, Admin y Operator son claves como las de DataKey) y después las de su DataKey, en el orden en que se declaran. args: los tipos de los argumentos de la variante, como en la especificación del contrato.",
                "durability: instance (la clave vive dentro de la entrada de instancia del contrato y se extiende con ella) o persistent (una entrada propia, con su TTL). lifecycle: debe-vivir (el contrato la extiende un paso en cada llamada que termina bien y la lee o la escribe) o puede-archivarse (ninguna llamada la extiende; archivada, la restaura la transacción que la toque y la paga quien firma).",
                "instance y wasm: la entrada de instancia del contrato (ContractData con la clave LedgerKeyContractInstance) y la de su código (ContractCode, por el hash del Wasm). El constructor las deja en el máximo, y cada llamada que cambia estado las sube un paso al nivel de quien la paga. Las del yield_adapter las sube también el Pool, en deposit_idle_to_vault y redeem_from_vault.",
            ]),
        ),
        (
            "contracts",
            obj([
                (
                    "pool",
                    contract(env, &pool, &pool::DataKey::spec_xdr(), |key| {
                        pool::DataKey::try_from_val(env, key).unwrap().class()
                    }),
                ),
                (
                    "governance",
                    contract(env, &governance, &governance::DataKey::spec_xdr(), |key| {
                        governance::DataKey::try_from_val(env, key).unwrap().class()
                    }),
                ),
                (
                    "treasury",
                    contract(env, &treasury, &treasury::DataKey::spec_xdr(), |key| {
                        treasury::DataKey::try_from_val(env, key).unwrap().class()
                    }),
                ),
                (
                    "rewards",
                    contract(env, &rewards, &rewards::DataKey::spec_xdr(), |key| {
                        rewards::DataKey::try_from_val(env, key).unwrap().class()
                    }),
                ),
                (
                    "yield_adapter",
                    contract(env, &adapter, &yield_adapter::DataKey::spec_xdr(), |key| {
                        yield_adapter::DataKey::try_from_val(env, key)
                            .unwrap()
                            .class()
                    }),
                ),
            ]),
        ),
    ])
}

pub fn pocket() -> Json {
    let env = &stage::env();
    let [admin, operator] = ["admin", "operator"].map(|role| stage::account(env, role));
    let [pool, pocket, asset, treasury, rewards, adapter] = [
        "pool",
        "pocket",
        "asset",
        "treasury",
        "rewards",
        "yield_adapter",
    ]
    .map(|role| stage::contract(env, role));
    // Al desplegarse, `pocket` lee el activo del Pool.
    env.register_at(
        &pool,
        PoolContract,
        (&admin, &operator, &asset, &treasury, &rewards, &adapter),
    );
    env.register_at(&pocket, PocketContract, (&admin, &pool));

    obj([
        ("schema", string("raiz-key-classes/1")),
        (
            "notes",
            strings(&[
                "Generado por el test `vectors` de contracts/vectors. No se edita a mano: UPDATE_VECTORS=1 cargo test -p raiz-vectors.",
                "De qué clase es cada clave de almacenamiento del contrato pocket, con la forma de contracts/key-classes.json, que tiene las de los cinco contratos de v2.",
                "lifecycle: vive-hasta-su-plazo es una entrada que open deja viva hasta redeem_until + 518400 ledgers, unos 30 días después del último cobro posible del bolsillo, y que redeem alarga si se quedó corta. Después puede archivarse, y la restaura la transacción que la toque.",
                "instance y wasm: el constructor y upgrade los dejan en el máximo de la red. open y redeem los alargan hasta el plazo de su bolsillo, si les falta.",
            ]),
        ),
        (
            "contracts",
            obj([(
                "pocket",
                contract(env, &pocket, &pocket::DataKey::spec_xdr(), |key| {
                    pocket::DataKey::try_from_val(env, key).unwrap().class()
                }),
            )]),
        ),
    ])
}

/// Las clases del contrato desplegado en `id`. `data_key` es la especificación de su `DataKey`,
/// y `class_of`, la clase de una clave de ese enum.
fn contract(env: &Env, id: &Address, data_key: &[u8], class_of: impl Fn(&Val) -> KeyClass) -> Json {
    let stored = env.as_contract(id, || env.storage().instance().all());
    let roles = variants(env, &Role::spec_xdr())
        .into_iter()
        .filter(|role| stored.contains_key(role.key))
        .map(|role| {
            let class = Role::try_from_val(env, &role.key).unwrap().class();
            (role, class)
        });
    let keys = variants(env, data_key).into_iter().map(|key| {
        let class = class_of(&key.key);
        (key, class)
    });
    let classes: Vec<(Variant, KeyClass)> = roles.chain(keys).collect();

    // Todo lo que el constructor deja en la instancia tiene que estar clasificado como de
    // instancia: si no, su clase mentiría, y la CLI buscaría la clave donde no está.
    for key in stored.keys().iter() {
        let key = ScVal::try_from_val(env, &key).unwrap();
        let class = classes
            .iter()
            .find(|(variant, _)| variant.name == variant_name(&key))
            .map(|(_, class)| class.durability);
        assert_eq!(
            class,
            Some(Durability::Instance),
            "{key:?} está en la instancia de {id:?} y no está clasificada como de instancia"
        );
    }

    let classes = classes
        .into_iter()
        .map(|(variant, class)| {
            obj([
                ("variant", string(variant.name)),
                (
                    "args",
                    Json::Arr(variant.args.into_iter().map(string).collect()),
                ),
                ("durability", string(class.durability.name())),
                ("lifecycle", string(class.lifecycle.name())),
            ])
        })
        .collect();
    obj([
        ("instance", entry(MUST_LIVE)),
        ("wasm", entry(MUST_LIVE)),
        ("classes", Json::Arr(classes)),
    ])
}

/// El nombre de la variante de una clave guardada: el primer elemento de su vector.
// No se prueba a convertirla en un `Role` o un `DataKey` para ver cuál es: con un nombre que el
// enum no tiene, la conversión no devuelve un error, sino que detiene el entorno.
fn variant_name(key: &ScVal) -> String {
    match key {
        ScVal::Vec(Some(items)) => match items.as_slice().first() {
            Some(ScVal::Symbol(name)) => name.to_utf8_string().unwrap(),
            _ => panic!("{key:?} no empieza por el nombre de una variante"),
        },
        _ => panic!("{key:?} no es la clave de una variante"),
    }
}

/// La instancia y el Wasm: dos entradas persistentes que deben seguir vivas.
fn entry(class: KeyClass) -> Json {
    obj([
        ("durability", string(class.durability.name())),
        ("lifecycle", string(class.lifecycle.name())),
    ])
}

/// Una variante de un enum de claves: su nombre, los tipos de sus argumentos y una clave de
/// ejemplo, con argumentos cualesquiera de esos tipos.
pub(crate) struct Variant {
    pub(crate) name: String,
    args: Vec<String>,
    key: Val,
}

/// Las variantes de un enum de claves, en el orden en que se declaran, sacadas de su
/// especificación.
pub(crate) fn variants(env: &Env, spec: &[u8]) -> Vec<Variant> {
    let ScSpecEntry::UdtUnionV0(spec) = ScSpecEntry::from_xdr(spec, Limits::none()).unwrap() else {
        panic!("no es la especificación de un enum de claves");
    };
    spec.cases
        .iter()
        .map(|case| {
            let (name, types) = match case {
                ScSpecUdtUnionCaseV0::VoidV0(case) => (case.name.to_utf8_string().unwrap(), vec![]),
                ScSpecUdtUnionCaseV0::TupleV0(case) => {
                    (case.name.to_utf8_string().unwrap(), case.type_.to_vec())
                }
            };
            // En cadena, una clave es un vector con el nombre de la variante y sus argumentos.
            let mut key = soroban_sdk::Vec::<Val>::new(env);
            key.push_back(Symbol::new(env, &name).to_val());
            let mut args = Vec::new();
            for type_ in &types {
                let (type_name, sample) = argument(env, type_);
                args.push(type_name);
                key.push_back(sample);
            }
            Variant {
                name,
                args,
                key: key.to_val(),
            }
        })
        .collect()
}

/// El nombre de un tipo de argumento, como lo escribe la sección 4 del plan, y un valor
/// cualquiera de ese tipo. Un tipo que no esté aquí hace fallar el test hasta que se añada.
fn argument(env: &Env, type_: &ScSpecTypeDef) -> (String, Val) {
    match type_ {
        ScSpecTypeDef::U32 => ("u32".to_string(), 0u32.into_val(env)),
        ScSpecTypeDef::U64 => ("u64".to_string(), 0u64.into_val(env)),
        ScSpecTypeDef::Address => ("Address".to_string(), stage::contract(env, "key").to_val()),
        ScSpecTypeDef::BytesN(bytes) => (
            format!("BytesN<{}>", bytes.n),
            Bytes::from_slice(env, &vec![0; bytes.n as usize]).to_val(),
        ),
        other => panic!("{other:?}: falta su nombre en key_classes::argument"),
    }
}
