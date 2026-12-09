//! TTL de Governance (D-24 y sección 7.2.7 del plan del SOW 2), con los parámetros de testnet
//! y saltos de ledger: el constructor, CT-TTL-OP, CT-TTL-USER, una prueba por clase de clave
//! (`ct_ttl_governance_<clave>`) y una llamada que termina en error.
//!
//! Los saltos mueven el número de ledger y no la hora: una propuesta abierta sigue abierta.

use super::*;
use core::cell::Cell;
use raiz_common::{
    keys::{MAY_ARCHIVE, MUST_LIVE},
    testutils::{
        assert_entry_level, assert_entry_step, assert_entry_untouched, assert_operator_level,
        assert_shared_untouched, assert_user_level, entry_ttl, has_entry, instance_ttl, max_ttl,
        new_entry_ttl, operator_step, raise_entry_ttl, set_shared_ttl, shared_ttl, testnet_ttl,
        LOW_TTL,
    },
};

/// Governance con los parámetros de testnet y todas las autorizaciones simuladas.
fn ttl_setup<'a>(env: &Env) -> Ctx<'a> {
    testnet_ttl(env);
    let ctx = setup(env);
    env.mock_all_auths();
    ctx
}

/// El TTL con que nace una entrada que debe seguir viva: el mínimo y un paso.
fn born(env: &Env) -> u32 {
    new_entry_ttl(env) + operator_step(env)
}

/// Uno que no es nada en Governance.
fn nobody(env: &Env) -> Address {
    Address::generate(env)
}

// ─────────────────────────────────────────────────────────────────────────────
// Instancia y Wasm
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ttl_governance_constructor_leaves_instance_and_wasm_at_the_max() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let max = max_ttl(&env);
    assert_eq!(shared_ttl(&env, &ctx.client.address), (max, max));
}

#[test]
fn ct_ttl_op_governance_an_operator_call_raises_one_step_at_most() {
    {
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let new_operator = nobody(&env);
        assert_operator_level(&env, &ctx.client.address, "set_operator", &|| {
            ctx.client.set_operator(&new_operator)
        });
    }
    {
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let territory = territory_id(&env);
        assert_operator_level(&env, &ctx.client.address, "set_territory_admin", &|| {
            ctx.client
                .set_territory_admin(&territory, &ctx.territory_admin)
        });
    }
    // Emitir y revocar, con el operador como autoridad y con el admin del territorio.
    for own_admin in [false, true] {
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let territory = territory_id(&env);
        let issuer = if own_admin {
            ctx.client
                .set_territory_admin(&territory, &ctx.territory_admin);
            ctx.territory_admin.clone()
        } else {
            ctx.operator.clone()
        };
        assert_operator_level(&env, &ctx.client.address, "issue_credential", &|| {
            ctx.client
                .issue_credential(&issuer, &nobody(&env), &territory)
        });

        let residents: std::vec::Vec<Address> = (0..3).map(|_| nobody(&env)).collect();
        for resident in &residents {
            ctx.client.issue_credential(&issuer, resident, &territory);
        }
        let next = Cell::new(0);
        assert_operator_level(&env, &ctx.client.address, "revoke_credential", &|| {
            ctx.client
                .revoke_credential(&issuer, &residents[next.get()]);
            next.set(next.get() + 1);
        });
    }
}

#[test]
fn ct_ttl_user_governance_a_user_call_raises_one_day_with_29_days_or_less() {
    {
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let (territory, _, residents) = setup_territory_with_residents(&env, &ctx, 1);
        assert_user_level(&env, &ctx.client.address, "create_proposal", &|| {
            propose(&env, &ctx, &residents[0], &territory, 3);
        });
    }
    {
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let (territory, _, residents) = setup_territory_with_residents(&env, &ctx, 4);
        let proposal = propose(&env, &ctx, &residents[0], &territory, 3);
        let next = Cell::new(0);
        assert_user_level(&env, &ctx.client.address, "vote", &|| {
            ctx.client.vote(&residents[next.get()], &proposal, &true);
            next.set(next.get() + 1);
        });
    }
    {
        // `tally` de propuestas ya cerradas: cada una pasa de Active a Rejected.
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let (territory, _, residents) = setup_territory_with_residents(&env, &ctx, 1);
        let proposals: std::vec::Vec<u64> = (0..4)
            .map(|_| propose(&env, &ctx, &residents[0], &territory, 3))
            .collect();
        env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
        let next = Cell::new(0);
        assert_user_level(&env, &ctx.client.address, "tally", &|| {
            assert_eq!(
                ctx.client.tally(&proposals[next.get()]),
                ProposalStatus::Rejected
            );
            next.set(next.get() + 1);
        });
    }
    {
        // `mark_executed` lo llama el Treasury dentro de `execute_proposal`: nivel de usuario.
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let proposals: std::vec::Vec<u64> = (0..4).map(|_| passed_proposal(&env, &ctx)).collect();
        let next = Cell::new(0);
        assert_user_level(&env, &ctx.client.address, "mark_executed", &|| {
            ctx.client.mark_executed(&proposals[next.get()]);
            next.set(next.get() + 1);
        });
    }
}

