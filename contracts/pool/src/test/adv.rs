//! Revisión adversarial del E2: intentos de romper CT-PAY-04 y CT-PAY-05.
//! Es parte de la suite: fija lo que la revisión comprobó y los límites conocidos que
//! documentan docs/contracts/limits.md y roles.md.

use super::*;

// ─────────────────────────────────────────────────────────────────────────────
// Contratos de apoyo
// ─────────────────────────────────────────────────────────────────────────────

/// Un intermediario que, con la firma que tenga el pagador, intenta dos pagos iguales en la
/// misma transacción. Devuelve el aporte del primero y cómo terminó el segundo: 0 si pagó,
/// 1 si el Pool devolvió un error suyo, 2 si el host abortó la llamada (falta de firma).
#[contract]
pub struct TwicePayer;

#[contractimpl]
impl TwicePayer {
    pub fn pay_twice(
        env: Env,
        pool: Address,
        payer: Address,
        merchant: Address,
        price: i128,
        contribute: bool,
    ) -> (i128, u32) {
        let pool = PoolContractClient::new(&env, &pool);
        let first = pool.pay_merchant(&payer, &merchant, &price, &contribute);
        let second = match pool.try_pay_merchant(&payer, &merchant, &price, &contribute) {
            Ok(_) => 0,
            Err(Ok(_)) => 1,
            Err(Err(_)) => 2,
        };
        (first, second)
    }
}

/// La entrada de autorización de un `PayerAccount` para `pay_merchant` con esas
/// transferencias. El nonce lo fija el generador del entorno al construirla: la misma entrada
/// enviada dos veces lleva el mismo nonce, como una firma reenviada.
fn payer_account_entry(
    env: &Env,
    s: &Stack,
    payer: &Address,
    (merchant, price, contribute): (&Address, i128, bool),
    transfers: &[(Address, i128)],
) -> xdr::SorobanAuthorizationEntry {
    let sub_invokes: std::vec::Vec<MockAuthInvoke> = transfers
        .iter()
        .map(|(to, amount)| MockAuthInvoke {
            contract: &s.usdc_addr,
            fn_name: "transfer",
            args: (payer, to, *amount).into_val(env),
            sub_invokes: &[],
        })
        .collect();
    let mut entry = xdr::SorobanAuthorizationEntry::from(&MockAuth {
        address: payer,
        invoke: &MockAuthInvoke {
            contract: &s.client.address,
            fn_name: "pay_merchant",
            args: (payer, merchant, price, contribute).into_val(env),
            sub_invokes: &sub_invokes,
        },
    });
    let xdr::SorobanCredentials::Address(credentials) = &mut entry.credentials else {
        unreachable!()
    };
    credentials.signature = ScVal::Bool(true);
    entry
}

/// El emisor del activo, leído del nombre del SAC (`CODIGO:EMISOR`).
fn issuer_of(env: &Env, s: &Stack) -> Address {
    let mut bytes = std::vec![0u8; s.usdc_name.len() as usize];
    s.usdc_name.copy_into_slice(&mut bytes);
    let name = std::string::String::from_utf8(bytes).unwrap();
    let issuer = name.split(':').nth(1).unwrap();
    Address::from_str(env, issuer)
}

