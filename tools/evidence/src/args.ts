// Lectura de argumentos a mano: `<comando> --opción valor --opción=valor --bandera`. Los errores
// nombran la opción, nunca repiten su valor (por si alguien pega ahí una clave por error).

export interface ArgSpec {
  /** Opciones que llevan valor. */
  readonly values: readonly string[];
  /** Opciones sin valor. */
  readonly flags: readonly string[];
}

export interface ParsedArgs {
  readonly values: ReadonlyMap<string, string>;
  readonly flags: ReadonlySet<string>;
  readonly errors: readonly string[];
}

export function parseArgs(argv: readonly string[], spec: ArgSpec): ParsedArgs {
  const values = new Map<string, string>();
  const flags = new Set<string>();
  const errors: string[] = [];
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]!;
    if (!arg.startsWith("--")) {
      errors.push(`argumento inesperado en la posición ${i + 1} (las opciones empiezan por --)`);
      continue;
    }
    const eq = arg.indexOf("=");
    const name = eq === -1 ? arg.slice(2) : arg.slice(2, eq);
    if (spec.flags.includes(name)) {
      if (eq !== -1) errors.push(`--${name} no lleva valor`);
      else flags.add(name);
      continue;
    }
    if (!spec.values.includes(name)) {
      errors.push(`opción desconocida: --${name}`);
      if (eq === -1 && i + 1 < argv.length && !argv[i + 1]!.startsWith("--")) i++;
      continue;
    }
    let value: string | undefined;
    if (eq !== -1) value = arg.slice(eq + 1);
    else if (i + 1 < argv.length && !argv[i + 1]!.startsWith("--")) value = argv[++i];
    if (value === undefined || value === "") {
      errors.push(`--${name} necesita un valor`);
      continue;
    }
    if (values.has(name)) {
      errors.push(`--${name} aparece más de una vez`);
      continue;
    }
    values.set(name, value);
  }
  return { values, flags, errors };
}