#[test]
fn ct_ttl_governance_reads_and_calls_that_change_nothing_leave_instance_and_wasm_alone() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (territory, _, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let proposal = propose(&env, &ctx, &residents[0], &territory, 3);

    assert_shared_untouched(&env, id, "config", &|| {
        ctx.client.config();
    });
    assert_shared_untouched(&env, id, "get_proposal", &|| {
        ctx.client.get_proposal(&proposal);
    });
    assert_shared_untouched(&env, id, "get_credential", &|| {
        ctx.client.get_credential(&residents[0]);
    });
    assert_shared_untouched(&env, id, "get_census", &|| {
        ctx.client.get_census(&territory);
    });
    assert_shared_untouched(&env, id, "list_active_proposals", &|| {
        ctx.client.list_active_proposals(&territory);
    });
    // `tally` de una propuesta que sigue abierta no cambia nada: es una lectura.
    assert_shared_untouched(&env, id, "tally de una propuesta abierta", &|| {
        assert_eq!(ctx.client.tally(&proposal), ProposalStatus::Active);
    });
    // Ni la de una propuesta ya contada: devuelve el estado guardado.
    let counted = propose(&env, &ctx, &residents[0], &territory, 3);
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(ctx.client.tally(&counted), ProposalStatus::Rejected);
    assert_shared_untouched(&env, id, "tally de una propuesta ya contada", &|| {
        assert_eq!(ctx.client.tally(&counted), ProposalStatus::Rejected);
    });
}

#[test]
fn ct_ttl_governance_a_call_that_ends_in_error_extends_nothing() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (territory, _, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let proposal = propose(&env, &ctx, &residents[0], &territory, 3);
    ctx.client.vote(&residents[0], &proposal, &true);

    // Las dos entradas que `vote` lee antes de ver que el voto se repite, con el TTL de la
    // instancia; y todo abajo, para que se notara cualquier extensión.
    let keys = [
        DataKey::Proposal(proposal),
        DataKey::Credential(residents[0].clone()),
    ];
    let shared = instance_ttl(&env, id);
    for key in &keys {
        raise_entry_ttl(&env, id, key, shared);
    }
    set_shared_ttl(&env, id, LOW_TTL);

    assert_eq!(
        ctx.client.try_vote(&residents[0], &proposal, &true),
        Err(Ok(Error::AlreadyVoted))
    );
    for key in &keys {
        assert_eq!(entry_ttl(&env, id, key), LOW_TTL);
    }
    assert_eq!(shared_ttl(&env, id), (LOW_TTL, LOW_TTL));
}

// ─────────────────────────────────────────────────────────────────────────────
// Una prueba por clase de clave
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ttl_governance_territory_admin() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let territory = territory_id(&env);
    let key = DataKey::TerritoryAdmin(territory.clone());
    assert_eq!(key.class(), MUST_LIVE);

    ctx.client
        .set_territory_admin(&territory, &ctx.territory_admin);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    // La lee la autoridad emisora al emitir y al revocar; la reescribe el admin.
    assert_entry_level(&env, id, &key, "issue_credential", &|| {
        ctx.client
            .issue_credential(&ctx.territory_admin, &nobody(&env), &territory)
    });
    let resident = nobody(&env);
    ctx.client
        .issue_credential(&ctx.territory_admin, &resident, &territory);
    assert_entry_step(&env, id, &key, "revoke_credential", &|| {
        ctx.client
            .revoke_credential(&ctx.territory_admin, &resident)
    });
    assert_entry_step(&env, id, &key, "set_territory_admin", &|| {
        ctx.client
            .set_territory_admin(&territory, &ctx.territory_admin)
    });
}

#[test]
fn ct_ttl_governance_credential() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let territory = territory_id(&env);
    let resident = nobody(&env);
    let key = DataKey::Credential(resident.clone());
    assert_eq!(key.class(), MUST_LIVE);

    ctx.client
        .issue_credential(&ctx.operator, &resident, &territory);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "get_credential", &|| {
        ctx.client.get_credential(&resident);
    });
    assert_entry_step(&env, id, &key, "create_proposal", &|| {
        propose(&env, &ctx, &resident, &territory, 3);
    });
    let proposal = propose(&env, &ctx, &resident, &territory, 3);
    assert_entry_step(&env, id, &key, "vote", &|| {
        ctx.client.vote(&resident, &proposal, &true)
    });

    // Revocada, ya no existe: no queda nada que extender.
    ctx.client.revoke_credential(&ctx.operator, &resident);
    assert!(!has_entry(&env, id, &key));
}