// ─────────────────────────────────────────────────────────────────────────────
// CT-PAY-05: ¿sirve una firma para dos pagos?
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_pay05_a_signature_pays_once_even_resent_or_inside_one_transaction() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let pool = s.client.address.clone();
    let payer = env.register(PayerAccount, ());
    s.usdc_admin.mint(&payer, &1_000_000_000);
    let (price, contribution) = (42_000_000i128, 840_000i128);
    let both = [(merchant.clone(), price), (pool.clone(), contribution)];
    let watched = watched(&s, &payer, &merchant);
    let start = balances(&s, &watched);

    // 1. La misma entrada firmada, enviada dos veces (el relayer la reenvía).
    let signed = payer_account_entry(&env, &s, &payer, (&merchant, price, true), &both);
    env.set_auths(&[signed.clone()]);
    assert_eq!(
        s.client.try_pay_merchant(&payer, &merchant, &price, &true),
        Ok(Ok(contribution))
    );
    let after_one = balances(&s, &watched);
    env.set_auths(&[signed.clone()]);
    let resent = s.client.try_pay_merchant(&payer, &merchant, &price, &true);
    std::println!("misma firma reenviada: {resent:?}");
    assert_eq!(resent, Err(NO_AUTH));
    assert_eq!(balances(&s, &watched), after_one);
    assert_eq!(fund(&s, &id), (contribution, contribution, 1));

    // 2. Una sola firma y dos pagos dentro de la misma transacción, desde un intermediario:
    // el primero pasa y el segundo lo aborta el host.
    let twice = TwicePayerClient::new(&env, &env.register(TwicePayer, ()));
    let one = payer_account_entry(&env, &s, &payer, (&merchant, price, true), &both);
    env.set_auths(&[one]);
    let doubled = twice.try_pay_twice(&pool, &payer, &merchant, &price, &true);
    std::println!("dos pagos con una firma en una transacción: {doubled:?}");
    assert_eq!(doubled, Ok(Ok((contribution, 2))));
    assert_eq!(
        deltas(&start, &balances(&s, &watched)),
        payment_deltas(watched.len(), 2 * price, 2 * contribution)
    );
    assert_eq!(fund(&s, &id), (2 * contribution, 2 * contribution, 2));

    // Control: con dos firmas (dos nonces) el mismo intermediario sí paga dos veces.
    let a = payer_account_entry(&env, &s, &payer, (&merchant, price, true), &both);
    let b = payer_account_entry(&env, &s, &payer, (&merchant, price, true), &both);
    env.set_auths(&[a, b]);
    let control = twice.try_pay_twice(&pool, &payer, &merchant, &price, &true);
    std::println!("control con dos firmas: {control:?}");
    assert_eq!(control, Ok(Ok((contribution, 0))));
    assert_eq!(
        deltas(&start, &balances(&s, &watched)),
        payment_deltas(watched.len(), 4 * price, 4 * contribution)
    );
    assert_eq!(fund(&s, &id), (4 * contribution, 4 * contribution, 4));
}

// ─────────────────────────────────────────────────────────────────────────────
// CT-PAY-05: ¿puede quien envía la transacción cambiar algo que el pagador no firmó?
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_pay05_the_signature_does_not_fix_which_fund_gets_the_contribution() {
    let env = Env::default();
    let s = setup(&env);
    let (home, merchant) = territory_with_merchant(&env, &s.client);
    let elsewhere = territory_id(&env);
    s.client
        .register_territory(&elsewhere, &text(&env, "Otro"));
    let pool = s.client.address.clone();
    let payer = env.register(PayerAccount, ());
    s.usdc_admin.mint(&payer, &1_000_000_000);
    let (price, contribution) = (42_000_000i128, 840_000i128);
    let both = [(merchant.clone(), price), (pool.clone(), contribution)];

    // El pagador firma cuando el comercio está en `home`: comercio, precio, bandera y las dos
    // transferencias (al comercio y al Pool). Nada de lo firmado nombra el territorio.
    let signed = payer_account_entry(&env, &s, &payer, (&merchant, price, true), &both);

    // Antes de enviarla, el operador (la cuenta por la que firma el relayer, D-19 y D-26)
    // da de baja al comercio y lo registra en otro territorio. Lo firma solo el operador.
    sign(
        &env,
        &s.operator,
        &pool,
        "deregister_merchant",
        (&s.operator, &merchant).into_val(&env),
    );
    s.client.deregister_merchant(&s.operator, &merchant);
    sign(
        &env,
        &s.operator,
        &pool,
        "register_merchant",
        (
            &merchant,
            &elsewhere,
            text(&env, "Cafe"),
            Symbol::new(&env, "cafe"),
            0i32,
            0i32,
            consent(&env),
        )
            .into_val(&env),
    );
    register_in(&env, &s.client, &merchant, &elsewhere);

    // La firma del pagador sigue valiendo, y el aporte llega al fondo de otro territorio.
    env.set_auths(&[signed]);
    assert_eq!(
        s.client.try_pay_merchant(&payer, &merchant, &price, &true),
        Ok(Ok(contribution))
    );
    std::println!(
        "fondo de home: {:?}; fondo de elsewhere: {:?}",
        fund(&s, &home),
        fund(&s, &elsewhere)
    );
    assert_eq!(fund(&s, &home), (0, 0, 0));
    assert_eq!(fund(&s, &elsewhere), (contribution, contribution, 1));

    // Lo que la cuenta del pagador tuvo delante para aprobar: la llamada y las dos
    // transferencias; ningún territorio.
    let approved: Vec<Context> = env.as_contract(&payer, || {
        env.storage()
            .instance()
            .get(&symbol_short!("approved"))
            .unwrap()
    });
    let bytes: std::vec::Vec<u8> = approved
        .iter()
        .flat_map(|context| {
            let val: Val = context.into_val(&env);
            ScVal::try_from_val(&env, &val)
                .unwrap()
                .to_xdr(Limits::none())
                .unwrap()
        })
        .collect();
    assert!(!contains(&bytes, &home.to_array()));
    assert!(!contains(&bytes, &elsewhere.to_array()));
}

