// Cómo se enlazan los cinco contratos: el valor de cada argumento de cada constructor, sacado de
// los cinco IDs y de los roles. `config()` devuelve esos mismos campos con esos mismos nombres, así
// que lo que se le exige a `config()` sale de aquí también.
import { CONTRACT_NAMES, type ContractName } from "./constants.ts";
import { SECTION4_CONSTRUCTORS } from "./interface.ts";
import type { ConstructorArg } from "./schema.ts";

export interface Roles {
  readonly admin: string;
  readonly operator: string;
  readonly asset: string;
  readonly blendPool: string;
}

function valueFor(arg: string, ids: Readonly<Record<ContractName, string>>, roles: Roles): string {
  switch (arg) {
    case "admin":
      return roles.admin;
    case "operator":
      return roles.operator;
    case "asset":
      return roles.asset;
    case "blend_pool":
      return roles.blendPool;
    default:
      if ((CONTRACT_NAMES as readonly string[]).includes(arg)) return ids[arg as ContractName];
      throw new Error(`argumento de constructor sin valor conocido: ${arg}`);
  }
}

/** Argumentos de cada constructor, en el orden de la sección 4, con su valor. */
export function constructorArgs(
  ids: Readonly<Record<ContractName, string>>,
  roles: Roles,
): Record<ContractName, ConstructorArg[]> {
  const out = {} as Record<ContractName, ConstructorArg[]>;
  for (const name of CONTRACT_NAMES) {
    out[name] = SECTION4_CONSTRUCTORS[name].map((arg) => ({ name: arg.name, value: valueFor(arg.name, ids, roles) }));
  }
  return out;
}