#[test]
fn ct_ttl_governance_proposal() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (territory, _, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let proposal = propose(&env, &ctx, &residents[0], &territory, 3);
    let key = DataKey::Proposal(proposal);
    // Vive siempre, también cerrada o ejecutada.
    assert_eq!(key.class(), MUST_LIVE);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "get_proposal", &|| {
        ctx.client.get_proposal(&proposal);
    });
    assert_entry_step(&env, id, &key, "list_active_proposals", &|| {
        ctx.client.list_active_proposals(&territory);
    });
    assert_entry_step(&env, id, &key, "tally de una abierta", &|| {
        ctx.client.tally(&proposal);
    });
    assert_entry_step(&env, id, &key, "vote", &|| {
        ctx.client.vote(&residents[0], &proposal, &true)
    });
    for resident in &residents[1..4] {
        ctx.client.vote(resident, &proposal, &true);
    }
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_entry_step(&env, id, &key, "tally que la cierra", &|| {
        assert_eq!(ctx.client.tally(&proposal), ProposalStatus::Passed);
    });
    assert_entry_step(&env, id, &key, "tally de una ya contada", &|| {
        ctx.client.tally(&proposal);
    });
    assert_entry_step(&env, id, &key, "mark_executed", &|| {
        ctx.client.mark_executed(&proposal)
    });
    assert_entry_step(&env, id, &key, "get_proposal de una ejecutada", &|| {
        ctx.client.get_proposal(&proposal);
    });
}

#[test]
fn ct_ttl_governance_proposal_count() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let key = DataKey::ProposalCount;
    assert_eq!(key.class(), MUST_LIVE);

    // La crea el constructor.
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    let (territory, _, residents) = setup_territory_with_residents(&env, &ctx, 1);
    assert_entry_level(&env, id, &key, "create_proposal", &|| {
        propose(&env, &ctx, &residents[0], &territory, 3);
    });
}

#[test]
fn ct_ttl_governance_census() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let territory = territory_id(&env);
    let key = DataKey::Census(territory.clone());
    assert_eq!(key.class(), MUST_LIVE);

    // Nace al nombrar al admin del territorio.
    ctx.client
        .set_territory_admin(&territory, &ctx.territory_admin);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "get_census", &|| {
        ctx.client.get_census(&territory);
    });
    let resident = nobody(&env);
    assert_entry_step(&env, id, &key, "issue_credential", &|| {
        ctx.client
            .issue_credential(&ctx.territory_admin, &resident, &territory)
    });
    assert_entry_step(&env, id, &key, "create_proposal", &|| {
        propose(&env, &ctx, &resident, &territory, 3);
    });
    assert_entry_step(&env, id, &key, "revoke_credential", &|| {
        ctx.client
            .revoke_credential(&ctx.territory_admin, &resident)
    });
    assert_entry_step(&env, id, &key, "set_territory_admin", &|| {
        ctx.client
            .set_territory_admin(&territory, &ctx.territory_admin)
    });

    // Sin admin de territorio, nace con la primera credencial que emite el operador.
    let other = territory_id(&env);
    ctx.client
        .issue_credential(&ctx.operator, &nobody(&env), &other);
    assert_eq!(entry_ttl(&env, id, &DataKey::Census(other)), born(&env));
}

#[test]
fn ct_ttl_governance_territory_proposals() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (territory, _, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let key = DataKey::TerritoryProposals(territory.clone());
    assert_eq!(key.class(), MUST_LIVE);

    propose(&env, &ctx, &residents[0], &territory, 3);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "list_active_proposals", &|| {
        ctx.client.list_active_proposals(&territory);
    });
    assert_entry_step(&env, id, &key, "create_proposal", &|| {
        propose(&env, &ctx, &residents[0], &territory, 3);
    });
}

#[test]
fn ct_ttl_governance_vote() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (territory, _, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let proposal = propose(&env, &ctx, &residents[0], &territory, 3);
    let key = DataKey::Vote(proposal, residents[0].clone());
    assert_eq!(key.class(), MAY_ARCHIVE);

    // Nace con el mínimo, y nada lo extiende.
    ctx.client.vote(&residents[0], &proposal, &true);
    assert_eq!(entry_ttl(&env, id, &key), new_entry_ttl(&env));

    assert_entry_untouched(&env, id, &key, "repetir el voto, que falla", &|| {
        assert_eq!(
            ctx.client.try_vote(&residents[0], &proposal, &true),
            Err(Ok(Error::AlreadyVoted))
        );
    });
    assert_entry_untouched(&env, id, &key, "otro voto", &|| {
        ctx.client.vote(&residents[1], &proposal, &true)
    });
    for resident in &residents[2..4] {
        ctx.client.vote(resident, &proposal, &true);
    }
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_entry_untouched(&env, id, &key, "tally", &|| {
        ctx.client.tally(&proposal);
    });
    assert_entry_untouched(&env, id, &key, "mark_executed", &|| {
        ctx.client.mark_executed(&proposal)
    });
    assert_entry_untouched(&env, id, &key, "get_proposal", &|| {
        ctx.client.get_proposal(&proposal);
    });
}
