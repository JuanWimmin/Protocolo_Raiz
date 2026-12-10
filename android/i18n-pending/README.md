# Migrar un módulo a los recursos de texto (ES/EN)

Cada `<módulo>.txt` de esta carpeta lista los archivos de un módulo de la interfaz que aún tienen
textos en el código. `scripts/check_ui_literals.py` falla si un archivo fuera de las listas tiene
literales con letras o usa `formatUsdc` o `toUsdc`, o si una lista nombra un archivo que ya no
existe o ya no los tiene. El módulo modelo es el de pago (`ui/pay/`). Pasos del PR de un módulo:
1. **Archivos.** `res/values/strings_<módulo>.xml` en inglés (natural, corto, vocabulario v2:
   contribution, merchant, territory, payer) y su par en `res/values-es/` con el español que la app
   ya muestra, sin reescribirlo salvo en los pasos 3 y 5 ("barrio", "turista" o "tip" se quedan); el
   PR lista cada cambio. Lo compartido, en `strings_common.xml` (`common_…`). Un texto igual en los
   dos idiomas (el sufijo "USDC") va en los dos: `translatable="false"` solo vale para `app_name`.
2. **Claves.** `<módulo>_<pantalla>_<elemento>` en snake_case (`pay_editing_title`). Argumentos con
   posición (`%1$s`, `%2$d`); en un plural o en un texto con argumentos, un `%` literal es `%%`.
3. **Plurales.** `<plurals>` con `one` y `other` en inglés, y `one`, `many` y `other` en español; la
   forma `one` corrige el singular ("Ganas 1 puntos" pasa a "Ganas 1 punto"). En la pantalla,
   `pluralStringResource(id, n, n)`, con `n.toQuantity()` si `n` es `Long` (`ui/i18n/UiText.kt`).
4. **Pantallas y ViewModels.** Los composables usan `stringResource`. El estado de un ViewModel
   lleva un `UiText`, nunca un `String` visible, que la pantalla resuelve con `.resolve()`:
   `UiText.Resource(id)`, `UiText.Plural(id, n.toQuantity(), listOf(n))` o `UiText.Usdc(stroops)`;
   un `UiText` puede ser argumento de otro. Un enum de `data/` (`PassportLevel`, `UserRole`; el
   script no mira `data/`) se muestra con un `textRes()` (`CategoryTexts.kt`), no con `.label`.
5. **Montos.** Un monto visible sale de `usdcText()` o de `UiText.Usdc`, nunca de `formatUsdc()`, de
   `"%.Nf".format(…)` ni de `toUsdc()`; en español, "4.5 USDC" pasa a "4,5 USDC". Un campo de monto
   toma un solo separador decimal, coma o punto, y no funde dos (cobros conserva el valor anterior);
   su placeholder sale de `usdcNumber(0, 2)`. Así, en inglés, la coma de miles se lee como decimal:
   en cobros, "1,000" es 1 USDC, y la pantalla enseña el monto ya formateado antes de cobrar.
6. **Errores.** En pantalla, `code.toUiText()` (`strings_errors.xml`); el `message`, solo en `Log`.
7. **Lo que no es texto visible** (rutas, claves, registros, datos de demostración) va con su motivo
   en `android/i18n-exceptions.txt`, como `text RAIZ` o `const ResidentTerritoryNames\.CENTRO_HISTORICO`. De
   lo ancha que sea, el script solo rechaza un `const` que no sea un nombre calificado literal
   (salvo el comodín de rutas de su lista) y la excepción que eximiría uno de sus textos de muestra;
   lo demás lo revisa quien lee el PR.
8. **Borrar** `android/i18n-pending/<módulo>.txt`; si era el último, la carpeta entera.

Comprobaciones: las del CI, con sus dos jobs en una corrida de Gradle (en Windows, `python -I`).

    python3 -I scripts/check_ui_literals.py --self-test
    python3 -I scripts/check_ui_literals.py
    cd android && bash ./gradlew :app:testDebugUnitTest :app:lintDebug -Praiz.lint.i18n=true --continue