// ─────────────────────────────────────────────────────────────────────────────
// CT-PAY-04: pagador igual a un contrato de RAÍZ
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_pay04_no_raiz_contract_can_be_the_payer() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    // El fondo tiene 100 USDC custodiados por el Pool.
    let feeder = Address::generate(&env);
    s.usdc_admin.mint(&feeder, &10_000_000_000);
    s.client
        .pay_merchant(&feeder, &merchant, &5_000_000_000, &true);
    let pool = s.client.address.clone();
    // Rewards y el adapter no custodian nada; se les da saldo para que la transferencia,
    // si se autorizara, pudiera hacerse.
    s.usdc_admin.mint(&s.rewards_addr, &100_000_000);
    s.usdc_admin.mint(&s.adapter_addr, &100_000_000);
    let price = 100_000_000i128;

    for payer in [pool.clone(), s.rewards_addr.clone(), s.adapter_addr.clone()] {
        let watched = watched(&s, &payer, &merchant);
        let before = balances(&s, &watched);
        // Una entrada a nombre del contrato, como la que mandaría quien quiere gastar su saldo.
        // `set_auths` y no `mock_auths`: este último pondría una cuenta de prueba en esa
        // dirección y taparía el contrato.
        let entry = xdr::SorobanAuthorizationEntry::from(&MockAuth {
            address: &payer,
            invoke: &MockAuthInvoke {
                contract: &pool,
                fn_name: "pay_merchant",
                args: (&payer, &merchant, price, false).into_val(&env),
                sub_invokes: &[MockAuthInvoke {
                    contract: &s.usdc_addr,
                    fn_name: "transfer",
                    args: (&payer, &merchant, price).into_val(&env),
                    sub_invokes: &[],
                }],
            },
        });
        env.set_auths(&[entry]);
        let result = s.client.try_pay_merchant(&payer, &merchant, &price, &false);
        std::println!("pagador {payer:?}: {result:?}");
        assert!(result.is_err());
        assert_eq!(balances(&s, &watched), before);
    }
    assert_eq!(fund(&s, &id), (100_000_000, 100_000_000, 1));
}

#[test]
fn adv_pay04_payer_equal_to_merchant_conserves() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    s.usdc_admin.mint(&merchant, &1_000_000_000);
    let (price, contribution) = (42_000_000i128, 840_000i128);
    let watched = watched(&s, &merchant, &merchant);
    let before = balances(&s, &watched);
    assert_eq!(
        s.client.pay_merchant(&merchant, &merchant, &price, &true),
        contribution
    );
    let moved = deltas(&before, &balances(&s, &watched));
    std::println!("pagador = comercio: variaciones {moved:?}");
    // Pagador y comercio son la misma dirección (posiciones 0 y 1): pierde solo el aporte.
    let mut expected = std::vec![0i128; watched.len()];
    expected[0] = -contribution;
    expected[1] = -contribution;
    expected[2] = contribution;
    assert_eq!(moved, expected);
    assert_eq!(moved[1] + moved[2], 0);
    assert_eq!(fund(&s, &id), (contribution, contribution, 1));
}

