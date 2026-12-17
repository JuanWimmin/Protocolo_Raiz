package com.raiz.build;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * La versión de la app sale del tag de la versión (plan del SOW 2, 9.2): app/build.gradle.kts la toma
 * de la variable de entorno RAIZ_VERSION_TAG, que pone android-release.yml.
 *
 * <p>Tags de la app (D-49): {@code vX.Y.Z-beta.N}, {@code vX.Y.Z-rc.N} y {@code vX.Y.Z}. El
 * versionName es el tag sin la {@code v}. El versionCode es
 * {@code X × 1 000 000 + Y × 10 000 + Z × 100 + etapa}, con etapa {@code 20 + N} en una beta,
 * {@code 60 + N} en una candidata y {@code 99} en la final, y N entre 1 y 19: dentro de una misma
 * X.Y.Z, beta &lt; candidata &lt; final, y toda X.Y.Z queda por encima de la anterior. Y y Z ocupan dos
 * cifras cada una, así que van de 0 a 99.
 *
 * <p>Sin tag (un build local, o el CI de un pull request), la versión es la de desarrollo: X.Y.Z del
 * {@link #DEV_BASE_TAG} con {@code -dev}, y el código de ese tag menos uno.
 *
 * <p>Java sin dependencias, para compilarlo en buildSrc sin bajar nada. Su test JVM es
 * app/src/test/java/com/raiz/build/ReleaseVersionTest.kt: app/build.gradle.kts añade esta carpeta a los
 * tests de la app, y así lo corre el job test de android.yml.
 */
public final class ReleaseVersion {

    /** La primera beta de la versión en curso: de ella sale la de desarrollo. Al pasar a la siguiente, se cambia aquí. */
    public static final String DEV_BASE_TAG = "v0.5.0-beta.1";

    /** El versionCode más alto que admite Google Play (documentación de Android, "Version your app"). */
    public static final int MAX_VERSION_CODE = 2_100_000_000;

    private static final Pattern TAG = Pattern.compile(
            "v(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(?:-(beta|rc)\\.([1-9][0-9]*))?");

    private final String name;
    private final int code;

    private ReleaseVersion(String name, int code) {
        this.name = name;
        this.code = code;
    }

    /** El versionName. */
    public String getName() {
        return name;
    }

    /** El versionCode. */
    public int getCode() {
        return code;
    }

    /** La versión del tag; sin tag ({@code null} o vacío), la de desarrollo. */
    public static ReleaseVersion resolve(String tag) {
        if (tag == null || tag.isEmpty()) {
            return development();
        }
        return fromTag(tag);
    }

    /** La versión de desarrollo: X.Y.Z del {@link #DEV_BASE_TAG} con {@code -dev}, y su código menos uno. */
    public static ReleaseVersion development() {
        ReleaseVersion base = fromTag(DEV_BASE_TAG);
        String core = base.name.substring(0, base.name.indexOf('-'));
        return new ReleaseVersion(core + "-dev", base.code - 1);
    }

    /**
     * La versión de un tag de la app.
     *
     * @throws IllegalArgumentException si el tag no tiene una de las tres formas, o si sus números no
     *     caben en el versionCode.
     */
    public static ReleaseVersion fromTag(String tag) {
        Matcher m = TAG.matcher(tag);
        if (!m.matches()) {
            throw new IllegalArgumentException("RAIZ_VERSION_TAG=\"" + tag + "\" no es un tag de la app:"
                    + " las formas son vX.Y.Z-beta.N, vX.Y.Z-rc.N y vX.Y.Z (sin ceros a la izquierda)."
                    + " Un alpha (vX.Y.Z-alpha.N) es de los contratos y no compila APK.");
        }
        long major = number(m.group(1));
        long minor = number(m.group(2));
        long patch = number(m.group(3));
        if (minor > 99 || patch > 99) {
            throw new IllegalArgumentException("RAIZ_VERSION_TAG=\"" + tag + "\": la versión menor y el parche"
                    + " van de 0 a 99, porque ocupan dos cifras cada uno del versionCode.");
        }
        String stage = m.group(4);
        long stageCode = 99;
        if (stage != null) {
            long n = number(m.group(5));
            if (n > 19) {
                throw new IllegalArgumentException("RAIZ_VERSION_TAG=\"" + tag + "\": N va de 1 a 19 en "
                        + stage + ".N (la etapa del versionCode es 20 + N en una beta y 60 + N en una candidata).");
            }
            stageCode = ("beta".equals(stage) ? 20 : 60) + n;
        }
        long code = major * 1_000_000L + minor * 10_000L + patch * 100L + stageCode;
        if (code > MAX_VERSION_CODE) {
            throw new IllegalArgumentException("RAIZ_VERSION_TAG=\"" + tag + "\" da un versionCode por encima de "
                    + MAX_VERSION_CODE + ", el más alto que admite Google Play.");
        }
        return new ReleaseVersion(tag.substring(1), (int) code);
    }

    /**
     * Un número del tag. Con más de cuatro cifras vale 10 000, que ya se sale de todos los rangos: así
     * las cuentas no desbordan.
     */
    private static long number(String digits) {
        return digits.length() > 4 ? 10_000L : Long.parseLong(digits);
    }

    @Override
    public String toString() {
        return name + " (" + code + ")";
    }
}