// ─────────────────────────────────────────────────────────────────────────────
// D-25: el constructor no se puede volver a llamar
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_ctor_the_constructor_cannot_be_called_after_deploy() {
    let env = Env::default();
    let s = setup(&env);
    let thief = Address::generate(&env);
    let args: Vec<Val> = (
        &thief,
        &Address::generate(&env),
        &s.usdc_addr,
        &thief,
        &s.rewards_addr,
        &s.adapter_addr,
    )
        .into_val(&env);
    let result = env.try_invoke_contract::<(), soroban_sdk::Error>(
        &s.client.address,
        &Symbol::new(&env, "__constructor"),
        args,
    );
    std::println!("__constructor tras desplegar: {result:?}");
    assert!(result.is_err());
    let config = s.client.config();
    assert_eq!(config.admin, s.admin);
    assert_eq!(config.treasury, s.treasury);
}

// ─────────────────────────────────────────────────────────────────────────────
// CT-PAY-04: un saldo que no es el que se cree (el emisor del activo)
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_pay04_with_the_issuer_as_payer_or_merchant_the_sum_is_not_zero() {
    let env = Env::default();
    let s = setup(&env);
    let issuer = issuer_of(&env, &s);
    let pool = s.client.address.clone();
    let (price, contribution) = (42_000_000i128, 840_000i128);

    // 1. Paga el emisor (mock_all_auths de `setup`: su firma está).
    let (_, merchant) = territory_with_merchant(&env, &s.client);
    let three = [issuer.clone(), merchant.clone(), pool.clone()];
    let before = balances(&s, &three);
    assert_eq!(
        s.client.pay_merchant(&issuer, &merchant, &price, &true),
        contribution
    );
    let moved = deltas(&before, &balances(&s, &three));
    std::println!("emisor como pagador: variaciones {moved:?}, suma {}", moved.iter().sum::<i128>());
    assert_eq!(moved, std::vec![0, price, contribution]);
    assert_eq!(moved.iter().sum::<i128>(), price + contribution);

    // 2. El operador registra al emisor como comercio y alguien le paga.
    let territory = territory_id(&env);
    s.client.register_territory(&territory, &text(&env, "Emisor"));
    register_in(&env, &s.client, &issuer, &territory);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &(price + contribution));
    let three = [payer.clone(), issuer.clone(), pool.clone()];
    let before = balances(&s, &three);
    assert_eq!(
        s.client.pay_merchant(&payer, &issuer, &price, &true),
        contribution
    );
    let moved = deltas(&before, &balances(&s, &three));
    std::println!("emisor como comercio: variaciones {moved:?}, suma {}", moved.iter().sum::<i128>());
    assert_eq!(moved, std::vec![-(price + contribution), 0, contribution]);
    assert_eq!(moved.iter().sum::<i128>(), -price);
}

// ─────────────────────────────────────────────────────────────────────────────
// CT-PAY-04: lo que el pago llama por dentro (Rewards) en los bordes
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_pay04_rewards_saturates_points_and_never_blocks_a_payment() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let rewards = RewardsContractClient::new(&env, &s.rewards_addr);
    let payer = Address::generate(&env);

    // Aporte de 2^64 puntos exactos: con `as u64` daba 0 puntos; ahora satura.
    let c1 = (u64::MAX as i128 + 1) * 100_000;
    let p1 = c1 * 50;
    // Aporte de u64::MAX puntos.
    let c2 = u64::MAX as i128 * 100_000;
    let p2 = c2 * 50;
    // Un aporte de un punto.
    let (p3, c3) = (5_000_000i128, 100_000i128);
    s.usdc_admin
        .mint(&payer, &(p1 + c1 + p2 + c2 + p3 + c3));

    assert_eq!(s.client.pay_merchant(&payer, &merchant, &p1, &true), c1);
    assert_eq!(rewards.get_points(&payer), u64::MAX);

    assert_eq!(s.client.pay_merchant(&payer, &merchant, &p2, &true), c2);
    assert_eq!(rewards.get_points(&payer), u64::MAX);

    // Con los puntos en el máximo, un pago con aporte sigue pasando: la suma de Rewards
    // satura y no revierte el pago, que mueve lo de siempre.
    let watched = watched(&s, &payer, &merchant);
    let before = balances(&s, &watched);
    assert_eq!(s.client.pay_merchant(&payer, &merchant, &p3, &true), c3);
    assert_eq!(rewards.get_points(&payer), u64::MAX);
    assert_eq!(
        deltas(&before, &balances(&s, &watched)),
        payment_deltas(watched.len(), p3, c3)
    );
    assert_eq!(fund(&s, &id).2, 3);
}
